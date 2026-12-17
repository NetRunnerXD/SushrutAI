# SushrutAI API (FastAPI). Built by the repo's docker-compose.yml; runs without any keys (features that need one
# say so). The app treats /srv as the repo root, so its data lives in /srv/data (a volume in docker-compose.yml).
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1
WORKDIR /srv/services/api

COPY pyproject.toml ./
COPY app ./app
# the official price lists the app reads when the database has not been loaded with them (app.medicine.prices)
COPY catalogue/nppa ./catalogue/nppa
COPY catalogue/janaushadhi ./catalogue/janaushadhi
RUN pip install . && mkdir -p /srv/data/storage

EXPOSE 8787
HEALTHCHECK --interval=10s --timeout=5s --start-period=20s --retries=6 \
  CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8787/healthz').status == 200 else 1)"
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8787"]
