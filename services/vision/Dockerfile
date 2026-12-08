# Wovely vision sidecar (PLAN.md 7.3, ADR 0008). CPU-only torch, weights baked in, non-root, offline at runtime.
#   docker build -t wovely-vision services/vision                 # runtime image
#   docker build --target test services/vision                    # runs pytest during the build
FROM python:3.12.8-slim-bookworm AS base
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1 \
    HF_HOME=/opt/models/hf XDG_CACHE_HOME=/opt/models/cache
WORKDIR /srv
RUN pip install --index-url https://download.pytorch.org/whl/cpu torch==2.5.1 torchvision==0.20.1
COPY requirements.txt .
RUN pip install -r requirements.txt
COPY app ./app
RUN python -m app.bake && chmod -R a+rX /opt/models

FROM base AS test
COPY requirements-dev.txt .
RUN pip install -r requirements-dev.txt
COPY pyproject.toml .
COPY tests ./tests
ENV HF_HUB_OFFLINE=1
RUN INTERNAL_API_KEY=test-internal-key python -m pytest -q

FROM base AS runtime
RUN useradd --system --uid 10001 vision
USER vision
ENV HF_HUB_OFFLINE=1
EXPOSE 8000
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=12 \
  CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8000/health').status==200 else 1)"
CMD ["uvicorn", "app.server:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
