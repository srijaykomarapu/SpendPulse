"""Classify recurring expense series using calendar gaps and amount stability."""

import calendar
from collections import defaultdict
from dataclasses import dataclass
from datetime import date, timedelta
from decimal import Decimal, ROUND_HALF_UP
import re
from statistics import median
from typing import Literal

from pydantic import BaseModel, Field

from .category_features import normalize_text

CENT = Decimal("0.01")
STABILITY = Decimal("0.05")


class Payment(BaseModel):
    merchant: str = Field(min_length=1)
    date: date
    amount: Decimal = Field(gt=0, max_digits=22, decimal_places=2)


class DetectionRequest(BaseModel):
    as_of: date
    payments: list[Payment] = Field(max_length=50_000)


@dataclass(frozen=True)
class Cadence:
    name: str
    days: int
    low: int
    high: int
    months: int
    periods_per_year: int
    grace: int
    minimum_gaps: int = 2

    def renew(self, previous: date) -> date:
        if not self.months:
            return previous + timedelta(days=self.days)
        year, month = divmod(previous.year * 12 + previous.month - 1 + self.months, 12)
        return date(year, month + 1, min(previous.day, calendar.monthrange(year, month + 1)[1]))


CADENCES = (
    Cadence("WEEKLY", 7, 6, 8, 0, 52, 2),
    Cadence("MONTHLY", 30, 28, 32, 1, 12, 5),
    Cadence("QUARTERLY", 91, 88, 93, 3, 4, 8),
    Cadence("ANNUAL", 365, 360, 370, 12, 1, 14, minimum_gaps=1),
)
ALIASES = (
    (r"^(?:netflix)(?: com| india| subscription)*$", "Netflix"),
    (r"^spotify(?: premium| india| subscription)*$", "Spotify"),
    (r"^amazon prime(?: video| membership| india| subscription)*$", "Amazon Prime"),
    (r"^airtel (?:xstream(?: fiber| fibre)?|fiber|fibre|broadband)(?: bill| wifi| wi fi| internet)*$", "Airtel Fiber"),
    (r"^med ?plus(?: pharmacy| health services| india| medical store)*$", "MedPlus"),
    (r"^zomato gold(?: membership| subscription)*$", "Zomato Gold"),
)


class Recurrence(BaseModel):
    merchant: str
    normalized_merchant: str
    kind: Literal["FIXED", "HABITUAL"]
    cadence: str
    interval_days: int
    last_payment_date: date
    last_payment_amount: Decimal
    projected_amount: Decimal
    next_renewal_date: date
    active_through: date
    annualized_cost: Decimal
    observed_payments: int
    previous_price: Decimal | None = None
    price_hike_date: date | None = None


def _merchant(value: str) -> tuple[str, str]:
    normalized = " ".join(re.sub(r"[^\w\s]|_", " ", normalize_text(value)).split())
    for pattern, name in ALIASES:
        if re.fullmatch(pattern, normalized):
            return normalize_text(name), name
    return normalized, " ".join(value.split())


def _cadence(gaps: list[int]) -> Cadence | None:
    if not gaps:
        return None
    recent = gaps[-10:]
    fits = []
    for cadence in CADENCES:
        direct = sum(cadence.low <= value <= cadence.high for value in recent)
        missed = sum(2 * cadence.low <= value <= 2 * cadence.high for value in recent)
        support = (direct + missed * 0.5) / len(recent)
        last_gap = recent[-1]
        if (direct >= cadence.minimum_gaps and support >= 0.65
                and (cadence.low <= last_gap <= cadence.high or 2 * cadence.low <= last_gap <= 2 * cadence.high)):
            fits.append((support, direct, cadence))
    return max(fits, key=lambda fit: (fit[0], fit[1]))[2] if fits else None


def _stable(prices: list[Decimal]) -> bool:
    if not prices:
        return False
    center = median(prices)
    return all(abs(price - center) <= center * STABILITY for price in prices)


def _pricing(history: list[tuple[date, Decimal]], refill: bool) -> tuple[str, Decimal, Decimal | None, date | None]:
    prices = [amount for _, amount in history]
    if not refill:
        if _stable(prices):
            return "FIXED", median(prices), None, None
        # Compare a contiguous new price tier with the immediately preceding stable tier.
        split = len(prices) - 1
        while split > 0 and _stable(prices[split - 1:]):
            split -= 1
        prior = prices[max(0, split - 4):split]
        current = prices[split:]
        minimum_prior = 3 if len(current) == 1 else 2
        if len(prior) >= minimum_prior and _stable(prior) and _stable(current):
            old_price, new_price = median(prior), median(current)
            if new_price > old_price * (1 + STABILITY):
                return "FIXED", new_price, old_price, history[split][0]
            if len(current) >= 2 and new_price < old_price * (1 - STABILITY):
                return "FIXED", new_price, None, None
    recent = prices[-6:]
    return "HABITUAL", sum(recent) / len(recent), None, None


def _money(amount: Decimal) -> Decimal:
    return amount.quantize(CENT, rounding=ROUND_HALF_UP)


def detect(request: DetectionRequest) -> list[Recurrence]:
    grouped: dict[str, dict[date, Decimal]] = defaultdict(lambda: defaultdict(Decimal))
    labels = {}
    for payment in sorted(request.payments, key=lambda row: (row.date, row.merchant)):
        if payment.date > request.as_of:
            continue
        key, label = _merchant(payment.merchant)
        if key:
            grouped[key][payment.date] += payment.amount
            labels[key] = label

    results = []
    for key, by_date in grouped.items():
        history = sorted(by_date.items())
        gaps = [(current[0] - previous[0]).days for previous, current in zip(history, history[1:])]
        cadence = _cadence(gaps)
        if cadence is None:
            continue
        last_date, last_amount = history[-1]
        renewal = cadence.renew(last_date)
        active_through = renewal + timedelta(days=cadence.grace)
        if active_through < request.as_of:
            continue
        refill = bool(re.search(r"\b(medplus|pharmacy|chemist|grocer|grocery|groceries)\b", key))
        kind, cost, previous, hike_date = _pricing(history[-8:], refill)
        results.append(Recurrence(merchant=labels[key], normalized_merchant=key, kind=kind, cadence=cadence.name,
                                  interval_days=cadence.days, last_payment_date=last_date,
                                  last_payment_amount=last_amount, projected_amount=_money(cost),
                                  next_renewal_date=renewal, active_through=active_through,
                                  annualized_cost=_money(cost * cadence.periods_per_year),
                                  observed_payments=len(history), previous_price=_money(previous) if previous else None,
                                  price_hike_date=hike_date))
    return sorted(results, key=lambda row: (row.next_renewal_date, row.normalized_merchant))
