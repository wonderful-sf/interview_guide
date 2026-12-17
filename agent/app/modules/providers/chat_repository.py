"""管理文字模型供应商及路由配置。"""

from app.core.model_client import ModelConnection
from app.modules.providers.schemas import ProviderConfig, ProviderCreate, ProviderUpdate, RoutingSettings
from app.modules.providers.store import (
    ProviderFailure, _cached, _chat_connection, _chat_row, _default_id, _environment_chat, _protect_key,
    _required, _set_default, _view, enabled, settings,
)

def _insert_chat(connection, request: ProviderCreate) -> None:
    nonce, ciphertext = _protect_key(connection, request.apiKey.get_secret_value())
    temperature = 0.2 if request.temperature is None else request.temperature
    connection.execute(
        """INSERT INTO llm_providers (id, base_url, api_key_nonce, api_key_ciphertext, model, temperature)
           VALUES (%s, %s, %s, %s, %s, %s)""",
        (request.id, str(request.baseUrl).rstrip("/"), nonce, ciphertext, _required(request.model, "文字模型"), temperature),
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
        raise ValueError("模型档位无效")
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

\n