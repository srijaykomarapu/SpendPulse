from uuid import UUID

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, Field

from .categorizer import Categorizer, CategoryModelUnavailable

router = APIRouter()
model = Categorizer()


class ModelRequest(BaseModel):
    user_id: UUID
    artifact_key: UUID | None = None


class SuggestionRequest(ModelRequest):
    text: str = Field(min_length=1, max_length=1500)


class BatchRequest(ModelRequest):
    texts: list[str] = Field(min_length=1, max_length=5000)


class Correction(BaseModel):
    id: UUID
    text: str = Field(min_length=1, max_length=1500)
    category: str = Field(min_length=1, max_length=100)


class FeedbackRequest(ModelRequest):
    revision: int = Field(ge=0)
    corrections: list[Correction] = Field(max_length=2000)


@router.get("/category-baseline")
def baseline():
    try:
        return model.status()
    except CategoryModelUnavailable as exc:
        raise HTTPException(503, str(exc)) from exc


@router.post("/predict-category")
def prediction(request: SuggestionRequest):
    try:
        return model.predict(request.user_id, request.artifact_key, [request.text])[0]
    except CategoryModelUnavailable as exc:
        raise HTTPException(503, str(exc)) from exc


@router.post("/predict-categories")
def predictions(request: BatchRequest):
    try:
        if any(not text.strip() or len(text) > 1500 for text in request.texts):
            raise HTTPException(422, "Each transaction text must contain 1–1500 characters.")
        return {"items": model.predict(request.user_id, request.artifact_key, request.texts)}
    except CategoryModelUnavailable as exc:
        raise HTTPException(503, str(exc)) from exc


@router.post("/feedback")
def feedback(request: FeedbackRequest):
    try:
        return model.feedback(request.user_id, request.revision, request.corrections)
    except CategoryModelUnavailable as exc:
        raise HTTPException(503, str(exc)) from exc


@router.post("/retrain")
def retrain(request: FeedbackRequest):
    try:
        return model.retrain(request.user_id, request.artifact_key, request.revision, request.corrections)
    except CategoryModelUnavailable as exc:
        raise HTTPException(503, str(exc)) from exc
