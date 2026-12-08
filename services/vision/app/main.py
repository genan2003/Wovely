"""HTTP API. Internal only: every call but /health needs the shared X-Internal-Api-Key (as /internal/** in Java)."""
from __future__ import annotations

import hmac
import logging
from typing import Annotated

from fastapi import Depends, FastAPI, Header, HTTPException, Request, status
from fastapi.concurrency import run_in_threadpool
from pydantic import BaseModel

from app.config import Settings
from app.embedder import ClipEmbedder, Embedder, InvalidImage

log = logging.getLogger("vision")

ACCEPTED_TYPES = {"image/jpeg", "image/png", "image/webp"}


class Embedding(BaseModel):
    model: str
    dimensions: int
    embedding: list[float]


class Health(BaseModel):
    status: str
    model: str


def create_app(settings: Settings | None = None, embedder: Embedder | None = None) -> FastAPI:
    settings = settings or Settings()
    if not settings.internal_api_key.strip():
        raise RuntimeError("INTERNAL_API_KEY must be set")
    embedder = embedder or ClipEmbedder(settings.model_name, settings.model_pretrained,
                                        settings.max_image_pixels, settings.torch_threads)
    # docs off: nothing here is for browsers, and the gateway never routes to this service
    app = FastAPI(title="Wovely vision", docs_url=None, redoc_url=None, openapi_url=None)

    def require_key(x_internal_api_key: Annotated[str | None, Header()] = None) -> None:
        if x_internal_api_key is None or not hmac.compare_digest(x_internal_api_key, settings.internal_api_key):
            raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Internal API key required")

    @app.get("/health", response_model=Health)
    def health() -> Health:
        return Health(status="UP", model=embedder.model_id)

    @app.post("/internal/embed", response_model=Embedding, dependencies=[Depends(require_key)])
    async def embed(request: Request) -> Embedding:
        content_type = (request.headers.get("content-type") or "").split(";")[0].strip().lower()
        if content_type not in ACCEPTED_TYPES:
            raise HTTPException(status.HTTP_415_UNSUPPORTED_MEDIA_TYPE, "Send image/jpeg, image/png or image/webp")
        declared = request.headers.get("content-length")
        if declared is not None and declared.isdigit() and int(declared) > settings.max_image_bytes:
            raise HTTPException(status.HTTP_413_REQUEST_ENTITY_TOO_LARGE, "Image is too large")
        body = bytearray()
        async for chunk in request.stream():
            body.extend(chunk)
            if len(body) > settings.max_image_bytes:
                raise HTTPException(status.HTTP_413_REQUEST_ENTITY_TOO_LARGE, "Image is too large")
        if not body:
            raise HTTPException(status.HTTP_400_BAD_REQUEST, "Empty body")
        try:
            vector = await run_in_threadpool(embedder.embed, bytes(body))
        except InvalidImage as exc:
            raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, str(exc)) from exc
        return Embedding(model=embedder.model_id, dimensions=len(vector), embedding=vector)

    return app
