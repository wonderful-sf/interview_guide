"""统一导出模型供应商与向量模型仓储接口。"""

from app.modules.providers import chat_repository, embedding_repository
from app.modules.providers.schemas import ProviderCreate
from app.modules.providers.store import (
    ProviderFailure, _default_id, _embedding_row, _environment_chat, _environment_embedding, _protect_key,
    _set_default, _invalidate_cache, enabled, settings,
)
from app.modules.providers.chat_repository import (
    create_provider, default_chat, delete_provider, fallback_chat, get_default_id, get_provider, list_providers,
    routed_chat, routing_settings, save_routing_settings, selected_chat, set_default_provider, update_provider,
)
from app.modules.providers.embedding_repository import (
    default_embedding, embedding_available, embedding_space, get_embedding, save_embedding, selected_embedding,
)

__all__ = [
    "ProviderFailure", "_invalidate_cache", "enabled", "settings",
    "create_provider", "default_chat", "delete_provider", "fallback_chat", "get_default_id", "get_provider",
    "list_providers", "routed_chat", "routing_settings", "save_routing_settings", "selected_chat",
    "set_default_provider", "update_provider",
    "default_embedding", "embedding_available", "embedding_space", "get_embedding", "save_embedding",
    "selected_embedding", "seed_environment",
]


def seed_environment() -> None:
    if not enabled():
        return
    with settings(write=True) as connection:
        if _default_id(connection) is None:
            model = _environment_chat()
            if model:
                existing = connection.execute("SELECT id FROM llm_providers WHERE id = %s", ("environment-chat",)).fetchone()
                if existing is None:
                    chat_repository._insert_chat(connection, ProviderCreate(
                        id="environment-chat", baseUrl=str(model.base_url), apiKey=model.api_key, model=model.model,
                    ))
                _set_default(connection, "environment-chat")
        if _embedding_row(connection) is None:
            embedding = _environment_embedding()
            if embedding:
                embedding_repository._save_embedding_row(
                    connection, str(embedding.base_url).rstrip("/"), embedding.model,
                    *_protect_key(connection, embedding.api_key.get_secret_value()),
                )
