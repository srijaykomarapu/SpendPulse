"""Store-name extraction and normalization from the top OCR rows of a bill."""

from dataclasses import dataclass
from difflib import SequenceMatcher
import re

from .category_features import normalize_text
from .ocr import TextRow
from .receipt_layout import is_item_header, is_product_row

# Normalized alias -> canonical display name. Per-user aliases learned from
# corrections live in PostgreSQL merchant_rules and are applied by Spring
# Boot after this service returns; this table only covers common chains.
ALIASES = {
    "dmart": "DMart", "d mart": "DMart", "avenue supermarts": "DMart",
    "avenue supermart": "DMart", "avenue super market": "DMart", "avenue supermarket": "DMart",
    "medplus": "MedPlus", "med plus": "MedPlus", "medplus pharmacy": "MedPlus",
    "medplus health services": "MedPlus",
    "reliance smart": "Reliance Smart", "reliance smart bazar": "Reliance Smart",
    "reliance smart bazaar": "Reliance Smart", "reliance fresh": "Reliance Smart",
    "reliance retail": "Reliance Smart", "reliance": "Reliance Smart",
    "bigbasket": "BigBasket", "blinkit": "Blinkit", "zepto": "Zepto",
    "jio mart": "JioMart", "reliance jio mart": "JioMart",
    "spencers": "Spencer's", "spencer s": "Spencer's",
    "more megastore": "MORE", "star bazaar": "Star Bazaar", "star bazar": "Star Bazaar",
    "vishal mega mart": "Vishal Mega Mart",
}
# Checked before exact/fuzzy matching so "DMart Avenue Supermarts" still resolves.
CONTAINS_RULES = (
    (("jio mart",), "JioMart"),
    (("dmart", "d mart", "avenue supermarts", "avenue supermart"), "DMart"),
    (("medplus", "med plus"), "MedPlus"),
    (("reliance",), "Reliance Smart"),
    (("bigbasket",), "BigBasket"),
    (("blinkit",), "Blinkit"),
)
EXCLUDE = re.compile(
    r"^\s*(?:thank you|welcome|tax invoice|invoice|receipt|payment|sale|cash bill|copy|bill no|"
    r"date|time|tel|phone|gstin|gst no|www|https?|address|earlier known as|"
    r"original for|duplicate for|triplicate for|customer|consignee|ship to)\b", re.I,
)
INVOICE_HEADING = re.compile(r"\b(?:original for|duplicate for|triplicate for|tax invoice|invoice (?:no|date))\b", re.I)
STORE_NUMBER = re.compile(r"(?:#\s*\d+|\b(?:store|branch|outlet)\s*(?:no\.?|number|#)?\s*\d+\b)", re.I)
LEGAL_SUFFIX = re.compile(
    r"[\s,\-]*(?:pvt\.?|private)?\s*(?:ltd\.?|limited|llp|inc\.?|corp\.?|company|co\.?)\s*\.?\s*$", re.I)
GENERIC_SUFFIX = re.compile(
    r"[\s,\-]*(?:retail|supermarts?|super\s*market|hypermarket|bazar|bazaar|megastore)\s*\.?\s*$", re.I)
FUZZY_CUTOFF = 0.84


@dataclass(frozen=True)
class StoreName:
    merchant: str
    normalized_merchant: str
    confidence: float


def normalize_key(text: str) -> str:
    return " ".join(re.sub(r"[^\w\s]|_", " ", normalize_text(text)).split())


def _strip_suffixes(text: str, pattern: re.Pattern) -> str:
    cleaned = text.strip(" |\t")
    while True:
        stripped = pattern.sub("", cleaned).strip(" ,\t-")
        if stripped == cleaned:
            return cleaned
        cleaned = stripped


def clean_candidate(text: str) -> str:
    cleaned = STORE_NUMBER.sub(" ", text.strip(" |\t"))
    cleaned = _strip_suffixes(cleaned, LEGAL_SUFFIX)
    return " ".join(cleaned.split()).strip(" ,\t-")


def _match(key: str) -> tuple[str, float] | None:
    if key in ALIASES:
        return ALIASES[key], 0.98
    padded = f" {key} "
    for needles, canonical in CONTAINS_RULES:
        if any(f" {needle} " in padded or padded.strip() == needle for needle in needles):
            return canonical, 0.95
    best_key, best_ratio = None, 0.0
    for alias in ALIASES:
        ratio = SequenceMatcher(None, key, alias).ratio()
        if ratio > best_ratio:
            best_key, best_ratio = alias, ratio
    if best_key is not None and best_ratio >= FUZZY_CUTOFF:
        return ALIASES[best_key], 0.85
    return None


def extract_store_name(rows: list[TextRow], *, invoice: bool = False) -> StoreName | None:
    """Pick the strongest header row among the top five and normalize it."""
    candidates = []
    for index, row in enumerate(rows[:5]):
        text = row.text.strip(" |\t")
        if invoice and (heading := INVOICE_HEADING.search(text)):
            text = text[:heading.start()].strip()
        if is_item_header(text) or is_product_row(text):
            break
        if not text or len(text) > 80 or EXCLUDE.search(text):
            continue
        if sum(char.isalpha() for char in text) < 3:
            continue
        if re.search(r"\b(?:debited|credited|balance)\b", text, re.I):
            continue
        height = max((span.bottom - span.top for span in row.spans), default=0)
        candidates.append((height, -index, row, text))
    if not candidates:
        return None
    # In invoices the issuer precedes the address and the customer block.
    _, _, row, text = candidates[0] if invoice else max(candidates, key=lambda candidate: (candidate[0], candidate[1]))

    legal_clean = clean_candidate(text)
    matched = _match(normalize_key(legal_clean))
    if matched:
        canonical, factor = matched
        return StoreName(canonical, normalize_key(canonical), row.confidence * factor)

    generic_clean = _strip_suffixes(legal_clean, GENERIC_SUFFIX)
    generic_clean = STORE_NUMBER.sub(" ", generic_clean).strip()
    matched = _match(normalize_key(generic_clean))
    if matched:
        canonical, factor = matched
        return StoreName(canonical, normalize_key(canonical), row.confidence * factor * 0.95)

    display = text if invoice else generic_clean or legal_clean
    factor = 0.75 if generic_clean != legal_clean else 0.62
    return StoreName(display, normalize_key(display), row.confidence * factor)
