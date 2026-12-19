"""Benchmark normalized merchant, date, and total exact matches on SROIE v2 test images."""

import argparse
from collections import Counter
from decimal import Decimal, InvalidOperation
from io import BytesIO
import json
from pathlib import Path
import random
import re

from PIL import Image, ImageOps

from data.sroie import examples
from spendpulse_ml.ocr import ReceiptOcr, rows_from_spans
from spendpulse_ml.receipt import parse_receipt, read_date
from spendpulse_ml.vision import decode_photo


def normalize_merchant(value: str) -> str:
    return "".join(char for char in value.casefold() if char.isalnum())


def normalize_amount(value: str) -> Decimal | None:
    try:
        number = re.sub(r"^(?:MYR|SGD|INR|RM|Rs\.?|[$₹])\s*", "", value.strip(), flags=re.I)
        amount = Decimal(number.replace(",", ""))
        return amount if amount.is_finite() else None
    except InvalidOperation:
        return None


def benchmark(source: Path, limit: int | None, seed: int, max_side: int) -> dict:
    sample = list(examples(source))
    if not sample:
        raise ValueError("No paired SROIE images and test/entities labels were found.")
    if limit is not None:
        sample = random.Random(seed).sample(sample, min(limit, len(sample)))
    if not sample:
        raise ValueError("Set a positive sample limit.")
    ocr = ReceiptOcr()
    matches: Counter[str] = Counter()
    labeled: Counter[str] = Counter()
    engines: Counter[str] = Counter()
    for index, (_, image, label) in enumerate(sample, 1):
        # Scans in the benchmark include originals much larger than the browser upload limit.
        with Image.open(BytesIO(image)) as scan:
            scan.thumbnail((max_side, max_side))
            reduced = BytesIO()
            ImageOps.exif_transpose(scan).convert("RGB").save(reduced, format="PNG")
        spans, engine = ocr.recognize(decode_photo(reduced.getvalue()))
        engines[engine] += 1
        predicted = parse_receipt(rows_from_spans(spans))
        truth_date = read_date(str(label.get("date", "")))
        fields = {
            "merchant": (normalize_merchant(predicted.merchant.value or ""), normalize_merchant(str(label.get("company", "")))),
            "date": (predicted.date.value, truth_date[0] if truth_date else None),
            "amount": (normalize_amount(predicted.amount.value or ""), normalize_amount(str(label.get("total", "")))),
        }
        for key, (actual, expected) in fields.items():
            if expected is not None and expected != "":
                labeled[key] += 1
                matches[key] += actual == expected
        if index % 10 == 0:
            print(f"Evaluated {index}/{len(sample)} receipts", flush=True)
    return {
        "dataset": "SROIE v2 (urbikn/sroie-datasetv2)",
        "split": "test",
        "sample_size": len(sample),
        "maximum_image_side": max_side,
        "seed": seed,
        "engines": dict(engines),
        "normalized_exact_match": {
            key: {"correct": matches[key], "labeled": labeled[key],
                  "accuracy": round(matches[key] / labeled[key], 4) if labeled[key] else None}
            for key in ("merchant", "date", "amount")
        },
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="SROIE v2 ZIP or extracted SROIE2019 directory")
    parser.add_argument("--limit", type=int)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--max-side", type=int, default=1600)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if not 32 <= args.max_side <= 2400 or (args.limit is not None and args.limit < 1):
        parser.error("--max-side must be 32–2400 and --limit, if set, must be positive")
    metrics = json.dumps(benchmark(args.source, args.limit, args.seed, args.max_side), indent=2) + "\n"
    print(metrics, end="")
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(metrics, encoding="utf-8")
