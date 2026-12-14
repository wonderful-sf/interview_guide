import logging
import re
from contextvars import ContextVar
from traceback import format_exception

from starlette.datastructures import State

request_state: ContextVar[State | None] = ContextVar("error_log_request_state", default=None)
_credential = re.compile(
    r"""(?i)(Bearer +|["']?(?:api[_-]?key|secret[_-]?key|password|token)["']?\s*[:=]\s*["']?)[^\s"',}]+"""
)
_provider_key = re.compile(r"\bsk-[A-Za-z0-9_-]{8,}")


def _sanitize(text: str) -> str:
    from app.core.guardrails import redact_value
    state = request_state.get()
    keys = [getattr(state, "model_api_key", ""), *getattr(state, "model_api_keys", [])]
    for key in keys:
        if key:
            text = text.replace(key, "[redacted]")
    text = _provider_key.sub("[redacted]", _credential.sub(r"\1[redacted]", text))
    return redact_value(text)


def _sanitize_value(value):
    if isinstance(value, str):
        return _sanitize(value)
    if isinstance(value, dict):
        return {key: ("[redacted]" if isinstance(key, str) and re.fullmatch(
            r"(?i)(api[_-]?key|secret[_-]?key|password|token)", key) else _sanitize_value(item))
            for key, item in value.items()}
    if isinstance(value, tuple):
        return tuple(_sanitize_value(item) for item in value)
    if isinstance(value, list):
        return [_sanitize_value(item) for item in value]
    return value


class _CredentialFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        if isinstance(record.msg, dict) and not record.args:
            record.msg = _sanitize_value(record.msg)
        else:
            try:
                message = record.getMessage()
            except Exception:
                # 格式错误时不回显原参数，避免日志处理自身泄漏凭据。
                message = "Log message formatting failed"
            record.msg = _sanitize(message)
        record.args = ()
        if record.exc_info:
            trace = "".join(format_exception(*record.exc_info)).rstrip()
            record.exc_text = _sanitize(trace)
        elif record.exc_text:
            record.exc_text = _sanitize(record.exc_text)
        return True


log = logging.getLogger("uvicorn.error.hireu")
log.addFilter(_CredentialFilter())
