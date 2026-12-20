import cv2
import numpy as np

from .ocr import OcrUnavailable, ReceiptOcr, TextRow, rows_from_spans
from .receipt import parse_bill
from .vision import resize_long_side


ROTATIONS = {90: cv2.ROTATE_90_CLOCKWISE, 180: cv2.ROTATE_180, 270: cv2.ROTATE_90_COUNTERCLOCKWISE}


def _rotate(image: np.ndarray, degrees: int) -> np.ndarray:
    return cv2.rotate(image, ROTATIONS[degrees]) if degrees else image


def _reading_score(rows: list[TextRow]) -> tuple[bool, bool, int]:
    draft, _ = parse_bill(rows)
    readable_words = sum(
        token.isalpha() and len(token) >= 3
        for row in rows for span in row.spans if span.confidence >= 0.55
        for token in span.text.split()
    )
    return draft.amount.value is not None, draft.date.value is not None, readable_words


def recognize_receipt(image: np.ndarray, ocr: ReceiptOcr) -> tuple[list[TextRow], np.ndarray, str, int]:
    small = resize_long_side(image, 1050)
    detected = ocr.orientation(small)
    rotation = detected if detected in ROTATIONS else 0
    oriented = _rotate(image, rotation)
    failure = None
    try:
        spans, engine = ocr.recognize(oriented)
    except OcrUnavailable as error:
        spans, engine, failure = [], "Tesseract", error
    rows = rows_from_spans(spans)
    best_score = _reading_score(rows)
    if best_score[0]:
        return rows, oriented, engine, rotation

    # OSD can be inconclusive on short or handwritten receipts. Probe smaller
    # images and only switch when a candidate recovers fields or more text.
    best_rotation = rotation
    for degrees in (0, *ROTATIONS):
        if degrees == rotation:
            continue
        probe = rows_from_spans(ocr.orientation_probe(_rotate(small, degrees)))
        score = _reading_score(probe)
        if score > best_score and (score[0] or score[1] or score[2] >= best_score[2] + 3):
            rows, best_score, best_rotation, engine = probe, score, degrees, "Tesseract"
            if score[0] and score[1]:
                break
    if best_rotation != rotation:
        oriented = _rotate(image, best_rotation)
        try:
            full, full_engine = ocr.recognize(oriented)
            full_rows = rows_from_spans(full)
            if _reading_score(full_rows) >= best_score:
                rows, engine = full_rows, full_engine
        except OcrUnavailable:
            pass  # Keep the usable small-image result if full-size OCR times out.
    if not rows and failure is not None:
        raise failure
    return rows, oriented, engine, best_rotation
