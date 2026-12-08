"""API contract of the sidecar: internal key, accepted types, size limit, bad images (fake embedder)."""
import pytest

from app.main import create_app
from tests.conftest import KEY, settings

AUTH = {"X-Internal-Api-Key": KEY}


def test_health_needs_no_key(client):
    res = client.get("/health")
    assert res.status_code == 200
    assert res.json() == {"status": "UP", "model": "fake/test"}


def test_embeds_a_jpeg(client, fake, basket):
    res = client.post("/internal/embed", content=basket, headers={**AUTH, "Content-Type": "image/jpeg"})
    assert res.status_code == 200
    assert res.json() == {"model": "fake/test", "dimensions": 4, "embedding": [0.5, 0.5, 0.5, 0.5]}
    assert fake.calls == 1


@pytest.mark.parametrize("headers", [{}, {"X-Internal-Api-Key": "wrong"}, {"X-Internal-Api-Key": ""}],
                         ids=["missing", "wrong", "empty"])
def test_without_the_internal_key_is_401(client, fake, basket, headers):
    res = client.post("/internal/embed", content=basket, headers={**headers, "Content-Type": "image/jpeg"})
    assert res.status_code == 401
    assert fake.calls == 0


@pytest.mark.parametrize("content_type", ["image/svg+xml", "text/html", "application/octet-stream", ""])
def test_other_content_types_are_415(client, basket, content_type):
    res = client.post("/internal/embed", content=basket, headers={**AUTH, "Content-Type": content_type})
    assert res.status_code == 415


def test_too_large_is_413_before_decoding(client, fake):
    res = client.post("/internal/embed", content=b"\xff" * 200_001, headers={**AUTH, "Content-Type": "image/jpeg"})
    assert res.status_code == 413
    assert fake.calls == 0


def test_empty_body_is_400(client):
    res = client.post("/internal/embed", content=b"", headers={**AUTH, "Content-Type": "image/png"})
    assert res.status_code == 400


@pytest.mark.parametrize("body", [b"<svg onload=alert(1)>", b"GIF89a" + b"\x00" * 64, b"\x89PNG\r\n\x1a\n broken"],
                         ids=["svg-as-png", "gif", "truncated-png"])
def test_bytes_that_are_not_a_supported_image_are_422(client, body):
    res = client.post("/internal/embed", content=body, headers={**AUTH, "Content-Type": "image/png"})
    assert res.status_code == 422


def test_decompression_bomb_is_422(fake):
    import io

    from PIL import Image

    big = io.BytesIO()
    Image.new("L", (4000, 4000)).save(big, "PNG")
    app_client = __import__("fastapi.testclient", fromlist=["TestClient"]).TestClient(
        create_app(settings(), _BombCheckingFake(max_pixels=1_000_000)))
    res = app_client.post("/internal/embed", content=big.getvalue(), headers={**AUTH, "Content-Type": "image/png"})
    assert res.status_code == 422


class _BombCheckingFake:
    model_id = "fake/bomb"
    dimensions = 1

    def __init__(self, max_pixels: int) -> None:
        self.max_pixels = max_pixels

    def embed(self, image_bytes: bytes) -> list[float]:
        from app.embedder import open_image

        open_image(image_bytes, self.max_pixels)
        return [1.0]


def test_refuses_to_start_without_a_key(fake):
    with pytest.raises(RuntimeError):
        create_app(settings().model_copy(update={"internal_api_key": " "}), fake)


def test_no_public_docs(client):
    assert client.get("/docs").status_code == 404
    assert client.get("/openapi.json").status_code == 404
