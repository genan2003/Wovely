"""Build step: downloads the pinned model weights into the image, so the container never fetches at runtime."""
import open_clip

from app.config import Settings

settings = Settings(internal_api_key="build")
open_clip.create_model_and_transforms(settings.model_name, pretrained=settings.model_pretrained, device="cpu")
print(f"baked {settings.model_name}/{settings.model_pretrained}")
