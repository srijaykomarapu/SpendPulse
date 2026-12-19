"""Generate reproducible INR subscriptions and refills for a demo account."""

import argparse
import csv
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
import random

FIELDS = ("Date", "Merchant", "Mode", "Category", "Subcategory", "Note", "Amount", "Income/Expense", "Currency")
IST = timezone(timedelta(hours=5, minutes=30))
# Merchant, category, frequency, count, days until predicted renewal, old price, new price or variable range.
SERIES = (
    ("Netflix", "Entertainment", "Monthly", 32, 3, 649, 799),
    ("Spotify Premium", "Entertainment", "Monthly", 30, 6, 119, None),
    ("Amazon Prime", "Entertainment", "Annual", 4, 5, 1499, None),
    ("Airtel Fiber", "Utilities", "Quarterly", 12, 2, 2499, 2799),
    ("MedPlus Pharmacy", "Health", "Weekly", 121, 4, 0, (240, 1280)),
    ("Campus Gym", "Fitness", "Monthly", 27, 9, 1299, None),
    ("Electricity Bill", "Utilities", "Monthly", 30, 4, 0, (610, 1790)),
    ("Zomato Gold", "Dining", "Quarterly", 10, 11, 299, None),
    ("Neighbourhood Groceries", "Groceries", "Weekly", 73, 6, 0, (480, 2190)),
    ("Student Loan EMI", "Finance", "Monthly", 24, 8, 4250, None),
)
INTERVALS = {"Weekly": (6, 8), "Monthly": (28, 32), "Quarterly": (88, 93), "Annual": (360, 370)}
TYPICAL = {"Weekly": 7, "Monthly": 30, "Quarterly": 91, "Annual": 365}


def generate(as_of: date, seed: int) -> list[tuple]:
    randomizer = random.Random(seed)
    rows = []
    for merchant, category, cadence, count, until, original, change in SERIES:
        day = as_of - timedelta(days=TYPICAL[cadence] - until)
        for index in range(count):
            if isinstance(change, tuple):
                amount = randomizer.randrange(change[0] * 100, change[1] * 100 + 1) / 100
            elif change is not None and index < 3:
                amount = change
            else:
                amount = original
            rows.append((day.isoformat(), merchant, "UPI" if isinstance(change, tuple) else "Card", category,
                         cadence, f"{cadence} {merchant} payment", f"{amount:.2f}", "Expense", "INR"))
            day -= timedelta(days=randomizer.randint(*INTERVALS[cadence]))
    for index in range(25):
        day = as_of - timedelta(days=randomizer.randint(0, 400))
        merchant = f"Independent Shop {index + 1}"
        rows.append((day.isoformat(), merchant, "Cash", "Shopping", "", "One-off purchase",
                     f"{randomizer.uniform(120, 3900):.2f}", "Expense", "INR"))
    return sorted(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--as-of", type=date.fromisoformat, default=datetime.now(IST).date())
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--output", type=Path,
                        default=Path(__file__).resolve().parent / "prepared" / "subscriptions_demo.csv")
    args = parser.parse_args()
    demo = generate(args.as_of, args.seed)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(FIELDS)
        writer.writerows(demo)
    print(f"Wrote {len(demo)} transactions to {args.output}")
