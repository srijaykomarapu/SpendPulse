"""Fit the TF-IDF/SGD baseline and publish a frozen, description-grouped holdout.

The 459-row holdout is selected before any model is trained and never used
for tuning. Hyperparameters (alpha, learning rate, class-weight scheme, and
whether payment-mode/direction tokens are kept) are chosen by 3-fold
StratifiedGroupKFold cross-validation on the training split only.
"""

import argparse
import itertools
import json
from pathlib import Path

import joblib
import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import SGDClassifier
from sklearn.metrics import classification_report, f1_score
from sklearn.model_selection import StratifiedGroupKFold
from sklearn.pipeline import FeatureUnion

from data.daily_transactions import load_transactions

ROOT = Path(__file__).resolve().parent
DATASET = "Kaggle prasad22/daily-transactions-dataset"
WORD_NGRAMS = (1, 2)
CHAR_NGRAMS = (3, 5)
ALPHAS = (3e-5, 1e-4, 3e-4)
ETA0S = (0.02, 0.05)
WEIGHT_SCHEMES = ("balanced",)
CONTEXT_TOKEN_CHOICES = (False, True)


def make_vectorizer() -> FeatureUnion:
    return FeatureUnion([
        ("words", TfidfVectorizer(ngram_range=WORD_NGRAMS, min_df=2, sublinear_tf=True)),
        ("characters", TfidfVectorizer(analyzer="char_wb", ngram_range=CHAR_NGRAMS,
                                       min_df=2, max_features=20_000, sublinear_tf=True)),
    ])


def strip_context_tokens(texts):
    """Drop mode_*/direction_* tokens (dataset account names do not transfer to app modes)."""
    return texts.str.replace(r"\b(?:mode_\S+|direction_\S+)", "", regex=True).str.strip()


def sample_weights(labels: np.ndarray, scheme: str) -> np.ndarray:
    """Per-sample weights for the initial fit.

    ``SGDClassifier(class_weight="balanced")`` is unavailable to
    ``partial_fit()`` callers afterwards, so the equivalent weights are
    computed explicitly here; later corrections pass their own weights.
    """
    classes = np.unique(labels)
    counts = {c: int(np.sum(labels == c)) for c in classes}
    if scheme == "balanced":
        weights = {c: len(labels) / (len(classes) * counts[c]) for c in classes}
    else:  # sqrt: gentler balancing for very rare classes
        raw = {c: 1.0 / np.sqrt(counts[c]) for c in classes}
        mean = float(np.mean(list(raw.values())))
        weights = {c: value / mean for c, value in raw.items()}
    return np.array([weights[c] for c in labels])


def fit_classifier(features, labels: np.ndarray, config: dict, seed: int) -> SGDClassifier:
    classifier = SGDClassifier(loss="log_loss", alpha=config["alpha"], max_iter=1000,
                               random_state=seed, learning_rate="constant", eta0=config["eta0"])
    classifier.fit(features, labels, sample_weight=sample_weights(labels, config["weight_scheme"]))
    return classifier


def search_hyperparameters(train_rows, seed: int) -> tuple[dict, list[dict]]:
    """3-fold grouped CV on the training split only; the holdout is never touched."""
    labels = train_rows["category"].to_numpy(dtype=str)
    texts = {"keep": train_rows["text"], "strip": strip_context_tokens(train_rows["text"])}
    cv = StratifiedGroupKFold(n_splits=3, shuffle=True, random_state=seed)
    results = []
    for strip, eta0, scheme, alpha in itertools.product(CONTEXT_TOKEN_CHOICES, ETA0S, WEIGHT_SCHEMES, ALPHAS):
        config = {"strip_context_tokens": strip, "eta0": eta0, "weight_scheme": scheme, "alpha": alpha}
        scores = []
        for fold_train, fold_valid in cv.split(texts["strip" if strip else "keep"], labels, groups=train_rows["group"]):
            vectorizer = make_vectorizer()
            fold_texts = texts["strip" if strip else "keep"]
            train_features = vectorizer.fit_transform(fold_texts.iloc[fold_train])
            valid_features = vectorizer.transform(fold_texts.iloc[fold_valid])
            model = fit_classifier(train_features, labels[fold_train], config, seed)
            scores.append(f1_score(labels[fold_valid], model.predict(valid_features),
                                   average="macro", zero_division=0))
        result = {**config, "cv_macro_f1": float(np.mean(scores)), "cv_std": float(np.std(scores))}
        results.append(result)
        print(f"cv strip={strip} eta0={eta0} weights={scheme} alpha={alpha:g} -> {result['cv_macro_f1']:.4f}", flush=True)
    best = max(results, key=lambda item: item["cv_macro_f1"])
    return best, results


def train(source: Path, output: Path, seed: int) -> dict:
    rows = load_transactions(source)
    labels = set(rows["category"])
    if len(labels) < 2 or len(rows) < 20:
        raise ValueError("At least two categories and enough labeled rows are required.")
    splits = StratifiedGroupKFold(n_splits=5, shuffle=True, random_state=seed)
    choices = [(train, test) for train, test in splits.split(rows["text"], rows["category"], groups=rows["group"])
               if set(rows.iloc[train]["category"]) == labels]
    if not choices:
        raise ValueError("No split retained every category in the training set.")
    # Pick by category coverage and row count before training any model.
    train_ids, test_ids = max(choices, key=lambda pair: (rows.iloc[pair[1]]["category"].nunique(),
                                                        -abs(len(pair[1]) - len(rows) / 5)))
    train_rows, test_rows = rows.iloc[train_ids], rows.iloc[test_ids]

    selected, cv_results = search_hyperparameters(train_rows, seed)
    train_texts = strip_context_tokens(train_rows["text"]) if selected["strip_context_tokens"] else train_rows["text"]
    test_texts = strip_context_tokens(test_rows["text"]) if selected["strip_context_tokens"] else test_rows["text"]
    vectorizer = make_vectorizer()
    train_x = vectorizer.fit_transform(train_texts)
    test_x = vectorizer.transform(test_texts)
    train_y, test_y = train_rows["category"].to_numpy(dtype=str), test_rows["category"].to_numpy(dtype=str)
    classifier = fit_classifier(train_x, train_y, selected, seed)
    predictions = classifier.predict(test_x)
    holdout_labels = np.unique(test_y)
    report = classification_report(test_y, predictions, labels=holdout_labels, zero_division=0, output_dict=True)
    macro_f1 = float(f1_score(test_y, predictions, average="macro", labels=holdout_labels, zero_division=0))
    weighted_f1 = float(f1_score(test_y, predictions, average="weighted", labels=holdout_labels, zero_division=0))
    from collections import Counter
    metadata = {"version": 1, "dataset": DATASET, "seed": seed, "macro_f1": macro_f1, "weighted_f1": weighted_f1,
                "training_rows": len(train_y), "holdout_rows": len(test_y),
                "categories": sorted(labels), "holdout_categories": holdout_labels.tolist(),
                "per_class_f1": {label: float(report[label]["f1-score"]) for label in holdout_labels},
                "per_class": {label: report[label] for label in holdout_labels},
                "train_counts": dict(sorted(Counter(train_y).items())),
                "holdout_counts": dict(sorted(Counter(test_y).items())),
                "hyperparameters": selected,
                "hyperparameter_search": {"method": "3-fold StratifiedGroupKFold on the training split only",
                                          "results": cv_results}}
    output.parent.mkdir(parents=True, exist_ok=True)
    joblib.dump({"vectorizer": vectorizer, "classifier": classifier, "train_x": train_x, "train_y": train_y,
                 "test_x": test_x, "test_y": test_y, "metadata": metadata}, output, compress=3)
    output.with_suffix(".json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    (output.parent / "metrics.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    return metadata


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dataset", type=Path)
    parser.add_argument("--output", type=Path, default=ROOT / "models" / "category_baseline.joblib")
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()
    print(json.dumps(train(args.dataset, args.output, args.seed), indent=2))
