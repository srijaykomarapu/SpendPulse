FROM python:3.11-slim-bookworm
WORKDIR /app
ENV PYTHONUNBUFFERED=1 OMP_NUM_THREADS=2
RUN apt-get update \
    && apt-get install -y --no-install-recommends libgl1 libglib2.0-0 libgomp1 tesseract-ocr tesseract-ocr-eng tesseract-ocr-osd \
    && rm -rf /var/lib/apt/lists/*
COPY requirements.txt requirements-base.txt ./
RUN pip install --no-cache-dir --index-url https://download.pytorch.org/whl/cpu torch==2.10.0 torchvision==0.25.0 \
    && pip install --no-cache-dir -r requirements.txt
COPY spendpulse_ml/ ./spendpulse_ml/
COPY models/ ./models/
EXPOSE 10000
CMD ["sh", "-c", "exec python -m uvicorn spendpulse_ml.app:app --host 0.0.0.0 --port \"${PORT:-10000}\""]
