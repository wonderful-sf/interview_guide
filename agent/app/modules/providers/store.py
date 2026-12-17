"""提供模型供应商存储共用能力。"""

from contextlib import contextmanager
from os import environ
from threading import RLock
from time import monotonic
from typing import Callable, TypeVar

import psycopg
from pydantic import ValidationError

from app.common.error_logging import log
from app.core.database import connect
from app.core.model_client import EmbeddingConnection, ModelConnection
from app.modules.providers.crypto import EncryptionError, decrypt, encrypt
from app.modules.providers.schemas import ProviderConfig, ProviderCreate, RoutingSettings

DEFAULT_CHAT_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
_CACHE_TTL_SECONDS = 2.0
_cache_lock = RLock()
_cache: dict[str, tuple[float, object]] = {}
_cache_generation = 0
_CacheValue = TypeVar("_CacheValue")

def _invalidate_cache() -> None:
    global _cache_generation
    with _cache_lock:
        _cache.clear()
        _cache_generation += 1

def _cached(key: str, loader: Callable[[], _CacheValue]) -> _CacheValue:
    now = monotonic()
    with _cache_lock:
        cached = _cache.get(key)
        if cached is not None and cached[0] > now:
            return cached[1]  # type: ignore[return-value]
        generation = _cache_generation
    value = loader()
    with _cache_lock:
        if generation == _cache_generation:
            _cache[key] = (monotonic() + _CACHE_TTL_SECONDS, value)
    return value

class ProviderFailure(RuntimeError):
    def __init__(self, code: int, message: str, status: int = 400):
        super().__init__(message)
        self.code = code
        self.status = status

def enabled() -> bool:
    return environ.get("AI_PROVIDERS_ENABLED", "true").strip().lower() == "true"

@contextmanager
def settings(write: bool = False):
    if write and not enabled():
        raise ProviderFailure(400, "当前部署已关闭平台模型配置")
    try:
        with connect() as connection:
            if write:
                connection.execute("SELECT id FROM llm_global_settings WHERE id = 1 FOR UPDATE")
            yield connection
    except (EncryptionError, ValidationError) as error:
        log.exception("模型配置操作失败（write=%s）", write)
        if write:
            raise ProviderFailure(11005, "模型密钥加密失败，请检查加密主密钥", 500) from error
        raise ProviderFailure(11004, "模型密钥解密失败，请检查加密主密钥", 500) from error
    except psycopg.Error as error:
        log.exception("模型配置数据库操作失败（write=%s）", write)
        if error.sqlstate == "HU001":
            raise ProviderFailure(400, "请等待现有向量化和出题任务完成后再更换向量模型") from error
        if write:
            raise ProviderFailure(11005, "写入模型配置失败", 500) from error
        raise ProviderFailure(11004, "读取模型配置失败", 500) from error
    else:
        if write:
            _invalidate_cache()

def _required(value: str | None, label: str) -> str:
    if value is None or not value.strip():
        raise ProviderFailure(400, f"{label}不能为空")
    return value.strip()

def _chat_row(connection, provider_id: str):
    row = connection.execute("SELECT * FROM llm_providers WHERE id = %s", (provider_id,)).fetchone()
    if row is None:
        raise ProviderFailure(11001, "LLM Provider不存在", 404)
    return row

def _embedding_row(connection):
    return connection.execute("SELECT * FROM llm_embedding_settings WHERE id = 1").fetchone()

def _default_id(connection) -> str | None:
    return connection.execute("SELECT default_chat_provider_id FROM llm_global_settings WHERE id = 1").fetchone()[
        "default_chat_provider_id"
    ]

def _set_default(connection, provider_id: str) -> None:
    connection.execute("UPDATE llm_global_settings SET default_chat_provider_id = %s WHERE id = 1", (provider_id,))

def _protect_key(connection, api_key: str | None) -> tuple[str, str]:
    has_saved_config = connection.execute(
        "SELECT EXISTS(SELECT 1 FROM llm_providers) OR EXISTS(SELECT 1 FROM llm_embedding_settings) AS present"
    ).fetchone()["present"]
    return encrypt(_required(api_key, "API Key"), create_key=not has_saved_config)

def _view(row, default_id: str | None) -> ProviderConfig:
    return ProviderConfig(
        id=row["id"], baseUrl=row["base_url"], model=row["model"], temperature=row["temperature"],
        defaultChatProvider=row["id"] == default_id,
    )

def _chat_connection(row) -> ModelConnection:
    return ModelConnection(
        baseUrl=row["base_url"], model=row["model"], temperature=row["temperature"],
        apiKey=decrypt(row["api_key_nonce"], row["api_key_ciphertext"]),
    )

def _embedding_connection(row) -> EmbeddingConnection:
    return EmbeddingConnection(
        baseUrl=row["base_url"], model=row["model"], dimensions=1024,
        apiKey=decrypt(row["api_key_nonce"], row["api_key_ciphertext"]),
    )

def _environment_chat() -> ModelConnection | None:
    key, model = environ.get("AI_BAILIAN_API_KEY", ""), environ.get("AI_MODEL", "")
    if not key.strip() or not model.strip():
        return None
    try:
        return ModelConnection(
            baseUrl=environ.get("AI_BASE_URL") or DEFAULT_CHAT_URL, model=model, apiKey=key, temperature=0.2,
        )
    except ValidationError as error:
        log.exception("文字模型环境配置无效")
        raise ProviderFailure(11004, "文字模型环境配置无效", 500) from error

def _environment_embedding() -> EmbeddingConnection | None:
    if environ.get("EMBEDDING_ENABLED", "false").strip().lower() != "true":
        return None
    try:
        return EmbeddingConnection(
            baseUrl=environ.get("EMBEDDING_BASE_URL", ""), model=environ.get("EMBEDDING_MODEL", ""),
            apiKey=environ.get("EMBEDDING_API_KEY", ""), dimensions=int(environ.get("EMBEDDING_DIMENSIONS", "1024")),
        )
    except ValueError as error:
        log.exception("向量模型环境配置无效")
        raise ProviderFailure(11004, "向量模型环境配置无效", 500) from error

\n