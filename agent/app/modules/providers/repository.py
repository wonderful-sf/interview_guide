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
from app.modules.providers.schemas import (
    EmbeddingConfig, EmbeddingUpdate, ProviderConfig, ProviderCreate, ProviderUpdate, RebuildTask, RoutingSettings,
)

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
        log.exception("Model configuration operation failed (write=%s)", write)
        if write:
            raise ProviderFailure(11005, "模型密钥加密失败，请检查加密主密钥", 500) from error
        raise ProviderFailure(11004, "模型密钥解密失败，请检查加密主密钥", 500) from error
    except psycopg.Error as error:
        log.exception("Model configuration database operation failed (write=%s)", write)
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
        log.exception("Chat model environment configuration is invalid")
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
        log.exception("Embedding model environment configuration is invalid")
        raise ProviderFailure(11004, "向量模型环境配置无效", 500) from error


def _insert_chat(connection, request: ProviderCreate) -> None:
    nonce, ciphertext = _protect_key(connection, request.apiKey.get_secret_value())
    temperature = 0.2 if request.temperature is None else request.temperature
    connection.execute(
        """INSERT INTO llm_providers (id, base_url, api_key_nonce, api_key_ciphertext, model, temperature)
           VALUES (%s, %s, %s, %s, %s, %s)""",
        (request.id, str(request.baseUrl).rstrip("/"), nonce, ciphertext, _required(request.model, "文字模型"), temperature),
    )


def seed_environment() -> None:
    if not enabled():
        return
    with settings(write=True) as connection:
        if _default_id(connection) is None:
            model = _environment_chat()
            if model:
                existing = connection.execute("SELECT id FROM llm_providers WHERE id = %s", ("environment-chat",)).fetchone()
                if existing is None:
                    _insert_chat(connection, ProviderCreate(
                        id="environment-chat", baseUrl=str(model.base_url), apiKey=model.api_key, model=model.model,
                    ))
                _set_default(connection, "environment-chat")
        if _embedding_row(connection) is None:
            embedding = _environment_embedding()
            if embedding:
                _save_embedding_row(
                    connection, str(embedding.base_url).rstrip("/"), embedding.model,
                    *_protect_key(connection, embedding.api_key.get_secret_value()),
                )


def list_providers() -> list[ProviderConfig]:
    with settings() as connection:
        default_id = _default_id(connection)
        return [_view(row, default_id) for row in connection.execute("SELECT * FROM llm_providers ORDER BY id")]


def get_provider(provider_id: str) -> ProviderConfig:
    with settings() as connection:
        return _view(_chat_row(connection, provider_id), _default_id(connection))


def get_default_id() -> str | None:
    with settings() as connection:
        return _default_id(connection)


def create_provider(request: ProviderCreate) -> None:
    if request.id in {"list", "default-provider", "routing", "embedding"}:
        raise ProviderFailure(400, "请使用其他供应商编号")
    with settings(write=True) as connection:
        if connection.execute("SELECT id FROM llm_providers WHERE id = %s", (request.id,)).fetchone():
            raise ProviderFailure(11002, "LLM Provider已存在", 409)
        _insert_chat(connection, request)
        if _default_id(connection) is None:
            _set_default(connection, request.id)


def update_provider(provider_id: str, request: ProviderUpdate) -> None:
    with settings(write=True) as connection:
        before = _chat_row(connection, provider_id)
        nonce, ciphertext = before["api_key_nonce"], before["api_key_ciphertext"]
        if request.apiKey is not None:
            nonce, ciphertext = _protect_key(connection, request.apiKey.get_secret_value())
        connection.execute(
            """UPDATE llm_providers SET base_url = %s, model = %s, temperature = %s,
                      api_key_nonce = %s, api_key_ciphertext = %s WHERE id = %s""",
            (str(request.baseUrl).rstrip("/") if request.baseUrl is not None else before["base_url"],
             _required(request.model, "文字模型") if request.model is not None else before["model"],
             request.temperature if request.temperature is not None else before["temperature"],
             nonce, ciphertext, provider_id),
        )


def delete_provider(provider_id: str) -> None:
    with settings(write=True) as connection:
        _chat_row(connection, provider_id)
        if provider_id == _default_id(connection):
            raise ProviderFailure(11007, "默认Provider不可删除", 409)
        connection.execute("DELETE FROM llm_providers WHERE id = %s", (provider_id,))


def set_default_provider(provider_id: str) -> None:
    with settings(write=True) as connection:
        _chat_row(connection, provider_id)
        _set_default(connection, provider_id)


def selected_chat(provider_id: str) -> ModelConnection:
    with settings() as connection:
        return _chat_connection(_chat_row(connection, provider_id))


def default_chat() -> ModelConnection:
    return _cached("default_chat", _load_default_chat)


def routing_settings() -> RoutingSettings:
    if not enabled() or not _database_ready():
        return RoutingSettings()
    with settings() as connection:
        row = connection.execute("SELECT to_jsonb(s) AS settings FROM llm_global_settings s WHERE id = 1").fetchone()
        data = row["settings"] if row else {}
        return RoutingSettings(fastChatProviderId=data.get("fast_chat_provider_id"),
                               fallbackChatProviderId=data.get("fallback_chat_provider_id"))


def _database_ready() -> bool:
    from app.core import database
    return database._sync_pool is not None


def save_routing_settings(request: RoutingSettings) -> None:
    with settings(write=True) as connection:
        for provider_id in (request.fastChatProviderId, request.fallbackChatProviderId):
            if provider_id is not None:
                _chat_row(connection, provider_id)
        connection.execute("""UPDATE llm_global_settings SET fast_chat_provider_id = %s,
                           fallback_chat_provider_id = %s WHERE id = 1""",
                           (request.fastChatProviderId, request.fallbackChatProviderId))


def routed_chat(tier: str = "strong") -> ModelConnection:
    if tier not in {"fast", "strong"}:
        raise ValueError("Unknown model tier")
    if tier == "fast" and enabled() and _database_ready():
        provider_id = _cached("routing", routing_settings).fastChatProviderId
        if provider_id:
            return _cached("fast_chat", lambda: selected_chat(provider_id))
    return default_chat()


def fallback_chat() -> ModelConnection | None:
    if not enabled() or not _database_ready():
        return None
    provider_id = _cached("routing", routing_settings).fallbackChatProviderId
    return _cached("fallback_chat", lambda: selected_chat(provider_id)) if provider_id else None


def _load_default_chat() -> ModelConnection:
    if enabled():
        with settings() as connection:
            row = connection.execute(
                """SELECT p.* FROM llm_providers p
                   JOIN llm_global_settings s ON p.id = s.default_chat_provider_id WHERE s.id = 1"""
            ).fetchone()
            if row:
                return _chat_connection(row)
    model = _environment_chat()
    if model:
        return model
    raise ProviderFailure(11001, "请由管理员配置平台默认文字模型", 404)


def get_embedding() -> EmbeddingConfig | None:
    with settings() as connection:
        row = _embedding_row(connection)
        return EmbeddingConfig(baseUrl=row["base_url"], model=row["model"]) if row else None


def embedding_available() -> bool:
    if enabled():
        with settings() as connection:
            if _embedding_row(connection):
                return True
    return _environment_embedding() is not None


def selected_embedding() -> EmbeddingConnection:
    with settings() as connection:
        row = _embedding_row(connection)
        if row:
            return _embedding_connection(row)
    raise ProviderFailure(11001, "请先配置向量模型", 404)


def default_embedding() -> EmbeddingConnection:
    return embedding_space()[0]


def embedding_space() -> tuple[EmbeddingConnection, int]:
    return _cached("embedding_space", _load_embedding_space)


def _load_embedding_space() -> tuple[EmbeddingConnection, int]:
    with settings() as connection:
        row = connection.execute(
            """SELECT s.vector_space_version, e.* FROM public.llm_global_settings s
               LEFT JOIN public.llm_embedding_settings e ON e.id = s.id WHERE s.id = 1"""
        ).fetchone()
        version = row["vector_space_version"]
        if enabled() and row["model"] is not None:
            return _embedding_connection(row), version
    model = _environment_embedding()
    if model:
        return model, version
    raise ProviderFailure(11001, "请由管理员配置全局向量模型", 404)


def _save_embedding_row(connection, url: str, model: str, nonce: str, ciphertext: str) -> None:
    connection.execute(
        """INSERT INTO llm_embedding_settings (id, base_url, model, api_key_nonce, api_key_ciphertext)
           VALUES (1, %s, %s, %s, %s)
           ON CONFLICT (id) DO UPDATE SET base_url = EXCLUDED.base_url, model = EXCLUDED.model,
               api_key_nonce = EXCLUDED.api_key_nonce, api_key_ciphertext = EXCLUDED.api_key_ciphertext""",
        (url, model, nonce, ciphertext),
    )


def save_embedding(request: EmbeddingUpdate) -> list[RebuildTask]:
    with settings(write=True) as connection:
        before = _embedding_row(connection)
        api_key = request.apiKey.get_secret_value() if request.apiKey is not None else ""
        if before and not api_key.strip():
            nonce, ciphertext = before["api_key_nonce"], before["api_key_ciphertext"]
        else:
            nonce, ciphertext = _protect_key(connection, api_key)
        url, model = str(request.baseUrl).rstrip("/"), _required(request.model, "向量模型")
        _save_embedding_row(connection, url, model, nonce, ciphertext)
        if before and (before["base_url"], before["model"]) == (url, model):
            return []
        return [RebuildTask(kbId=row["kb_id"], attemptId=row["attempt_id"]) for row in connection.execute(
            "SELECT kb_id, attempt_id FROM public.hireu_reset_vector_space(%s) WHERE attempt_id IS NOT NULL",
            (request.rebuild,),
        )]
