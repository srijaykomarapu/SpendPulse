import re
import unicodedata

URL_OR_HANDLE = re.compile(r"https?://\S+|www\.\S+|\b[a-z0-9._%+-]+@[a-z0-9.-]+\b")
PAYMENT_WORDS = re.compile(r"\b(?:upi|mmt|imps|neft|rtgs|dr|cr|debit|credit|pay)\b")
LONG_REFERENCE = re.compile(r"\b(?=[a-z0-9._-]*\d)(?=[a-z0-9._-]*[a-z])[a-z0-9._-]{8,}\b")
DIGITS = re.compile(r"\d+")
PUNCTUATION = re.compile(r"[^\w\s]", re.UNICODE)


def normalize_text(value: str) -> str:
    text = unicodedata.normalize("NFKC", value).casefold()
    return " ".join(text.split())


def clean_description(value: str) -> str:
    """Lowercase text with digits, reference IDs, handles, and punctuation removed.

    Underscores are kept so the ``mode_u_p_i`` / ``direction_expense`` style
    tokens built by the backend signal text survive as single tokens.
    """
    text = normalize_text(value)
    text = URL_OR_HANDLE.sub(" ", text)
    text = PAYMENT_WORDS.sub(" ", text)
    text = LONG_REFERENCE.sub(" ", text)
    text = DIGITS.sub(" ", text)
    text = PUNCTUATION.sub(" ", text)
    return " ".join(text.split())


def transaction_text(merchant: str = "", note: str = "", mode: str = "", direction: str = "") -> str:
    description = clean_description(f"{merchant} {note}")
    payment = re.sub(r"[^\w]+", "_", normalize_text(mode)).strip("_")
    return " ".join(part for part in (description, f"mode_{payment}" if payment else "",
                                      f"direction_{direction.lower()}" if direction else "") if part)
