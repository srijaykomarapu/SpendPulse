"""Validate a one-class YOLO dataset and prepare reproducible, disjoint splits."""

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
import random
import shutil

IMAGE_TYPES = {".jpg", ".jpeg", ".png", ".webp", ".bmp"}
SPLIT_NAMES = {"train": ("train",), "val": ("val", "valid", "validation"), "test": ("test",)}


def split_paths(source: Path, split: str) -> tuple[Path, Path] | None:
    for alias in SPLIT_NAMES[split]:
        for images, labels in [
            (source / "images" / alias, source / "labels" / alias),
            (source / alias / "images", source / alias / "labels"),
        ]:
            if images.is_dir() and labels.is_dir():
                return images, labels
    return None


def check_label(label: Path) -> None:
    for line_number, line in enumerate(label.read_text(encoding="utf-8-sig").splitlines(), 1):
        if not line.strip():  # An explicitly empty label is a background image.
            continue
        parts = line.split()
        try:
            category, x, y, width, height = map(float, parts)
            valid = (
                category == 0
                and all(math.isfinite(value) and 0 <= value <= 1 for value in (x, y, width, height))
                and width > 0
                and height > 0
                and min(x - width / 2, y - height / 2) >= -0.001
                and max(x + width / 2, y + height / 2) <= 1.001
            )
        except ValueError:
            valid = False
        if not valid:
            raise ValueError(f"{label}:{line_number}: expected a normalized class-0 YOLO box")


def prepare(source: Path, output: Path, seed: int) -> dict:
    if output.exists():
        raise ValueError("Choose a new output directory; existing splits are never overwritten.")
    if not split_paths(source, "train"):
        candidates = sorted({path.parent for path in source.rglob("data.yaml") if split_paths(path.parent, "train")})
        if len(candidates) != 1:
            raise ValueError("Pass the extracted dataset directory containing the train and validation folders.")
        source = candidates[0]
    assigned: dict[str, list[tuple[Path, Path, str]]] = {"train": [], "val": [], "test": []}
    seen_images: set[str] = set()
    source_splits: dict[str, str] = {}
    skipped: Counter[str] = Counter()

    # Keep held-out images if a source image or exact duplicate occurs in more than one split.
    for split in ("test", "val", "train"):
        paths = split_paths(source, split)
        if not paths:
            continue
        images, labels = paths
        for image in sorted(images.rglob("*")):
            if image.suffix.lower() not in IMAGE_TYPES or not image.is_file():
                continue
            label = labels / image.relative_to(images).with_suffix(".txt")
            if not label.is_file():
                skipped["missing_label"] += 1
                continue
            check_label(label)
            digest = hashlib.sha256(image.read_bytes()).hexdigest()
            # Roboflow exports append .rf.<augmentation ID> to the source stem.
            group = image.stem.lower().split(".rf.", 1)[0]
            if digest in seen_images or source_splits.get(group, split) != split:
                skipped["duplicate_or_split_overlap"] += 1
                continue
            seen_images.add(digest)
            source_splits[group] = split
            assigned[split].append((image, label, group))

    if not assigned["test"]:
        groups = sorted({item[2] for item in assigned["train"]})
        if len(groups) < 3:
            raise ValueError("At least three distinct training images are needed to carve out a test split.")
        held_out = set(random.Random(seed).sample(groups, max(1, round(0.15 * len(groups)))))
        assigned["test"] = [item for item in assigned["train"] if item[2] in held_out]
        assigned["train"] = [item for item in assigned["train"] if item[2] not in held_out]
    if not all(assigned.values()):
        raise ValueError("The prepared dataset needs nonempty train, validation, and test splits.")

    for split, items in assigned.items():
        image_dir = output / "images" / split
        label_dir = output / "labels" / split
        image_dir.mkdir(parents=True)
        label_dir.mkdir(parents=True)
        for index, (image, label, _) in enumerate(items):
            shutil.copyfile(image, image_dir / f"{index:05}{image.suffix.lower()}")
            shutil.copyfile(label, label_dir / f"{index:05}.txt")
    config = {"path": output.resolve().as_posix(), "train": "images/train", "val": "images/val",
              "test": "images/test", "names": ["receipt"]}
    # JSON is a YAML subset accepted by Ultralytics and avoids a prep-only dependency.
    (output / "data.yaml").write_text(json.dumps(config, indent=2), encoding="utf-8")
    manifest = {"counts": {split: len(items) for split, items in assigned.items()}, "skipped": dict(skipped),
                "seed": seed}
    (output / "splits.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Extracted Mendeley V3 or Kaggle dataset")
    parser.add_argument("output", type=Path, help="New directory for validated splits")
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()
    print(json.dumps(prepare(args.source, args.output, args.seed), indent=2))
