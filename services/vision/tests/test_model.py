"""The real CLIP model (weights baked into the image): what photo lookup relies on (PLAN.md 7.3)."""
import math

import pytest

from app.config import Settings
from app.embedder import ClipEmbedder
from tests.conftest import reencode

pytestmark = pytest.mark.model


@pytest.fixture(scope="module")
def clip() -> ClipEmbedder:
    s = Settings(internal_api_key="x")
    return ClipEmbedder(s.model_name, s.model_pretrained, s.max_image_pixels, s.torch_threads)


def cos(a: list[float], b: list[float]) -> float:
    return sum(x * y for x, y in zip(a, b))


def test_512_dimensions_unit_length(clip, basket):
    v = clip.embed(basket)
    assert clip.dimensions == 512
    assert len(v) == 512
    assert math.isclose(math.sqrt(sum(x * x for x in v)), 1.0, abs_tol=1e-3)
    assert clip.model_id == "ViT-B-32/laion2b_s34b_b79k"


def test_deterministic(clip, basket):
    assert clip.embed(basket) == clip.embed(basket)


def test_the_same_photo_resized_and_reencoded_stays_close(clip, basket):
    assert cos(clip.embed(basket), clip.embed(reencode(basket, 0.4, "PNG"))) > 0.95
    assert cos(clip.embed(basket), clip.embed(reencode(basket, 0.7, "WEBP"))) > 0.95


def test_a_different_item_is_further_away(clip, basket, mug):
    same = cos(clip.embed(basket), clip.embed(reencode(basket, 0.5, "JPEG")))
    other = cos(clip.embed(basket), clip.embed(mug))
    assert other < same - 0.1
