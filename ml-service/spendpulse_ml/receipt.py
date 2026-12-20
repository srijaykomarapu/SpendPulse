from datetime import date
from decimal import Decimal
import re

from .contracts import FieldValue, ReviewDraft
from .ocr import TextRow
from .receipt_layout import is_item_header, is_product_row
from .store_names import StoreName, extract_store_name

DATE_RE = re.compile(
    r"(?<!\d)(?:\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4}"
    r"|\d{1,2}[-./ ](?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*[-./ ]\d{2,4})(?!\d)",
    re.IGNORECASE,
)
MONEY_RE = re.compile(
    r"(?<![\w.,])(?P<money>[+-]?(?:\d{1,3}(?:,\d{2,3})+|\d{1,12})(?:\.\d{1,2})?)(?![\w.,%])"
)
TOTAL_RE = re.compile(
    r"\b(grand total|amount payable|amount due|total due|net total|total amount|total payable|"
    r"total paid|balance payable|amount paid|net amount|invoice total|net payable|net pay|total)\b", re.IGNORECASE,
)
FINAL_TOTALS = {"grand total", "net amount", "invoice total", "net payable", "amount payable"}
INVOICE = re.compile(r"\b(?:tax invoice|invoice\s+(?:no|number|date))\b", re.I)
INVOICE_DATE = re.compile(r"\b(?:tax\s+)?invoice\s+date\s*[:.]?\s*", re.I)
TOTAL_EXCLUDE = re.compile(r"\b(sub\s*total|tax|cgst|sgst|gst|sst|vat|items|quantity|qty|saving|discount)\b", re.I)
TAX_RE = re.compile(r"\b(total tax|tax amount|cgst|sgst|igst|gst|sst|vat|tax)\b", re.I)
MERCHANT_EXCLUDE = re.compile(
    r"^\s*(?:thank you|welcome|tax invoice|invoice|receipt|payment|sale|cash bill|copy|bill no|"
    r"date|time|tel|phone|gstin|gst no|www|https?|no[.: ]|unit\b|lot\b|jalan\b|address\b|"
    r"\d+\s+)", re.I,
)
MONTHS = {month: index for index, month in enumerate(
    ("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"), 1)}


def read_date(text: str) -> tuple[str, float] | None:
    for match in DATE_RE.finditer(text):
        first, second, third = re.split(r"[-./ ]", match.group())
        certainty = 1.0
        try:
            if len(first) == 4:
                year, month, day = int(first), int(second), int(third)
            else:
                day, year = int(first), int(third)
                if second.isdigit():
                    month = int(second)
                    if day <= 12 < month:
                        day, month = month, day
                    elif day <= 12 and month <= 12 and day != month:
                        certainty = 0.82
                else:
                    month = MONTHS[second[:3].lower()]
                if len(third) == 2:
                    year += 2000 if year < 70 else 1900
            if 1900 <= year <= 2100:
                return date(year, month, day).isoformat(), certainty
        except ValueError:
            continue
    return None


def money_matches(text: str) -> list[re.Match]:
    normalized = text.replace("₹", " ").replace("\u2212", "-")
    normalized = re.sub(r"\b(?:RM|INR|Rs\.?)(?=\s*[+-]?\d)", lambda match: " " * len(match.group()), normalized, flags=re.I)
    return list(MONEY_RE.finditer(normalized))


def as_money(value: str) -> Decimal:
    return Decimal(value.replace(",", ""))


def currency_text(amount: Decimal) -> str:
    return f"{amount:.2f}"


def field(value: str, confidence: float) -> FieldValue:
    return FieldValue(value=value, confidence=round(max(0.0, min(1.0, confidence)), 3))


def _amount_after(rows: list[TextRow], position: int, end: int) -> tuple[Decimal, float] | None:
    row = rows[position]
    remaining = re.sub(r"[+-]?\d+(?:\.\d+)?\s*%", "", row.text[end:])
    amounts = money_matches(remaining)
    if amounts:
        match = amounts[-1]
        return as_money(match["money"]), row.confidence
    if position + 1 < len(rows):
        next_row = rows[position + 1]
        candidate = next_row.text.strip()
        amounts = money_matches(candidate)
        if len(amounts) == 1 and re.fullmatch(r"(?:[₹$]|INR|RM|RS\.?)?\s*[+-]?[\d,.]+(?:\s*/\s*[-−])?", candidate, re.I):
            return as_money(amounts[0]["money"]), min(row.confidence, next_row.confidence) * 0.92
    return None


def parse_receipt(rows: list[TextRow]) -> ReviewDraft:
    return parse_bill(rows)[0]


def parse_bill(rows: list[TextRow]) -> tuple[ReviewDraft, StoreName | None]:
    draft = ReviewDraft(direction="EXPENSE")
    invoice = any(INVOICE.search(row.text) for row in rows[:25])
    store = extract_store_name(rows, invoice=invoice)
    if store is not None:
        draft.merchant = field(store.merchant, store.confidence)
    elif not invoice:
        for row in rows[:12]:
            text = row.text.strip(" |\t")
            if is_item_header(text) or is_product_row(text):
                break
            if MERCHANT_EXCLUDE.search(text) or read_date(text) or len(text) > 125:
                continue
            if sum(char.isalpha() for char in text) >= 3 and not (TOTAL_RE.search(text) or TAX_RE.search(text)):
                draft.merchant = field(text, row.confidence * 0.94)
                break

    date_options = []
    totals = []
    taxes: dict[str, tuple[Decimal, float]] = {}
    for position, row in enumerate(rows):
        text = row.text
        invoice_date = INVOICE_DATE.search(text)
        # An invoice can show future due dates, batches and purchase orders.
        date_text = text[invoice_date.end():] if invoice_date else text
        if (invoice_date or _eligible_date_row(text, invoice)) and (parsed := read_date(date_text)):
            value, certainty = parsed
            labeled = bool(re.search(r"\b(date|dated)\b", text, re.I))
            score = row.confidence * certainty * (0.99 if labeled else 0.91)
            date_options.append((invoice_date is not None, score, -position, value))
        if (label := TOTAL_RE.search(text)) and not TOTAL_EXCLUDE.search(text):
            if (candidate := _amount_after(rows, position, label.end())) and candidate[0] > 0:
                label_text = label.group().lower()
                rank = 3 if label_text in FINAL_TOTALS else 2 if label_text != "total" else 1
                totals.append((rank, candidate[1], position, candidate[0]))
        if (label := TAX_RE.search(text)) and not re.search(r"\b(?:gstin|reg(?:istration)?|tax id)\b", text, re.I):
            if (candidate := _amount_after(rows, position, label.end())) and candidate[0] >= 0:
                key = label.group().lower()
                if key not in taxes or candidate[1] >= taxes[key][1]:
                    taxes[key] = candidate
    if date_options:
        _, score, _, value = max(date_options)
        draft.date = field(value, score)
    if totals:
        rank, score, _, amount = max(totals)
        draft.amount = field(currency_text(amount), score * (0.99 if rank == 2 else 0.96))
    for label in ("total tax", "tax amount", "igst", "gst", "sst", "vat", "tax"):
        if label in taxes:
            amount, score = taxes[label]
            draft.tax = field(currency_text(amount), score * 0.94)
            break
    else:
        components = [taxes[label] for label in ("cgst", "sgst") if label in taxes]
        if components:
            amount = sum(item[0] for item in components)
            score = min(item[1] for item in components) * (0.94 if len(components) == 2 else 0.58)
            draft.tax = field(currency_text(amount), score)
    return draft, store


def _eligible_date_row(text: str, invoice: bool) -> bool:
    if re.search(r"\b(?:expiry|expires|valid until|due date|removal date)\b", text, re.I):
        return False
    return not invoice or bool(re.search(r"^\s*date\s*[:.]", text, re.I))
