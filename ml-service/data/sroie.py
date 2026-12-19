"""Load SROIE v2 test images and entity labels, without extracting bundled model files."""

from collections.abc import Iterator
from pathlib import Path, PurePosixPath
import json
from zipfile import ZipFile


def examples(source: Path) -> Iterator[tuple[str, bytes, dict]]:
    if source.is_file():
        with ZipFile(source) as archive:
            names = set(archive.namelist())
            for name in sorted(names):
                path = PurePosixPath(name)
                if len(path.parts) >= 3 and path.parts[-3:-1] == ("test", "img"):
                    label = str(path.parents[1] / "entities" / (path.stem + ".txt"))
                    if label in names:
                        yield path.stem, archive.read(name), json.loads(archive.read(label).decode("utf-8-sig"))
        return
    for image in sorted(source.rglob("*")):
        if image.is_file() and image.parent.name == "img" and image.parent.parent.name == "test":
            label = image.parent.parent / "entities" / (image.stem + ".txt")
            if label.is_file():
                yield image.stem, image.read_bytes(), json.loads(label.read_text(encoding="utf-8-sig"))
