FROM python:3.13-slim-bookworm
WORKDIR /srv/agent
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 UV_PYTHON_DOWNLOADS=never TIKTOKEN_CACHE_DIR=/srv/tiktoken
COPY pyproject.toml uv.lock .python-version ./
COPY app ./app
RUN pip install --no-cache-dir uv==0.13.7 && uv sync --locked --no-editable && \
    .venv/bin/python -c "import tiktoken; tiktoken.get_encoding('cl100k_base')"
EXPOSE 8001
CMD [".venv/bin/uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8001", "--no-access-log"]
