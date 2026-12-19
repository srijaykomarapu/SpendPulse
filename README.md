# SpendPulse

Adaptive personal finance with a camera bill detector. Users sign up, scan paper
bills live or upload statements, review extracted transactions before saving,
and see spending analytics, suspected subscriptions, and model health.

## Architecture

```text
Browser (React + Vite + TypeScript + Tailwind + Recharts)
   |
   |  JWT access token in memory, rotating refresh token in HttpOnly cookie
   v
Spring Boot 3.3.4 / Java 21  ---- PostgreSQL 17
   |  /api/capture/* proxy          users, transactions, receipt_uploads,
   |  merchant rules + feedback     merchant_rules, feedback_logs,
   |  model_versions, subscriptions model_versions, subscriptions
   v
FastAPI (Python)  ----  models/yolo_receipt.pt, models/category_baseline.joblib
   |  models/personal/<user>/...   (per-account category candidates)
   +-- YOLO26n receipt detection -> OpenCV crop/deskew -> PP-OCRv6 (Tesseract fallback)
   +-- TF-IDF + SGDClassifier categorizer, partial_fit() feedback, gated retraining
   +-- Subscription periodicity detector
```

Everything is scoped by `user_id` in SQL. Captured drafts stay in the browser
until the user saves them; the database is the source of truth for rules,
corrections, model versions, and detected plans.

## Repository layout

| Path | What it is |
|---|---|
| `backend/` | Spring Boot control plane: auth (BCrypt + JWT), transactions, CSV import, analytics, capture proxy, category learning, subscriptions |
| `ml-service/` | FastAPI vision/OCR service, training scripts, datasets helpers, unit tests |
| `frontend/` | React SPA: auth, overview, camera scan, capture inbox, transactions, subscriptions, insights |
| `docker-compose.yml` | PostgreSQL 17 only (the other services run on the host) |

## Prerequisites

- Java 21, Maven 3.9+, Node 22.12+, Python 3.11+
- PostgreSQL 17 (or Docker for the database only)
- Optional: CUDA GPU for faster YOLO/PaddleOCR inference; CPU works
- Optional: Tesseract executable + English data for the OCR fallback

## 1. Database

With Docker:

```sh
cp .env.example .env   # set a real DATABASE_PASSWORD
docker compose up -d db
docker compose ps      # wait until the healthcheck passes
```

Without Docker, create a role/database yourself, e.g.:

```sql
CREATE USER spendpulse WITH PASSWORD 'change-me';
CREATE DATABASE spendpulse OWNER spendpulse;
```

The backend applies `backend/src/main/resources/schema.sql` on startup.

**Neon (optional):** create a project at [console.neon.tech](https://console.neon.tech/),
turn off connection pooling in the Connect dialog, and use its direct endpoint.
Build `DATABASE_URL` as `jdbc:postgresql://<direct-host>/<database>?sslmode=require&channelBinding=require`.
Put the role and password in `DATABASE_USER` and `DATABASE_PASSWORD` separately.
If your ISP DNS refuses `*.aws.neon.tech` hosts, resolve the endpoint via a public
resolver (`nslookup <host> 8.8.8.8`) and pin it for Java with
`-Djdk.net.hosts.file=<hosts-file>` (one `IP hostname` line per host).

## 2. Backend

```sh
cd backend
# DATABASE_PASSWORD and JWT_SECRET are required (see .env.example for how to
# generate the secret). Export them in your shell; Maven does not load .env.
# Use AUTH_SECURE_COOKIE=false for local HTTP. ML_SERVICE_URL defaults to http://127.0.0.1:8000.
mvn spring-boot:run
# or: mvn package && java -jar target/spendpulse-backend-0.1.0-SNAPSHOT.jar
```

Runs on port **8080**.

## 3. ML service

```sh
cd ml-service
python -m venv .venv
# Windows: .venv\Scripts\activate    macOS/Linux: source .venv/bin/activate
pip install -r requirements.txt
python -m spendpulse_ml        # http://127.0.0.1:8000, try GET /health
```

PaddleOCR downloads PP-OCRv6 models on first use. To force the fallback
instead, set `OCR_ENGINE=tesseract` and `TESSERACT_CMD` to the executable.

### Datasets and training

Full notes live in [ml-service/data/README.md](ml-service/data/README.md).

```sh
# YOLO receipt detector (Mendeley V3 / Kaggle Receipt_Dataset_yolo)
python data/prepare_receipts.py path/to/extracted-receipts data/prepared/receipts
python train_bill_detector.py --data data/prepared/receipts/data.yaml \
  --dataset "Kaggle kartikdullet/receipt-dataset-yolo v1" --device cpu   # or --device 0

# OCR field-extraction benchmark (SROIE v2 test split)
python benchmark_ocr.py path/to/sroie-v2.zip --limit 12 --output models/sroie_tesseract_benchmark.json

# Category baseline (Kaggle Daily Transactions Dataset, INR)
python train_baseline.py path/to/daily-transactions.zip

# Demo subscription statement (388 rows, import via the Transactions page)
python data/generate_subscriptions.py
```

## 4. Frontend

```sh
cd frontend
npm ci
npm run dev        # http://localhost:5173 (proxies /api to 127.0.0.1:8080)
```

Camera capture needs a secure context: use `https://` in production, or
`localhost`/`127.0.0.1` during development.

## Push to GitHub and deploy on Render

### 1. Push the project

Create an empty GitHub repository (skip the generated README and `.gitignore`).
From the SpendPulse project root:

```sh
git init -b main
git add .
git status --short
git diff --cached --stat
```

Review the staged files before committing. Keep `.env`, database exports, real
receipts, and personal model artifacts out of Git. The shared baseline
`ml-service/models/category_baseline.joblib` and receipt model
`ml-service/models/yolo_receipt.pt` are required deployment inputs.

```sh
git commit -m "Initial SpendPulse release"
git remote add origin https://github.com/YOUR-USERNAME/YOUR-REPO.git
git push -u origin main
```

### 2. Deploy from the Blueprint

1. In [Render](https://dashboard.render.com/), choose **New → Blueprint** and
   connect the GitHub repository and `main` branch. Render reads `render.yaml`
   from the repository root.
2. When prompted, enter `DATABASE_URL`, `DATABASE_USER`, and
   `DATABASE_PASSWORD` for your direct Neon connection (see the JDBC example
   above). Use a dedicated production database or branch. The backend creates
   its schema on startup. Render generates `JWT_SECRET`; leave
   `AUTH_SECURE_COOKIE` enabled for HTTPS.
3. Review the paid compute and disk costs, then deploy the Blueprint. It starts
   `spendpulse-web` (Spring Boot serving both the frontend and `/api`) and
   `spendpulse-ml` (private FastAPI with a disk for personal models and OCR caches)
   in Singapore. Use the same region for both services if you change it.
4. Open the HTTPS URL for `spendpulse-web`. Sign up, add a test expense, and
   open **Analysis Wing → Wagon Wheel**. Refresh `/wheel` directly to check
   routing and session persistence. Try a sample receipt upload and confirm
   the review draft appears. PaddleOCR may download its models on first use;
   check the ML service logs if the first scan times out.

For subsequent releases, commit changes and push to `main`. Check the Render
deploy logs for both services and repeat the smoke checks.

## API summary

| Area | Endpoints |
|---|---|
| Auth | `POST /api/auth/signup`, `POST /api/auth/login`, `POST /api/auth/refresh` (cookie + `X-SpendPulse-Session`), `POST /api/auth/logout`, `GET /api/auth/me` |
| Transactions | `GET/POST /api/transactions`, `GET/PUT/DELETE /api/transactions/{id}`, `PATCH /api/transactions/{id}/category` (records feedback + merchant rule), `POST /api/transactions/review` (save a reviewed capture) |
| CSV import | `POST /api/transactions/csv/preview`, `POST /api/transactions/csv/review` (drafts), `POST /api/transactions/csv/import` |
| Analytics | `GET /api/analytics/monthly?month=YYYY-MM` (spend, income ratio, safe-to-spend, top merchants, Pareto, drift, burn rate, anomalies, subscription cost), `GET /api/analytics/anomalies`, `GET /api/analytics/categories?month=YYYY-MM` (fixed 9-category totals, always present, + MoM), `GET /api/analytics/categories/{category}` (transactions with nested line items, top merchants, biggest bill, anomaly count), `GET /api/analytics/wheel` / `GET /api/analytics/wheel/detail?category=...` (bucketed sunburst slices with colors + merchant children, deep-dive with aggregated line items), `GET /api/analytics/drilldown` |
| Capture (proxied to FastAPI) | `POST /api/capture/detect-bill`, `POST /api/capture/scan-bill`, `POST /api/capture/parse-statement`, `POST /api/capture/parse-upi` |
| Category model | `POST /api/model/predict-category`, `GET /api/model` (versions, corrections, detector metrics), `POST /api/model/retrain` |
| Subscriptions | `GET /api/subscriptions`, `POST /api/subscriptions/refresh?force=false` |

FastAPI also exposes `GET /health`, `GET /category-baseline`, `POST /predict-categories`,
`POST /feedback`, `POST /retrain`, `POST /detect-subscriptions`, and `GET /detector-metrics`
directly (the browser always goes through Spring Boot).

## Reported metrics

**Camera detector** (`ml-service/models/yolo_receipt.json`, YOLO26n, 16 epochs,
384px, base `yolo26n.pt`): held-out test split of 62 images — **mAP50 0.9816**,
**mAP50–95 0.8162**, precision **0.9987**, recall **0.9841**. Splits: 353 train /
80 validation / 62 test after group-aware preparation.

**OCR benchmark** (`ml-service/models/sroie_tesseract_benchmark.json`, SROIE v2
test, 12 sampled receipts, Tesseract fallback): normalized exact match —
merchant **7/12 (58.3%)**, date **10/12 (83.3%)**, total **6/12 (50.0%)**.

**Categorizer** (`ml-service/models/metrics.json`): TF-IDF FeatureUnion (word
1–2 grams + character 3–5 grams, sublinear) + `SGDClassifier` (log-loss,
balanced class weights, α=3e-4, η₀=0.05 selected by 3-fold grouped CV on the
training split only), Kaggle Daily Transactions (INR), fixed 459-row holdout —
**macro-F1 0.5668, weighted-F1 0.5819** (1,842 training rows, 16 categories;
per-class F1 and train/holdout counts are in `metrics.json`).
Merchant rules apply immediately; retraining promotes a candidate only if it
beats the active model’s macro-F1 on that same holdout.

## Tests

```sh
# Backend unit tests (deduplication hash, category signals)
cd backend && mvn test

# Opt-in PostgreSQL integration test (auth isolation / dedup / receipt FK):
# apply schema.sql to a disposable database first, then
SPENDPULSE_TEST_DB=true SPENDPULSE_TEST_DB_URL=jdbc:postgresql://localhost:5432/spendpulse_test \
SPENDPULSE_TEST_DB_USER=spendpulse SPENDPULSE_TEST_DB_PASSWORD=... \
mvn -Dtest=TransactionRepositoryIntegrationTest test

# Python unit tests (UPI parsing, crop/enhance pipeline, receipt parsing,
# subscription periodicity: monthly hike, weekly refill, annual, expiry)
cd ml-service && python -m unittest discover -s tests -v
```

## Notes and limitations

- Daily Safe-to-Spend divides unspent *recorded* income by the days left in
  the current month (including today); it is not a bank balance.
- Anomaly flags need at least five earlier payments with some variation in the
  prior 30/90-day window and a z-score ≥ 3; flat-price series produce no
  standard deviation and therefore no flag.
- Subscription detection works best when statements use consistent merchant
  names; a payee rename starts a new series.
- Personal category artifacts are written under `ml-service/models/personal/`
  (git-ignored). Set `CATEGORY_PERSONAL_DIR` to relocate them.
#   S p e n d P u l s e  
 