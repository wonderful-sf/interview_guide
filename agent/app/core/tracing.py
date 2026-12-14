from contextlib import ExitStack, contextmanager
from os import environ
from typing import Iterator

from langfuse import Langfuse, get_client, propagate_attributes
from langfuse.langchain import CallbackHandler
from langchain_core.runnables import RunnableConfig

from app.common.error_logging import log

_client_used = False


def _runnable_config(thread_id: str | None, role: str | None) -> RunnableConfig:
    config: RunnableConfig = {"callbacks": []}
    configurable: dict[str, str] = {}
    if thread_id:
        configurable["thread_id"] = thread_id
    if configurable:
        config["configurable"] = configurable
    config["metadata"] = {key: value for key, value in {
        "role": role,
    }.items() if value is not None}
    return config


def _enabled() -> bool:
    return (
        environ.get("LANGFUSE_ENABLED", "false").strip().lower() == "true"
        and bool(environ.get("LANGFUSE_PUBLIC_KEY", "").strip())
        and bool(environ.get("LANGFUSE_SECRET_KEY", "").strip())
    )


@contextmanager
def assistant_trace(
    request_id: str,
    thread_id: str | None,
    account_id: int | str | None,
    role: str | None,
) -> Iterator[RunnableConfig]:
    """为一次助手调用建立 Langfuse trace，并产出 LangGraph 可用配置。"""
    global _client_used
    config = _runnable_config(thread_id, role)
    if not _enabled():
        yield config
        return

    stack = ExitStack()
    try:
        client = get_client()
        trace_context = {"trace_id": Langfuse.create_trace_id(seed=request_id)}
        observation = stack.enter_context(client.start_as_current_observation(
            as_type="span", name="assistant.request", trace_context=trace_context,
        ))
        stack.enter_context(propagate_attributes(
            session_id=thread_id,
            user_id=str(account_id) if account_id is not None else None,
            metadata={"role": role} if role else None,
        ))
        handler = CallbackHandler()
    except Exception:
        # 追踪是可选能力；SDK 初始化失败时助手请求仍可继续。
        try:
            stack.close()
        except Exception:
            log.exception("Langfuse context cleanup failed")
        yield config
        return

    _client_used = True
    config["callbacks"] = [handler]
    config["metadata"] = {**config.get("metadata", {}), "request_id": request_id}
    try:
        with stack:
            yield config
    finally:
        pass


def shutdown_tracing() -> None:
    """应用关闭时刷新并释放已使用的 Langfuse 客户端。"""
    global _client_used
    if not _client_used:
        return
    _client_used = False
    try:
        get_client().shutdown()
    except Exception:
        log.exception("Langfuse client shutdown failed")
