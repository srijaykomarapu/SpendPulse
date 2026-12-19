# SpendPulse

**Turn receipts and bank statements into a clear picture of your spending.**

SpendPulse is a personal finance web app that combines receipt scanning,
statement imports, and interactive spending analytics. Review extracted
transactions before saving them, see where your money goes, and teach the app
how you prefer to categorize purchases.

[Features](#features) · [Quick start](#quick-start) · [Deploy on Render](#push-to-github-and-deploy-on-render) · [Tests](#tests)

## Features

| Feature | What you can do |
|---|---|
| **Receipt scanning** | Use your camera or upload a receipt image or PDF. Review the extracted merchant, date, amount, and line items before saving. |
| **Statement imports** | Map CSV columns, preview transactions, and import them with duplicate detection. The Smart Capture Inbox also accepts supported statement PDFs and UPI text. |
| **Analysis Wing and Spend Wheel** | Explore a reporting month by category and merchant. Open **Wagon Wheel**, hover a segment to see its spend and share, or click to inspect the underlying bills and line items. |
| **Spending insights** | See month-over-month changes, top merchants, and unusual payments based on your transaction history. |
| **Subscriptions and refills** | Find likely recurring payments, upcoming charges, and price increases. |
| **Category suggestions** | Correct a category to improve future suggestions for that merchant. Inspect model metrics and retraining results from the Insights page. |

**Try it:** Add an expense or scan a sample receipt, review and save it, then
open **Analysis Wing → Wagon Wheel** and select its category.

## Architecture

```text
Browser (React + Vite + TypeScript + Tailwind + Recharts)
   |
   |  JWT access token in memory, rotating refresh token in HttpOnly cookie
   v
Spring Boot 3.3.4 / Java 21  ---- PostgreSQL 17
   |  Internal HTTP                 users, transactions, receipt_uploads,
   |                                merchant rules, feedback, model versions,
   |                                subscriptions
   v
FastAPI (Python)  ----  models/yolo_receipt.pt, models/category_baseline.joblib
   |  models/personal/<user>/...   (per-account category candidates)
   +-- YOLO26n receipt detection -> OpenCV crop/deskew -> PP-OCRv6 (Tesseract fallback)
   +-- TF-IDF + SGDClassifier categorizer, partial_fit() feedback, gated retraining
   +-- Subscription periodicity detector
```

Transaction and analytics queries are scoped to the signed-in account. Capture
requests go through Spring Boot to FastAPI for processing. Review drafts are
kept in the browser until saved.

## Repository layout

| Path | What it is |
|---|---|
| `backend/` | Spring Boot control plane: auth (BCrypt + JWT), transactions, CSV import, analytics, capture proxy, category learning, subscriptions |
| `ml-service/` | FastAPI vision/OCR service, training scripts, dataset helpers, unit tests |
| `frontend/` | React SPA: auth, overview, camera scan, capture inbox, transactions, subscriptions, insights |
| `docker-compose.yml` | PostgreSQL 17 only (the other services run on the host) |
| `render.yaml` | Render Blueprint for the public web app and lightweight ML service |

## Quick start

Run the database first, then open separate terminals for the backend, ML
service, and frontend. Start each command block from the repository root.

**Prerequisites**

- Java 21, Maven 3.9+, Node 22.12+, Python 3.11+
- PostgreSQL 17 (or Docker for the database only)
- Optional: CUDA GPU for faster YOLO/PaddleOCR inference; CPU works
- Optional: Tesseract executable + English data for the OCR fallback

### 1. Start PostgreSQL

Copy [`.env.example`](.env.example) to `.env` (`Copy-Item .env.example .env` in
PowerShell or `cp .env.example .env` in Bash). Set `DATABASE_PASSWORD` in that
file, then run:

```sh
docker compose up -d db
docker compose ps
```

Wait until the database is healthy. If you already run PostgreSQL locally,
skip Docker and create a database and its owner instead:

```sql
CREATE USER spendpulse WITH PASSWORD 'change-me';
CREATE DATABASE spendpulse OWNER spendpulse;
```

The backend applies [`schema.sql`](backend/src/main/resources/schema.sql)
on startup.

### 2. Start Spring Boot

Use the same database password you configured in step 1. Docker Compose reads
`.env` automatically; Spring Boot needs environment variables in its terminal.

**PowerShell**

```powershell
cd backend
$env:DATABASE_PASSWORD = 'your-local-db-password'
$env:JWT_SECRET = node -p "require('node:crypto').randomBytes(32).toString('base64')"
$env:AUTH_SECURE_COOKIE = 'false'
mvn spring-boot:run
```

**Bash**

```bash
cd backend
export DATABASE_PASSWORD='your-local-db-password'
export JWT_SECRET="$(node -p "require('node:crypto').randomBytes(32).toString('base64')")"
export AUTH_SECURE_COOKIE=false
mvn spring-boot:run
```

The API listens on `http://127.0.0.1:8080`. Set `DATABASE_URL` and
`DATABASE_USER` if your database differs from `localhost:5432/spendpulse` and
the `spendpulse` role. Use `AUTH_SECURE_COOKIE=false` only for local HTTP.

### 3. Start FastAPI

```sh
cd ml-service
python -m venv .venv
```

**PowerShell**

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m spendpulse_ml
```

**Bash**

```bash
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python -m spendpulse_ml
```

Check [`http://127.0.0.1:8000/health`](http://127.0.0.1:8000/health) once the
service is running. PaddleOCR downloads its PP-OCRv6 models on first
use. To use Tesseract instead, install Tesseract with English language data,
set `OCR_ENGINE=tesseract`, and set `TESSERACT_CMD` if it is not on your `PATH`.

### 4. Start React

```sh
cd frontend
npm ci
npm run dev
```

Open [`http://localhost:5173`](http://localhost:5173) and create an account.
Vite proxies `/api` to Spring Boot. Camera access requires HTTPS in production
or `localhost`/`127.0.0.1` in development.

## Datasets and training

See [dataset preparation and training notes](ml-service/data/README.md).
Run these commands from `ml-service/` after activating its Python environment:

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

## Push to GitHub and deploy on Render

### 1. Push the project

If you cloned SpendPulse, skip `git init` and use your existing Git remote.
For a first push, create an empty GitHub repository and run from the project root:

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

1. In [Neon](https://console.neon.tech/), choose a dedicated production database
   or branch. In the Connect dialog, turn off connection pooling and copy the
   direct host, database name, role, and password.
2. In [Render](https://dashboard.render.com/), choose **New → Blueprint** and
   connect the GitHub repository and `main` branch. Render reads
   [`render.yaml`](render.yaml) from the repository root. Enter:

   | Environment variable | Value |
   |---|---|
   | `DATABASE_URL` | `jdbc:postgresql://<direct-host>/<database>?sslmode=require&channelBinding=require` |
   | `DATABASE_USER` | Neon database role |
   | `DATABASE_PASSWORD` | Password for that role |

   Render generates `JWT_SECRET`. Leave `AUTH_SECURE_COOKIE` enabled for HTTPS.
   Spring Boot creates its schema on startup.
3. Deploy the Blueprint. It configures two free web services in Ohio:
   `spendpulse-web` (frontend and API) and `spendpulse-ml-lite` (FastAPI).
   Render generates a shared ML token and passes it and the ML URL to the
   web service. Only the ML `/health` endpoint is available without the token.
4. Open the HTTPS URL for `spendpulse-web`. Sign up, add a test expense, and
   open **Analysis Wing → Wagon Wheel**. Refresh `/wheel` directly to check
   routing and session persistence. Try a sample receipt upload and confirm
   the review draft appears. The first ML request after inactivity may need
   a retry while the free service wakes.

#### Add lightweight ML to an existing Render web service

If your existing app is already managed by this Blueprint, sync it in Render to
add the ML service. If you created the app manually, keep that service and add
only the ML service:

1. Create a Render **Web Service** on **Free**, using the SpendPulse repository,
   `main`, Docker, root directory `ml-service`, Dockerfile path `./Dockerfile.lite`,
   and health check path `/health`.
2. Generate a random secret using the Node command in [`.env.example`](.env.example).
   Set it as `ML_SERVICE_TOKEN` on the ML service and deploy it.
3. On your existing Spring Boot service, set `ML_SERVICE_TOKEN` to the same
   secret, `ML_SERVICE_URL` to the ML service's HTTPS base URL (without `/health`),
   and `ML_LITE_MODE=true`. Redeploy from the updated branch.
4. Check that the ML service's `/health` returns `{"status":"ok"}` and that
   `/category-baseline` returns `401` without the token. Test a sample receipt
   from the SpendPulse app to verify the end-to-end connection.

The lightweight image uses Tesseract for full-image receipt OCR and scanned
PDFs. It keeps baseline category suggestions, saved merchant rules, UPI imports,
and subscription detection. The live detection guide and personal model
retraining are disabled. The full ML stack remains available locally. The two
Render services share a workspace's 750 free instance hours per month and may
sleep when idle.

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

Run each command from the indicated directory:

| Directory | Command |
|---|---|
| `frontend/` | `npm run build` (TypeScript check and production build) |
| `backend/` | `mvn verify` |
| `ml-service/` | `python -m unittest discover -s tests -v` (use the ML virtual environment) |

To run the opt-in PostgreSQL integration tests, apply `schema.sql` to a
disposable database first, then set these variables and run
`mvn -Dtest=TransactionRepositoryIntegrationTest test` from `backend/`:

```dotenv
SPENDPULSE_TEST_DB=true
SPENDPULSE_TEST_DB_URL=jdbc:postgresql://localhost:5432/spendpulse_test
SPENDPULSE_TEST_DB_USER=spendpulse
SPENDPULSE_TEST_DB_PASSWORD=your-test-db-password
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
