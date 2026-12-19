# Phase 3 datasets

- **Receipt Detection Dataset for YOLO V3**: [Xinli Teo, Mendeley Data](https://doi.org/10.17632/3bgwtdmdjs.3), CC BY 4.0. The preparation script also supports Kaggle’s [Receipt_Dataset_yolo](https://www.kaggle.com/datasets/kartikdullet/receipt-dataset-yolo). Check the dataset name in `../models/yolo_receipt.json` for the source used to train the bundled weights.
- **SROIE v2**: [Kaggle SROIE datasetv2](https://www.kaggle.com/datasets/urbikn/sroie-datasetv2). The benchmark reads the test images and `entities` JSON files (`company`, `date`, `total`). It reports normalized exact match and does not include any source receipt text in its metrics.

From `ml-service`, in a Python 3.11+ environment:

```sh
python -m pip install -r requirements.txt
python data/prepare_receipts.py path/to/extracted-receipts data/prepared/receipts
python train_bill_detector.py --data data/prepared/receipts/data.yaml --dataset "Dataset title or URL" --device cpu
python benchmark_ocr.py path/to/sroie-v2.zip --limit 12 --output models/sroie_ocr_benchmark.json
python -m spendpulse_ml
```

With a CUDA build of PyTorch, use `--device 0` for training. For a dataset without an official test split, preparation holds out 15% of training image groups (seed 42) and keeps the supplied validation split. Checkpoints are evaluated on the held-out test set and written with metrics to `models/`.

PaddleOCR downloads PP-OCRv6 models the first time it runs. To use Tesseract directly, install the Tesseract executable with English language data and set `OCR_ENGINE=tesseract` and, if needed, `TESSERACT_CMD` to its full path. Spring uses `ML_SERVICE_URL` (default `http://127.0.0.1:8000`) to reach FastAPI.

## Phase 4: Daily Transactions Dataset

Download the [Kaggle Daily Transactions Dataset](https://www.kaggle.com/datasets/prasad22/daily-transactions-dataset):

```sh
python train_baseline.py path/to/daily-transactions.zip
```

The script uses INR income and expense rows, maps categories with fewer than five distinct descriptions to `Other`, and keeps matching descriptions in the same split. It fits TF-IDF on training rows only and stores the fixed holdout with the artifact. `Subcategory` is not a feature because it can reveal the target label.

Spring stores corrections and merchant rules in PostgreSQL. A rule takes effect immediately. Known categories also update that account’s candidate with `partial_fit()`; custom labels still work as merchant rules. Retraining mixes historical rows with recent corrections and serves a candidate only if it improves macro-F1 on the same holdout. FastAPI writes personal artifacts under `models/personal/` by default; override that location with `CATEGORY_PERSONAL_DIR`.
