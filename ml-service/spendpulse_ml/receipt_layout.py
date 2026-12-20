import re


ITEM_COLUMNS = re.compile(r"\b(?:items?|particulars|description|qty|quantity|rate|amount|price|amt)\b", re.I)
PACKAGED_PRODUCT = re.compile(r"^\s*(?:\d+\s+)?(?:bags?|boxes|box|packs?|packets?|bottles?|cans?|jars?)\s+of\b", re.I)
PRICED_PRODUCT = re.compile(r"(?:^|[\s₹$])\d[\d,]*(?:\.\d{2}|\s*/\s*[-−])\s*$")


def is_item_header(text: str) -> bool:
    return (bool(re.fullmatch(r"\s*(?:items?|particulars|description)\s*", text, re.I))
            or bool(re.search(r"\bdescription of goods\b", text, re.I))
            or len(ITEM_COLUMNS.findall(text)) >= 2)


def is_product_row(text: str) -> bool:
    return bool(PACKAGED_PRODUCT.search(text) or PRICED_PRODUCT.search(text))
