import logging
from typing import Annotated

from fastapi import FastAPI, File, Form, HTTPException, UploadFile
import numpy as np
from pydantic import BaseModel, Field

from .contracts import BillScan, Box, Detection, ReviewDraft, StatementScan
from .category_routes import model as category_model
from .category_routes import router as category_router
from .documents import open_pdf, render_page
from .line_items import extract_line_items
from .ocr import OcrUnavailable, ReceiptOcr, rows_from_spans
from .receipt import parse_bill
from .statements import parse_statement
from .subscriptions import DetectionRequest, Recurrence, detect
from .upi import parse_upi
from .vision import DetectorUnavailable, ReceiptDetector, decode_photo, enhance_receipt, preview_url

logger = logging.getLogger(__name__)
app = FastAPI(title="SpendPulse Capture", version="0.3.0")
app.include_router(category_router)
detector = ReceiptDetector()
ocr = ReceiptOcr()
FRAME_LIMIT = 1024 * 1024
DOCUMENT_LIMIT = 8 * 1024 * 1024


class UpiRequest(BaseModel):
    text: str = Field(min_length=1, max_length=2048)


def content_of(file: UploadFile, limit: int) -> bytes:
    try:
        content = file.file.read(limit + 1)
    finally:
        file.file.close()
    if len(content) > limit:
        raise HTTPException(413, "The uploaded file exceeds the allowed size.")
    if not content:
        raise ValueError("Choose a nonempty file.")
    return content


def locate_receipt(image: np.ndarray) -> Box | None:
    try:
        return detector.detect(image)
    except DetectorUnavailable:
        raise
    except (ImportError, OSError, RuntimeError) as error:
        logger.warning("Receipt detection unavailable (%s).", type(error).__name__)
        raise DetectorUnavailable("Receipt detection could not load or run.") from error


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.post("/detect-subscriptions", response_model=list[Recurrence])
def detect_subscriptions(request: DetectionRequest) -> list[Recurrence]:
    return detect(request)


@app.get("/detector-metrics")
def detector_metrics() -> dict:
    try:
        return detector.metrics()
    except DetectorUnavailable as error:
        raise HTTPException(404, str(error)) from error


@app.post("/detect-bill", response_model=Detection)
def detect_bill(file: Annotated[UploadFile, File()], preview: Annotated[bool, Form()] = True) -> Detection:
    try:
        image = decode_photo(content_of(file, FRAME_LIMIT))
        box = locate_receipt(image)
        return Detection(box=box, preview=preview_url(enhance_receipt(image, box)) if preview else None)
    except ValueError as error:
        raise HTTPException(422, str(error)) from error
    except DetectorUnavailable as error:
        raise HTTPException(503, str(error)) from error


@app.post("/scan-bill", response_model=BillScan)
def scan_bill(file: Annotated[UploadFile, File()]) -> BillScan:
    warnings = []
    try:
        content = content_of(file, DOCUMENT_LIMIT)
        if content.startswith(b"%PDF-"):
            with open_pdf(content) as document:
                page = document[0]
                try:
                    image = render_page(page)
                finally:
                    page.close()
                if len(document) > 1:
                    warnings.append("Scanned the first page. Use the Inbox for multi-page statements.")
        else:
            image = decode_photo(content)
        try:
            box = locate_receipt(image)
        except DetectorUnavailable:
            box = None
            warnings.append("The detector was unavailable. OCR used the full image.")
        if not box and not warnings:
            warnings.append("No receipt box was found. OCR used the full image.")
        enhanced = enhance_receipt(image, box)
        items = []
        normalized_merchant = None
        try:
            spans, engine = ocr.recognize(enhanced)
            rows = rows_from_spans(spans)
            draft, store = parse_bill(rows)
            normalized_merchant = store.normalized_merchant if store else None
            items = extract_line_items(rows)
            categories = category_model.predict_items([item.item_name for item in items])
            for item, category in zip(items, categories, strict=True):
                item.category = category
            if not spans:
                warnings.append("No text was recognized. Fill in the review fields or try another photo.")
        except OcrUnavailable as error:
            engine = "Unavailable"
            draft = ReviewDraft(direction="EXPENSE")
            warnings.append(str(error) + " Fill in the review fields manually.")
        return BillScan(draft=draft, box=box, preview=preview_url(enhanced), engine=engine, warnings=warnings,
                        merchant=draft.merchant.value, normalized_merchant=normalized_merchant,
                        date=draft.date.value, amount=draft.amount.value, tax=draft.tax.value,
                        confidence=draft.merchant.confidence, items=items)
    except ValueError as error:
        raise HTTPException(422, str(error)) from error


@app.post("/parse-statement", response_model=StatementScan)
def scan_statement(file: Annotated[UploadFile, File()]) -> StatementScan:
    try:
        content = content_of(file, DOCUMENT_LIMIT)
        if not content.startswith(b"%PDF-"):
            raise ValueError("Choose a PDF statement.")
        return parse_statement(content, ocr)
    except ValueError as error:
        raise HTTPException(422, str(error)) from error


@app.post("/parse-upi", response_model=ReviewDraft)
def upi(request: UpiRequest) -> ReviewDraft:
    try:
        return parse_upi(request.text)
    except ValueError as error:
        raise HTTPException(422, str(error)) from error
