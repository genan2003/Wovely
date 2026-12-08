import io
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from PIL import Image

from app.config import Settings
from app.embedder import open_image
from app.main import create_app

KEY = "test-internal-key"
FIXTURES = Path(__file__).parent / "fixtures"


class FakeEmbedder:
    """Decodes like the real one (so invalid images still fail) but returns a fixed vector."""

    model_id = "fake/test"
    dimensions = 4

    def __init__(self) -> None:
        self.calls = 0

    def embed(self, image_bytes: bytes) -> list[float]:
        open_image(image_bytes, 50_000_000)
        self.calls += 1
        return [0.5, 0.5, 0.5, 0.5]


def settings(**overrides) -> Settings:
    return Settings(internal_api_key=KEY, **overrides)


@pytest.fixture
def fake() -> FakeEmbedder:
    return FakeEmbedder()


@pytest.fixture
def client(fake: FakeEmbedder) -> TestClient:
    return TestClient(create_app(settings(max_image_bytes=200_000), fake))


@pytest.fixture(scope="session")
def basket() -> bytes:
    return (FIXTURES / "seed-basket.jpg").read_bytes()


@pytest.fixture(scope="session")
def mug() -> bytes:
    return (FIXTURES / "seed-mug.jpg").read_bytes()


def reencode(data: bytes, scale: float, fmt: str = "PNG", rotate_exif: bool = False) -> bytes:
    """The same photo as a seller would send it again: resized, re-encoded."""
    img = Image.open(io.BytesIO(data)).convert("RGB")
    img = img.resize((max(1, int(img.width * scale)), max(1, int(img.height * scale))))
    out = io.BytesIO()
    img.save(out, fmt)
    return out.getvalue()
