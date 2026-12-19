from decimal import Decimal
from typing import Literal

from pydantic import BaseModel, Field


class FieldValue(BaseModel):
    value: str | None = None
    confidence: float = Field(default=0, ge=0, le=1)


class ReviewDraft(BaseModel):
    merchant: FieldValue = FieldValue()
    date: FieldValue = FieldValue()
    amount: FieldValue = FieldValue()
    tax: FieldValue = FieldValue()
    category: FieldValue = FieldValue()
    direction: Literal["EXPENSE", "INCOME"] | None = None
    payment_mode: str | None = None
    note: str | None = None


class Box(BaseModel):
    # Coordinates are normalized against the orientation-corrected input image.
    x1: float
    y1: float
    x2: float
    y2: float
    confidence: float


class Detection(BaseModel):
    box: Box | None
    preview: str | None = None


class ReceiptItem(BaseModel):
    item_name: str
    quantity: Decimal | None = Field(default=Decimal("1"), gt=0)
    unit_price: Decimal | None = None
    total_price: Decimal = Field(gt=0)
    category: str | None = None
    confidence: float = Field(default=0, ge=0, le=1)


class BillScan(BaseModel):
    draft: ReviewDraft
    box: Box | None
    preview: str
    engine: str
    warnings: list[str] = Field(default_factory=list)
    # Flat convenience view of the draft fields, plus normalized store and items.
    merchant: str | None = None
    normalized_merchant: str | None = None
    date: str | None = None
    amount: str | None = None
    tax: str | None = None
    confidence: float = Field(default=0, ge=0, le=1)
    items: list[ReceiptItem] = Field(default_factory=list)


class StatementScan(BaseModel):
    drafts: list[ReviewDraft]
    warnings: list[str]
