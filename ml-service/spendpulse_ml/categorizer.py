"""Per-user incremental candidates and holdout-gated classifier promotion."""

from copy import deepcopy
from functools import cached_property
import hashlib
import os
from pathlib import Path
from tempfile import NamedTemporaryFile
from threading import Lock
from uuid import UUID, uuid4

import joblib
import numpy as np
from scipy.sparse import vstack
from sklearn.metrics import f1_score

from .category_features import normalize_text, transaction_text

ROOT = Path(__file__).resolve().parents[1]


class CategoryModelUnavailable(RuntimeError):
    pass


class Categorizer:
    def __init__(self) -> None:
        self.baseline_path = Path(os.getenv("CATEGORY_BASELINE", str(ROOT / "models" / "category_baseline.joblib")))
        self.personal_dir = Path(os.getenv("CATEGORY_PERSONAL_DIR", str(ROOT / "models" / "personal")))
        self.locks = [Lock() for _ in range(32)]

    @cached_property
    def baseline(self) -> dict:
        if not self.baseline_path.is_file():
            raise CategoryModelUnavailable("Train the baseline category model first.")
        data = joblib.load(self.baseline_path)
        data["fingerprint"] = hashlib.sha256(self.baseline_path.read_bytes()).hexdigest()
        return data

    def status(self) -> dict:
        return self.baseline["metadata"]

    def predict(self, owner: UUID, artifact: UUID | None, texts: list[str]) -> list[dict]:
        classifier = self._active(owner, artifact)
        features = self.baseline["vectorizer"].transform([transaction_text(note=text) for text in texts])
        probabilities = classifier.predict_proba(features)
        choices = probabilities.argmax(axis=1)
        return [{"category": str(classifier.classes_[choice]), "confidence": round(float(row[choice]), 4)}
                for row, choice in zip(probabilities, choices, strict=True)]

    def predict_items(self, texts: list[str]) -> list[str]:
        """Baseline-only categories for receipt line items; never raises."""
        if not texts:
            return []
        try:
            classifier = self.baseline["classifier"]
            features = self.baseline["vectorizer"].transform([transaction_text(note=text) for text in texts])
            choices = classifier.predict_proba(features).argmax(axis=1)
            return [str(classifier.classes_[choice]) for choice in choices]
        except Exception:
            return ["Uncategorized"] * len(texts)

    def feedback(self, owner: UUID, revision: int, corrections: list) -> dict:
        with self.locks[owner.int % len(self.locks)]:
            working = self._working(owner, revision, corrections)
            return {"revision": working["revision"], "trained_count": len(working["ids"])}

    def retrain(self, owner: UUID, active: UUID | None, revision: int, corrections: list) -> dict:
        with self.locks[owner.int % len(self.locks)]:
            baseline = self.baseline
            active_f1 = self._score(self._active(owner, active))
            working = self._working(owner, revision, corrections)
            effective = self._effective(corrections)
            if not effective:
                return {"previous_macro_f1": active_f1, "macro_f1": active_f1, "trained_count": 0,
                        "promoted": False, "artifact_key": None}
            candidate = deepcopy(working["classifier"])
            corrections_x = baseline["vectorizer"].transform([transaction_text(note=item.text) for item, _ in effective])
            labels = np.concatenate((baseline["train_y"], [label for _, label in effective]))
            train = vstack((baseline["train_x"], corrections_x), format="csr")
            weights = np.concatenate((np.ones(len(baseline["train_y"])), np.full(len(effective), 3.0)))
            order = np.random.default_rng(baseline["metadata"]["seed"]).permutation(len(labels))
            candidate.partial_fit(train[order], labels[order], sample_weight=weights[order])
            macro_f1 = self._score(candidate)
            promoted = macro_f1 > active_f1 + 1e-12
            artifact = uuid4() if promoted else None
            if artifact:
                self._store(self.personal_dir / str(owner) / f"{artifact}.joblib",
                            {"fingerprint": baseline["fingerprint"], "classifier": candidate})
            return {"previous_macro_f1": active_f1, "macro_f1": macro_f1, "trained_count": len(effective),
                    "promoted": promoted, "artifact_key": str(artifact) if artifact else None}

    def _effective(self, corrections: list) -> list[tuple]:
        categories = {normalize_text(str(label)): str(label) for label in self.baseline["classifier"].classes_}
        latest = {}
        for item in corrections:
            key = normalize_text(item.text)
            latest.pop(key, None)
            latest[key] = item
        return [(item, categories[normalize_text(item.category)]) for item in latest.values()
                if normalize_text(item.category) in categories]

    def _working(self, owner: UUID, revision: int, corrections: list) -> dict:
        baseline = self.baseline
        path = self.personal_dir / str(owner) / "working.joblib"
        existing = joblib.load(path) if path.is_file() else None
        if existing and existing["fingerprint"] == baseline["fingerprint"] and existing["revision"] >= revision:
            return existing
        effective = self._effective(corrections)
        identifiers = [str(item.id) for item, _ in effective]
        previous = existing["ids"] if existing and existing["fingerprint"] == baseline["fingerprint"] else []
        incremental = bool(previous) and identifiers[:len(previous)] == previous
        classifier = deepcopy(existing["classifier"] if incremental else baseline["classifier"])
        outstanding = effective[len(previous):] if incremental else effective
        if outstanding:
            features = baseline["vectorizer"].transform([transaction_text(note=item.text) for item, _ in outstanding])
            for index, (_, label) in enumerate(outstanding):
                classifier.partial_fit(features[index], [label], sample_weight=[3.0])
        result = {"fingerprint": baseline["fingerprint"], "classifier": classifier, "revision": revision, "ids": identifiers}
        if revision:
            self._store(path, result)
        return result

    def _active(self, owner: UUID, artifact: UUID | None):
        if artifact is None:
            return self.baseline["classifier"]
        path = self.personal_dir / str(owner) / f"{artifact}.joblib"
        if not path.is_file():
            raise CategoryModelUnavailable("The active category model is missing for this account.")
        model = joblib.load(path)
        if model["fingerprint"] != self.baseline["fingerprint"]:
            # The baseline was retrained; fall back to it (merchant rules and
            # corrections still replay on the next retrain) instead of failing.
            return self.baseline["classifier"]
        return model["classifier"]

    def _score(self, classifier) -> float:
        baseline = self.baseline
        return float(f1_score(baseline["test_y"], classifier.predict(baseline["test_x"]), average="macro",
                              labels=baseline["metadata"]["holdout_categories"], zero_division=0))

    @staticmethod
    def _store(path: Path, state: dict) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        with NamedTemporaryFile(dir=path.parent, suffix=".joblib", delete=False) as handle:
            temporary = Path(handle.name)
        try:
            joblib.dump(state, temporary, compress=3)
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)
