"""Extract product rows from OCR text rows grouped by horizontal position."""

from decimal import Decimal
import re

from .contracts import ReceiptItem
from .ocr import TextRow
from .receipt import as_money, currency_text, money_matches, read_date

HEADER_WORDS = re.compile(r"\b(?:item|particulars|description|qty|quantity|rate|amount|price|amt)\b", re.I)
HEADER_STRONG = re.compile(r"\b(?:item|particulars|description)\b", re.I)
FOOTER = re.compile(
    r"^\s*(?:sub\s*total|grand total|total|round\s*off|cgst|sgst|igst|gst|sst|vat|"
    r"amount payable|total payable|balance|net payable|tax amount|total tax)\b", re.I)
JUNK = re.compile(r"\b(?:gstin|phone|tel|www|https?|upi|card|change|discount|saving)\b|@", re.I)
QTY_TAIL = re.compile(r"^(.*?)\s*(\d+(?:\.\d+)?)\s*(?:x|pcs?|nos?\.?|units?|qty)?\s*$", re.I)
MAX_ITEMS = 200


def _parse_row(row: TextRow) -> ReceiptItem | None:
    text = " ".join(row.text.split())
    matches = money_matches(text)
    if not matches:
        return None
    last = matches[-1]
    if text[last.end("money"):].strip(" ."):
        return None
    total = as_money(last["money"])
    if total <= 0:
        return None

    name: str | None = None
    quantity: Decimal | None = None
    unit_price: Decimal | None = None
    if len(matches) >= 2:
        unit_match = matches[-2]
        before_unit = text[:unit_match.start("money")].strip(" =:-")
        tail = QTY_TAIL.match(before_unit)
        if tail and any(char.isalpha() for char in tail.group(1)):
            name = tail.group(1).strip(" =:-")
            quantity = Decimal(tail.group(2))
            unit_price = as_money(unit_match["money"])
        elif len(matches) == 2:
            name = before_unit
            unit_price = as_money(unit_match["money"])
        else:
            # Earlier amounts belong to descriptive text; keep the last rate.
            name = before_unit
            unit_price = as_money(unit_match["money"])
    if name is None:
        name = text[:last.start("money")].strip(" =:-")

    name = " ".join(name.split()).strip(" ,-")
    quantity = quantity or Decimal("1")
    if unit_price is not None and unit_price <= 0:
        unit_price = None
    if (len(name) < 2 or sum(char.isalpha() for char in name) < 2 or FOOTER.match(name)
            or HEADER_WORDS.fullmatch(name) or JUNK.search(name) or read_date(name)):
        return None
    factor = 0.92 if unit_price is not None and quantity != 1 else 0.85
    return ReceiptItem(item_name=name[:255], quantity=quantity,
                       unit_price=Decimal(currency_text(unit_price)) if unit_price is not None else None,
                       total_price=Decimal(currency_text(total)),
                       confidence=round(max(0.0, min(1.0, row.confidence * factor)), 3))


def extract_line_items(rows: list[TextRow]) -> list[ReceiptItem]:
    """Parse rows between the items header and the tax/total footer.

    OCR rows already group words sharing a horizontal band (see
    ``rows_from_spans``), so each row is one candidate product line.
    """
    start = 0
    header_found = False
    for index, row in enumerate(rows):
        if HEADER_STRONG.search(row.text) or len(HEADER_WORDS.findall(row.text)) >= 2:
            start = index + 1
            header_found = True
            break
    if not header_found:
        start = 1  # Skip the store header; the footer checks below still apply.
    end = len(rows)
    for index in range(start, len(rows)):
        if FOOTER.match(rows[index].text):
            end = index
            break
    items = []
    for row in rows[start:end]:
        if (item := _parse_row(row)) is not None:
            items.append(item)
            if len(items) >= MAX_ITEMS:
                break
    return items
