"""Prepare the INR Daily Transactions Dataset without using category-derived features."""

from pathlib import Path
import re
from zipfile import ZipFile

import pandas as pd

from spendpulse_ml.category_features import normalize_text, transaction_text

REQUIRED = {"Date", "Mode", "Category", "Subcategory", "Note", "Amount", "Income/Expense"}


def load_transactions(source: Path) -> pd.DataFrame:
    if source.suffix.lower() == ".zip":
        with ZipFile(source) as archive:
            files = [name for name in archive.namelist() if name.lower().endswith(".csv")]
            if len(files) != 1:
                raise ValueError("Choose a CSV or a ZIP containing one transaction CSV.")
            with archive.open(files[0]) as entries:
                data = pd.read_csv(entries, keep_default_na=False, encoding="utf-8-sig")
    else:
        data = pd.read_csv(source, keep_default_na=False, encoding="utf-8-sig")
    data.columns = data.columns.str.strip()
    if not REQUIRED.issubset(data.columns):
        raise ValueError(f"Missing columns: {', '.join(sorted(REQUIRED - set(data.columns)))}")
    data = data.copy()
    data["direction"] = data["Income/Expense"].str.strip().str.upper()
    data["category"] = data["Category"].str.strip().str.title()
    amount = pd.to_numeric(data["Amount"], errors="coerce")
    valid = data["direction"].isin(["EXPENSE", "INCOME"]) & data["category"].ne("") & amount.gt(0)
    if "Currency" in data:
        valid &= data["Currency"].str.strip().str.upper().eq("INR")
    data = data.loc[valid].copy()
    data["text"] = [transaction_text(note=str(note), mode=str(mode), direction=direction) for note, mode, direction
                    in zip(data["Note"], data["Mode"], data["direction"], strict=True)]
    # Keep identical descriptions together even when their payment modes or dates differ.
    # The group key intentionally uses the original digit-masking rule (not the
    # model's cleaned text) so the frozen 459-row holdout split never changes.
    data["group"] = [re.sub(r"\b\d+\b", "number", normalize_text(str(note))) or text
                     for note, text in zip(data["Note"], data["text"], strict=True)]
    counts = data.groupby("category")["group"].nunique()
    data.loc[data["category"].isin(counts[counts < 5].index), "category"] = "Other"
    return data[["text", "category", "group"]].reset_index(drop=True)
