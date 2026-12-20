"""Extract product rows from OCR text rows grouped by horizontal position."""

from dataclasses import dataclass
from decimal import Decimal
import re

from .contracts import ReceiptItem
from .ocr import TextRow
from .receipt import as_money, currency_text, money_matches, read_date
from .receipt_layout import ITEM_COLUMNS, is_item_header, is_product_row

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
    trailing = text[last.end("money"):].strip(" .")
    if trailing and not re.fullmatch(r"/\s*[-−]", trailing):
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
            or ITEM_COLUMNS.fullmatch(name) or JUNK.search(name) or read_date(name)):
        return None
    factor = 0.92 if unit_price is not None and quantity != 1 else 0.85
    return ReceiptItem(item_name=name[:255], quantity=quantity,
                       unit_price=Decimal(currency_text(unit_price)) if unit_price is not None else None,
                       total_price=Decimal(currency_text(total)),
                       confidence=round(max(0.0, min(1.0, row.confidence * factor)), 3))


@dataclass(frozen=True)
class InvoiceColumns:
    description: float
    hsn: float
    quantity: float
    unit: float
    rate: float
    discount: float
    net: float

    @classmethod
    def from_header(cls, row: TextRow) -> "InvoiceColumns | None":
        labels = {}
        for span in row.spans:
            words = span.text.lower().strip("./: ").split()
            if words:
                label = "qty" if words[0] == "quantity" else words[0]
                labels.setdefault(label, span.left)
        required = ("description", "hsn", "qty", "uom", "rate", "net")
        if not all(word in labels for word in required):
            return None
        x = [labels[word] for word in required]
        if x != sorted(set(x)):
            return None
        discount = min((labels[word] for word in ("scd", "discount") if word in labels), default=x[-1])
        return cls(*x[:-1], discount, x[-1])

    def item(self, row: TextRow) -> ReceiptItem | None:
        serial = row.spans[0]
        if serial.left >= self.description or not re.fullmatch(r"\d+[.)]?", serial.text):
            return None
        # Header labels sit on the left of each cell; some values extend a
        # little to the left of the label, so allow a small margin.
        margin = (self.unit - self.quantity) * 0.2
        description = [span.text for span in row.spans[1:]
                       if self.description - margin <= span.left < self.hsn - margin]
        name = " ".join(description).strip()
        if not name or not any(char.isalpha() for char in name):
            return None
        numbers = []
        for span in row.spans:
            if re.fullmatch(r"[\d,]+(?:\.\d+)?", span.text):
                numbers.append((span.left, as_money(span.text)))

        def cell(left: float, right: float) -> Decimal | None:
            values = [value for x, value in numbers if left - margin <= x < right - margin]
            return values[0] if len(values) == 1 and values[0] > 0 else None

        total = cell(self.net, float("inf"))
        if total is None:
            return None
        return ReceiptItem(item_name=name[:255], quantity=cell(self.quantity, self.unit),
                           unit_price=cell(self.rate, self.discount), total_price=total,
                           confidence=round(row.confidence, 3))


def extract_line_items(rows: list[TextRow]) -> list[ReceiptItem]:
    """Parse rows between the items header and the tax/total footer.

    OCR rows already group words sharing a horizontal band (see
    ``rows_from_spans``), so each row is one candidate product line.
    """
    start = 0
    invoice_columns = None
    for index, row in enumerate(rows):
        if is_item_header(row.text):
            start = index + 1
            invoice_columns = InvoiceColumns.from_header(row)
            break
    if not start and rows and not is_product_row(rows[0].text):
        start = 1  # Skip the store header if there is no item table header.
    items = []
    for row in rows[start:]:
        if FOOTER.match(row.text):
            break
        item = invoice_columns.item(row) if invoice_columns else _parse_row(row)
        if item is not None:
            items.append(item)
            if len(items) >= MAX_ITEMS:
                break
    return items
