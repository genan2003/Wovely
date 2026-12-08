"""CLIP image embeddings (open_clip ViT-B/32 on CPU). Weights are baked into the image at build time."""
from __future__ import annotations

import io
import threading
from typing import Protocol

from PIL import Image, ImageOps, UnidentifiedImageError


class InvalidImage(ValueError):
    """The bytes are not an image we can read."""


class Embedder(Protocol):
    model_id: str
    dimensions: int

    def embed(self, image_bytes: bytes) -> list[float]:
        """L2-normalised embedding of one image."""


def open_image(image_bytes: bytes, max_pixels: int) -> Image.Image:
    """Decodes untrusted bytes into an RGB image, honouring EXIF orientation; refuses decompression bombs."""
    Image.MAX_IMAGE_PIXELS = max_pixels
    try:
        img = Image.open(io.BytesIO(image_bytes))
        if img.format not in {"JPEG", "PNG", "WEBP"}:
            raise InvalidImage(f"unsupported format {img.format}")
        img.load()
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError) as exc:
        raise InvalidImage("not a readable image") from exc
    return ImageOps.exif_transpose(img).convert("RGB")


class ClipEmbedder:
    """Loads the model once; inference is serialised (CPU-bound, one request at a time per process)."""

    def __init__(self, model_name: str, pretrained: str, max_pixels: int, threads: int) -> None:
        import open_clip
        import torch

        torch.set_num_threads(threads)
        self._torch = torch
        model, _, preprocess = open_clip.create_model_and_transforms(model_name, pretrained=pretrained, device="cpu")
        model.eval()
        self._model = model
        self._preprocess = preprocess
        self._lock = threading.Lock()
        self._max_pixels = max_pixels
        self.model_id = f"{model_name}/{pretrained}"
        self.dimensions = int(model.visual.output_dim)

    def embed(self, image_bytes: bytes) -> list[float]:
        image = open_image(image_bytes, self._max_pixels)
        tensor = self._preprocess(image).unsqueeze(0)
        with self._lock, self._torch.inference_mode():
            features = self._model.encode_image(tensor)
            features = features / features.norm(dim=-1, keepdim=True)
        return [round(float(x), 6) for x in features[0].tolist()]
