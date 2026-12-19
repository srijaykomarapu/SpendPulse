import base64
from io import BytesIO
import json
import os
from pathlib import Path
from threading import Lock

import cv2
import numpy as np
from PIL import Image, ImageOps, UnidentifiedImageError

from .contracts import Box

MAX_IMAGE_PIXELS = 20_000_000
ROOT = Path(__file__).resolve().parents[1]


def resize_long_side(image: np.ndarray, maximum: int) -> np.ndarray:
    height, width = image.shape[:2]
    scale = maximum / max(height, width)
    if scale >= 1:
        return image
    return cv2.resize(image, (max(1, round(width * scale)), max(1, round(height * scale))),
                      interpolation=cv2.INTER_AREA)


def decode_photo(content: bytes) -> np.ndarray:
    try:
        with Image.open(BytesIO(content), formats=("JPEG", "PNG", "WEBP")) as source:
            if source.width * source.height > MAX_IMAGE_PIXELS or min(source.size) < 32:
                raise ValueError("Use a photo of at least 32 × 32 pixels and at most 20 megapixels.")
            rgb = np.asarray(ImageOps.exif_transpose(source).convert("RGB"))
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError) as exc:
        raise ValueError("Upload a readable JPEG, PNG, or WebP photo.") from exc
    return resize_long_side(cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR), 2400)


class DetectorUnavailable(RuntimeError):
    pass


class ReceiptDetector:
    def __init__(self) -> None:
        self._model = None
        self._lock = Lock()
        self._weights = Path(os.getenv("RECEIPT_MODEL", str(ROOT / "models" / "yolo_receipt.pt")))
        self._device = os.getenv("RECEIPT_DEVICE", "cpu")
        self._image_size = 512

    def detect(self, image: np.ndarray) -> Box | None:
        sample = cv2.cvtColor(resize_long_side(image, 160), cv2.COLOR_BGR2GRAY)
        if sample.std() < 5:
            return None
        with self._lock:
            if self._model is None:
                if not self._weights.is_file():
                    raise DetectorUnavailable("Receipt detector weights are unavailable.")
                from ultralytics import YOLO

                metadata = self._weights.with_suffix(".json")
                if metadata.is_file():
                    self._image_size = int(json.loads(metadata.read_text(encoding="utf-8")).get("image_size", 512))
                self._model = YOLO(str(self._weights), task="detect")
            result = self._model.predict(image, imgsz=self._image_size, conf=0.50, max_det=3,
                                         device=self._device, verbose=False)[0]
        if result.boxes is None or len(result.boxes) == 0:
            return None
        index = int(result.boxes.conf.argmax().item())
        coordinates = np.clip(result.boxes.xyxyn[index].tolist(), 0, 1)
        x1, y1, x2, y2 = (float(value) for value in coordinates)
        if x2 - x1 < 0.03 or y2 - y1 < 0.03:
            return None
        return Box(x1=x1, y1=y1, x2=x2, y2=y2, confidence=float(result.boxes.conf[index].item()))

    def metrics(self) -> dict:
        path = self._weights.with_suffix(".json")
        if not self._weights.is_file() or not path.is_file():
            raise DetectorUnavailable("No validation metrics are available for the installed receipt detector.")
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            return {"dataset": data["dataset"], "base": data["base"], "split": data["evaluation_split"],
                    "images": ((data.get("splits") or {}).get("counts") or {}).get(data["evaluation_split"]),
                    "map50": data["mAP50"], "map50_95": data["mAP50-95"],
                    "precision": data["precision"], "recall": data["recall"]}
        except (OSError, ValueError, KeyError, TypeError) as error:
            raise DetectorUnavailable("The receipt validation metrics could not be read.") from error


def crop_box(image: np.ndarray, box: Box) -> np.ndarray:
    height, width = image.shape[:2]
    margin_x, margin_y = (box.x2 - box.x1) * 0.04, (box.y2 - box.y1) * 0.04
    x1 = max(0, int((box.x1 - margin_x) * width))
    y1 = max(0, int((box.y1 - margin_y) * height))
    x2 = min(width, int(np.ceil((box.x2 + margin_x) * width)))
    y2 = min(height, int(np.ceil((box.y2 + margin_y) * height)))
    return image[y1:y2, x1:x2]


def _rectify(image: np.ndarray) -> np.ndarray:
    height, width = image.shape[:2]
    # Search at reduced resolution and only accept a contour that covers most of the crop.
    small = resize_long_side(image, 720)
    edges = cv2.Canny(cv2.GaussianBlur(cv2.cvtColor(small, cv2.COLOR_BGR2GRAY), (5, 5), 0), 45, 130)
    edges = cv2.morphologyEx(edges, cv2.MORPH_CLOSE, np.ones((5, 5), dtype=np.uint8))
    contours, _ = cv2.findContours(edges, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    for contour in sorted(contours, key=cv2.contourArea, reverse=True)[:8]:
        if cv2.contourArea(contour) < 0.50 * small.shape[0] * small.shape[1]:
            break
        polygon = cv2.approxPolyDP(contour, 0.02 * cv2.arcLength(contour, True), True)
        if polygon.shape[0] != 4 or not cv2.isContourConvex(polygon):
            continue
        points = polygon.reshape(4, 2).astype(np.float32)
        points *= np.array([width / small.shape[1], height / small.shape[0]], dtype=np.float32)
        centered = points - points.mean(axis=0)
        clockwise = points[np.argsort(np.arctan2(centered[:, 1], centered[:, 0]))]
        top_left, top_right, bottom_right, bottom_left = np.roll(clockwise, -int(clockwise.sum(axis=1).argmin()), axis=0)
        target_width = round(max(np.linalg.norm(top_right - top_left), np.linalg.norm(bottom_right - bottom_left)))
        target_height = round(max(np.linalg.norm(bottom_left - top_left), np.linalg.norm(bottom_right - top_right)))
        if min(target_width, target_height) < 24:
            continue
        target = np.float32([[0, 0], [target_width - 1, 0],
                             [target_width - 1, target_height - 1], [0, target_height - 1]])
        matrix = cv2.getPerspectiveTransform(np.float32([top_left, top_right, bottom_right, bottom_left]), target)
        return cv2.warpPerspective(image, matrix, (target_width, target_height), borderMode=cv2.BORDER_REPLICATE)
    return image


def _deskew(gray: np.ndarray) -> np.ndarray:
    small = resize_long_side(gray, 760)
    edges = cv2.Canny(small, 50, 150)
    lines = cv2.HoughLinesP(edges, 1, np.pi / 180, 35, minLineLength=max(20, small.shape[1] // 8), maxLineGap=15)
    if lines is None:
        return gray
    angles = []
    for x1, y1, x2, y2 in lines[:, 0]:
        if x1 == x2:
            continue
        angle = np.degrees(np.arctan((float(y2) - y1) / (float(x2) - x1)))
        if abs(angle) <= 12:
            angles.append(angle)
    if len(angles) < 4:
        return gray
    angle = float(np.median(angles))
    if abs(angle) < 0.7:
        return gray
    height, width = gray.shape
    rotation = cv2.getRotationMatrix2D((width / 2, height / 2), angle, 1)
    margin = int(np.sin(np.radians(abs(angle))) * max(width, height)) + 2
    rotation[:, 2] += margin / 2
    return cv2.warpAffine(gray, rotation, (width + margin, height + margin),
                          flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_CONSTANT, borderValue=255)


def enhance_receipt(image: np.ndarray, box: Box | None, *, rectify: bool = True) -> np.ndarray:
    region = crop_box(image, box) if box else image
    rectified = _rectify(region) if rectify else region
    gray = cv2.cvtColor(rectified, cv2.COLOR_BGR2GRAY)
    straight = _deskew(gray)
    enhanced = cv2.createCLAHE(clipLimit=2.0, tileGridSize=(8, 8)).apply(straight)
    return cv2.cvtColor(enhanced, cv2.COLOR_GRAY2BGR)


def preview_url(image: np.ndarray) -> str:
    success, jpeg = cv2.imencode(".jpg", resize_long_side(image, 1100), [cv2.IMWRITE_JPEG_QUALITY, 80])
    if not success:
        raise ValueError("Could not create an enhanced preview.")
    return "data:image/jpeg;base64," + base64.b64encode(jpeg.tobytes()).decode("ascii")
