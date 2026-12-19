from dataclasses import dataclass
from decimal import Decimal
import re

from .contracts import ReviewDraft, StatementScan
from .documents import open_pdf, render_page, text_layer
from .ocr import OcrUnavailable, ReceiptOcr, TextRow, rows_from_spans
from .receipt import DATE_RE, as_money, currency_text, field, money_matches, read_date

ROW_AMOUNT = re.compile(
    r"(?<![\w.,])(?:[₹$]|INR\s*)?([+-]?(?:\d{1,3}(?:,\d{2,3})+|\d{1,12})(?:\.\d{1,2})?)"
    r"\s*(DR|CR|DEBIT|CREDIT)\b", re.I,
)
SIGNED_AMOUNT = re.compile(r"(?<![\w.,])([+-](?:\d{1,3}(?:,\d{2,3})+|\d{1,12})\.\d{1,2})(?![\w.,])")
SUMMARY = re.compile(r"^(?:brought forward|opening balance|closing balance|balance forward|total)\b", re.I)
MAX_REVIEW_ROWS = 500


@dataclass(frozen=True)
class ColumnLayout:
    debit: float
    credit: float
    balance: float | None

    @classmethod
    def from_header(cls, row: TextRow) -> "ColumnLayout | None":
        columns = {}
        labels = {"debit": "debit", "withdrawal": "debit", "withdrawals": "debit",
                  "credit": "credit", "deposit": "credit", "deposits": "credit", "balance": "balance"}
        for span in row.spans:
            key = labels.get(span.text.lower().strip(":"))
            if key:
                columns[key] = span.right
        if "debit" in columns and "credit" in columns:
            return cls(columns["debit"], columns["credit"], columns.get("balance"))
        return None

    def amounts(self, row: TextRow, date_end: int) -> tuple[int, Decimal, str] | None:
        columns = {"EXPENSE": self.debit, "INCOME": self.credit}
        if self.balance is not None:
            columns["BALANCE"] = self.balance
        anchor = min(columns.values()) - abs(self.credit - self.debit) * 0.45
        offset = 0
        cells = []
        for span in row.spans:
            matches = money_matches(span.text)
            if (offset >= date_end and span.right >= anchor and len(matches) == 1
                    and re.fullmatch(r"(?:₹|INR)?\s*[+-]?[\d,.]+", span.text, re.I)):
                column = min(columns, key=lambda key: abs(columns[key] - span.right))
                cells.append((offset, as_money(matches[0]["money"]), column))
            offset += len(span.text) + 1
        nonzero = [cell for cell in cells if cell[2] != "BALANCE" and cell[1] != 0]
        if len(nonzero) != 1:
            return None
        _, amount, direction = nonzero[0]
        return cells[0][0], abs(amount), direction


def _read_rows(rows: list[TextRow]) -> tuple[list[ReviewDraft], int]:
    drafts = []
    skipped = 0
    layout = None
    for row in rows:
        if header := ColumnLayout.from_header(row):
            layout = header
            continue
        text = row.text
        matched_date = DATE_RE.match(text)
        if not matched_date or not (parsed_date := read_date(matched_date.group())):
            continue
        remaining = text[matched_date.end():].strip(" :-–")
        if not remaining or SUMMARY.match(remaining):
            continue
        offset = None
        if layout and (found := layout.amounts(row, matched_date.end())):
            offset, amount, direction = found
            certainty = 0.87
        else:
            entry = list(ROW_AMOUNT.finditer(text, matched_date.end()))
            signed = list(SIGNED_AMOUNT.finditer(text, matched_date.end()))
            if len(entry) == 1:
                marker = entry[0]
                offset, amount = marker.start(), abs(as_money(marker.group(1)))
                direction = "EXPENSE" if marker.group(2).upper() in {"DR", "DEBIT"} else "INCOME"
                certainty = 0.95
            elif len(signed) == 1:
                marker = signed[0]
                offset, amount = marker.start(), abs(as_money(marker.group(1)))
                direction = "EXPENSE" if marker.group(1).startswith("-") else "INCOME"
                certainty = 0.76
        if offset is None or amount <= 0:
            skipped += 1
            continue
        merchant = text[matched_date.end():offset].strip(" :-–|")
        # Some statements put value date immediately after the transaction date.
        if value_date := DATE_RE.match(merchant):
            merchant = merchant[value_date.end():].strip(" :-–|")
        if not merchant or not any(char.isalpha() for char in merchant):
            skipped += 1
            continue
        date_value, date_certainty = parsed_date
        drafts.append(ReviewDraft(merchant=field(merchant[:200], row.confidence * 0.82),
                                  date=field(date_value, row.confidence * date_certainty),
                                  amount=field(currency_text(amount), row.confidence * certainty),
                                  direction=direction, note=merchant[:1000]))
    return drafts, skipped


def parse_statement(content: bytes, ocr: ReceiptOcr) -> StatementScan:
    drafts: list[ReviewDraft] = []
    warnings: list[str] = []
    with open_pdf(content) as document:
        for index in range(len(document)):
            page = document[index]
            try:
                spans = text_layer(page)
                if not spans:
                    try:
                        spans, _ = ocr.recognize(render_page(page))
                    except OcrUnavailable:
                        warnings.append(f"Page {index + 1}: a scanned page requires an available OCR engine.")
                        continue
                parsed, skipped = _read_rows(rows_from_spans(spans))
                drafts.extend(parsed)
                if skipped or not parsed:
                    warnings.append(f"Page {index + 1}: {skipped} unrecognized dated rows; "
                                    f"{len(parsed)} rows ready to review.")
            finally:
                page.close()
            if len(drafts) >= MAX_REVIEW_ROWS:
                warnings.append(f"Review is limited to {MAX_REVIEW_ROWS} rows. Split large statements.")
                break
    return StatementScan(drafts=drafts[:MAX_REVIEW_ROWS], warnings=warnings)
