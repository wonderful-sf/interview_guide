from contextlib import ExitStack, contextmanager
from os import environ
from typing import Iterator

from langfuse import Langfuse, get_client, propagate_attributes
from langfuse.langchain import CallbackHandler
from langchain_core.runnables import RunnableConfig
from langgraph.errors import GraphBubbleUp

from app.common.error_logging import _sanitize, _sanitize_value, log

_client_used = False
_initialized = False


def _mask_trace(*, data, **_kwargs):
    from app.core.guardrails import redact_value
    return _sanitize_value(redact_value(data))


class _SafeCallbackHandler(CallbackHandler):
    """SDK 的 status_message 不经过 mask，进入 SDK 前先清洗异常文本。"""

    def on_retriever_error(self, error: BaseException, **kwargs):
        return super().on_retriever_error(RuntimeError(_sanitize(str(error))), **kwargs)

    def on_chain_error(self, error: BaseException, **kwargs):
        # interrupt 等控制流继续保留非错误语义，同时不把中断载荷交给 SDK。
        safe = GraphBubbleUp() if isinstance(error, GraphBubbleUp) else RuntimeError(_sanitize(str(error)))
        return super().on_chain_error(safe, **kwargs)

    def on_tool_error(self, error: BaseException, **kwargs):
        return super().on_tool_error(RuntimeError(_sanitize(str(error))), **kwargs)

    def on_llm_error(self, error: BaseException, **kwargs):
        return super().on_llm_error(RuntimeError(_sanitize(str(error))), **kwargs)


def initialize_tracing() -> None:
    """只在显式启用时初始化 SDK，并统一遮蔽所有上传的追踪数据。"""
    global _client_used, _initialized
    if _initialized or not _enabled():
        return
    try:
        Langfuse(mask=_mask_trace)
        _initialized = True
        _client_used = True
    except Exception as error:
        log.warning("Optional Langfuse initialization unavailable (%s)", type(error).__name__)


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
    initialize_tracing()
    if not _initialized:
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
        handler = _SafeCallbackHandler()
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
        yield config
    except BaseException as error:
        try:
            observation.update(level="ERROR", status_message=_sanitize(str(error)))
        except Exception:
            log.exception("Langfuse error observation update failed")
        raise
    finally:
        # close() 不把业务异常传给 SDK 自动记录，且清理失败不能改变业务结果。
        try:
            stack.close()
        except Exception:
            log.exception("Langfuse context cleanup failed")


def shutdown_tracing() -> None:
    """应用关闭时刷新并释放已使用的 Langfuse 客户端。"""
    global _client_used, _initialized
    if not _client_used:
        return
    _client_used = False
    _initialized = False
    try:
        get_client().shutdown()
    except Exception:
        log.exception("Langfuse client shutdown failed")
