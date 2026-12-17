"""管理全局向量模型配置与向量空间重建。"""

from app.core.model_client import EmbeddingConnection
from app.modules.providers.schemas import EmbeddingConfig, EmbeddingUpdate, RebuildTask
from app.modules.providers.store import (
    ProviderFailure, _cached, _embedding_connection, _embedding_row, _environment_embedding, _protect_key,
    _required, enabled, settings,
)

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


\n