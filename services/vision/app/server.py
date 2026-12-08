"""ASGI entry point: `uvicorn app.server:app`. Kept apart from main.py so tests can build apps with fakes."""
import logging

from app.main import create_app

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
app = create_app()
