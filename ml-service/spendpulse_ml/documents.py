from collections.abc import Iterator
from contextlib import contextmanager

import cv2
import numpy as np
import pypdfium2 as pdfium

from .ocr import TextSpan

MAX_PDF_PAGES = 10
MAX_PDF_CHARACTERS = 25_000


@contextmanager
def open_pdf(content: bytes) -> Iterator[pdfium.PdfDocument]:
    try:
        document = pdfium.PdfDocument(content)
    except pdfium.PdfiumError as error:
        raise ValueError("Upload a readable PDF without password protection.") from error
    try:
        if not 1 <= len(document) <= MAX_PDF_PAGES:
            raise ValueError(f"Upload a PDF of 1–{MAX_PDF_PAGES} pages.")
        yield document
    except pdfium.PdfiumError as error:
        raise ValueError("The PDF contains a page that could not be read.") from error
    finally:
        document.close()


def render_page(page: pdfium.PdfPage) -> np.ndarray:
    width, height = page.get_size()
    if min(width, height) < 1:
        raise ValueError("Invalid PDF page size.")
    bitmap = page.render(scale=min(3.0, 2100 / max(width, height)))
    try:
        return cv2.cvtColor(np.asarray(bitmap.to_pil().convert("RGB")), cv2.COLOR_RGB2BGR)
    finally:
        bitmap.close()


def text_layer(page: pdfium.PdfPage) -> list[TextSpan]:
    text_page = page.get_textpage()
    try:
        size = text_page.count_chars()
        if size > MAX_PDF_CHARACTERS:
            raise ValueError("The PDF contains too much text on one page.")
        return _extract_words(text_page, size, page.get_height())
    finally:
        text_page.close()


def _extract_words(text_page: pdfium.PdfTextPage, size: int, page_height: float) -> list[TextSpan]:
    words: list[TextSpan] = []
    current: list[tuple[str, float, float, float, float]] = []

    def finish_word() -> None:
        if not current:
            return
        words.append(TextSpan("".join(char[0] for char in current), 1.0, min(char[1] for char in current),
                              min(char[2] for char in current), max(char[3] for char in current),
                              max(char[4] for char in current)))
        current.clear()

    for index in range(size):
        character = text_page.get_text_range(index, 1, errors="ignore")
        if not character or character.isspace() or character == "\x00":
            finish_word()
            continue
        try:
            left, bottom, right, top = text_page.get_charbox(index, loose=True)
        except pdfium.PdfiumError:
            finish_word()
            continue
        y1, y2 = page_height - top, page_height - bottom
        if current:
            _, previous_left, previous_y, previous_right, previous_bottom = current[-1]
            height = max(1, previous_bottom - previous_y)
            if left - previous_right > height * 0.35 or left < previous_left - 2 or abs(y1 - previous_y) > height * 0.6:
                finish_word()
        current.append((character, left, y1, right, y2))
    finish_word()
    return words
