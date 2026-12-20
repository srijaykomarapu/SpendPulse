from dataclasses import dataclass
import logging
import os
from threading import Lock
from time import monotonic

import cv2
import numpy as np

from .settings import LITE_MODE

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class TextSpan:
    text: str
    confidence: float
    left: float
    top: float
    right: float
    bottom: float

    @property
    def middle(self) -> float:
        return (self.top + self.bottom) / 2


@dataclass(frozen=True)
class TextRow:
    spans: list[TextSpan]

    @property
    def text(self) -> str:
        return " ".join(span.text for span in self.spans)

    @property
    def confidence(self) -> float:
        return sum(span.confidence for span in self.spans) / len(self.spans)


def rows_from_spans(spans: list[TextSpan]) -> list[TextRow]:
    rows: list[list[TextSpan]] = []
    for span in sorted(spans, key=lambda item: item.middle):
        if rows:
            previous = rows[-1][0]
            tolerance = min(previous.bottom - previous.top, span.bottom - span.top) * 0.55
            if abs(span.middle - previous.middle) <= max(2, tolerance):
                rows[-1].append(span)
                continue
        rows.append([span])
    return [TextRow(sorted(row, key=lambda span: span.left)) for row in rows]


class OcrUnavailable(RuntimeError):
    pass


class OcrTimedOut(OcrUnavailable):
    pass


class ReceiptOcr:
    def __init__(self) -> None:
        self._paddle = None
        self._lock = Lock()
        self._paddle_retry_at = 0.0
        self._use_paddle = not LITE_MODE and os.getenv("OCR_ENGINE", "paddle").lower() != "tesseract"

    def recognize(self, image: np.ndarray, *, tesseract_timeout: int = 15) -> tuple[list[TextSpan], str]:
        with self._lock:
            paddle_ran = False
            if self._use_paddle and monotonic() >= self._paddle_retry_at:
                try:
                    spans = self._paddle_spans(image)
                    paddle_ran = True
                    if spans:
                        return spans, "PP-OCRv6"
                except Exception as error:
                    # OCR dependencies and the local model cache may be unavailable.
                    logger.warning("PaddleOCR unavailable (%s); trying Tesseract.", type(error).__name__)
                    self._paddle = None
                    self._paddle_retry_at = monotonic() + 60
            try:
                spans = self._tesseract_spans(image, timeout=tesseract_timeout)
                return spans, "Tesseract"
            except (ImportError, OSError, RuntimeError) as error:
                if paddle_ran:
                    return [], "PP-OCRv6"
                if str(error) == "Tesseract process timeout":
                    raise OcrTimedOut("Text recognition timed out on this image.") from error
                logger.warning("Tesseract could not run (%s).", type(error).__name__)
                raise OcrUnavailable("The text recognition service could not run.") from error

    def _paddle_spans(self, image: np.ndarray) -> list[TextSpan]:
        if self._paddle is None:
            from paddleocr import PaddleOCR

            self._paddle = PaddleOCR(
                ocr_version="PP-OCRv6",
                device=os.getenv("PADDLE_DEVICE", "cpu"),
                use_doc_orientation_classify=False,
                use_doc_unwarping=False,
                use_textline_orientation=True,
                enable_mkldnn=False,
                cpu_threads=4,
                text_rec_score_thresh=0.35,
            )
        spans = []
        for result in self._paddle.predict(image):
            texts = result["rec_texts"]
            scores = result["rec_scores"]
            for text, score, (left, top, right, bottom) in zip(texts, scores, result["rec_boxes"]):
                if text.strip():
                    spans.append(TextSpan(text.strip(), float(score), float(left), float(top), float(right), float(bottom)))
        return spans

    @staticmethod
    def _tesseract():
        import pytesseract

        if command := os.getenv("TESSERACT_CMD"):
            pytesseract.pytesseract.tesseract_cmd = command
        return pytesseract

    def orientation(self, image: np.ndarray) -> int:
        try:
            tesseract = self._tesseract()
            result = tesseract.image_to_osd(image, lang="osd", config="--dpi 150",
                                            output_type=tesseract.Output.DICT, timeout=5)
            if float(result["orientation_conf"]) >= 5:
                return int(result["rotate"])
        except (ImportError, OSError, RuntimeError, KeyError, ValueError):
            pass  # Sparse receipts may not contain enough printed text for OSD.
        return 0

    def orientation_probe(self, image: np.ndarray, *, timeout: int = 5) -> list[TextSpan]:
        try:
            return self._tesseract_spans(image, timeout=timeout, page_segmentation=11)
        except (ImportError, OSError, RuntimeError):
            return []

    def _tesseract_spans(self, image: np.ndarray, *, timeout: int, page_segmentation: int = 6) -> list[TextSpan]:
        pytesseract = self._tesseract()
        gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
        words = pytesseract.image_to_data(gray, lang="eng", config=f"--psm {page_segmentation}", timeout=timeout,
                                         output_type=pytesseract.Output.DICT)
        spans = []
        for index, text in enumerate(words["text"]):
            confidence = float(words["conf"][index]) / 100
            if not text.strip() or confidence < 0.15:
                continue
            left, top, width, height = (words[key][index] for key in ("left", "top", "width", "height"))
            spans.append(TextSpan(text.strip(), confidence, left, top, left + width, top + height))
        return spans
