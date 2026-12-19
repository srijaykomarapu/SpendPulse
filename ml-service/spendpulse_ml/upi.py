import re
from urllib.parse import parse_qs, urlsplit

from .contracts import ReviewDraft
from .receipt import DATE_RE, as_money, currency_text, field, read_date

HANDLE = re.compile(r"(?<![a-z0-9._-])([a-z0-9._-]{2,100}@[a-z][a-z0-9._-]{1,39})(?![a-z0-9._-])", re.I)
NUMBER = r"(?:\d{1,3}(?:,\d{2,3})+|\d{1,12})(?:\.\d{1,2})?"
AMOUNT_FIELD = re.compile(rf"(?:\b(?:amt|amount)\s*[:=]\s*|\b(?:INR|Rs\.?)\s*|₹\s*)({NUMBER})(?![\d.,])", re.I)
SLASH_PREFIX = re.compile(r"^\s*UPI\s*/\s*(DR|CR|DEBIT|CREDIT)\s*/", re.I)


def _normalized_handle(text: str) -> str | None:
    match = HANDLE.search(text)
    return match.group().lower() if match else None


def _handle_name(handle: str) -> str:
    return re.sub(r"[._-]+", " ", handle.split("@", 1)[0]).strip().title()


def parse_upi(text: str) -> ReviewDraft:
    text = text.strip()
    if text.lower().startswith("upi://"):
        return _parse_payment_uri(text)
    prefix = SLASH_PREFIX.match(text)
    if not prefix:
        raise ValueError("Use a UPI/DR/... or UPI/CR/... description or a upi://pay link.")

    handle = _normalized_handle(text)
    direction = "EXPENSE" if prefix.group(1).upper() in {"DR", "DEBIT"} else "INCOME"
    draft = ReviewDraft(direction=direction, payment_mode="UPI", note=handle)
    body = DATE_RE.sub("", text[prefix.end():])
    amount = AMOUNT_FIELD.search(body)
    body = AMOUNT_FIELD.sub("", body)
    parts = [part.strip() for part in body.split("/") if part.strip()]
    # A decimal looks like a money field; a bare integer is often the UPI reference.
    decimal = next((part for part in reversed(parts) if re.fullmatch(rf"{NUMBER}", part) and "." in part), None)
    amount_text = amount.group(1) if amount else decimal
    if amount_text and as_money(amount_text) > 0:
        draft.amount = field(currency_text(as_money(amount_text)), 0.97 if amount else 0.68)
    if parsed := read_date(text):
        value, certainty = parsed
        draft.date = field(value, 0.96 * certainty)

    name = next((part for part in parts if any(char.isalpha() for char in part)
                 and not HANDLE.search(part) and not re.match(r"^(?:ref|utr|rrn|date)\s*[:=]", part, re.I)
                 and not re.fullmatch(r"[A-Z]{4}0[A-Z0-9]{6}", part)), None)
    if name:
        draft.merchant = field(name[:200], 0.78)
    elif handle:
        draft.merchant = field(_handle_name(handle), 0.62)
    if not draft.merchant.value and not draft.amount.value:
        raise ValueError("No payee or explicit amount was found in the UPI description.")
    return draft


def _parse_payment_uri(text: str) -> ReviewDraft:
    url = urlsplit(text)
    if url.scheme.lower() != "upi" or url.netloc.lower() != "pay" or url.path not in ("", "/"):
        raise ValueError("Only upi://pay links are supported.")
    params = parse_qs(url.query, max_num_fields=30)
    allowed = ("pa", "pn", "am", "cu", "tn")
    if any(len(params.get(key, [])) > 1 for key in allowed):
        raise ValueError("The UPI link contains duplicate payment fields.")
    values = {key: params.get(key, [""])[0].strip() for key in allowed}
    if values["cu"] and values["cu"].upper() != "INR":
        raise ValueError("Only INR is supported.")
    handle = _normalized_handle(values["pa"])
    if not handle or handle != values["pa"].lower():
        raise ValueError("The UPI link needs a valid payee handle.")
    note = " · ".join(filter(None, (handle, values["tn"])))[:1000]
    draft = ReviewDraft(merchant=field(values["pn"][:200] or _handle_name(handle), 0.98 if values["pn"] else 0.62),
                        direction="EXPENSE", payment_mode="UPI", note=note)
    if values["am"]:
        if not re.fullmatch(NUMBER, values["am"]) or as_money(values["am"]) <= 0:
            raise ValueError("The payment link amount must be a positive INR amount.")
        draft.amount = field(currency_text(as_money(values["am"])), 0.99)
    return draft
