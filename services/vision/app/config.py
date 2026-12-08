from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Environment-driven settings. No secret defaults: the service refuses to start without its key."""

    model_config = SettingsConfigDict(env_prefix="", case_sensitive=False)

    internal_api_key: str
    model_name: str = "ViT-B-32"
    model_pretrained: str = "laion2b_s34b_b79k"
    max_image_bytes: int = 8 * 1024 * 1024
    max_image_pixels: int = 50_000_000
    torch_threads: int = 2
