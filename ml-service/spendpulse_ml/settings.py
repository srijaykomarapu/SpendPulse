import os

LITE_MODE = os.getenv("ML_LITE_MODE", "").lower() == "true"
