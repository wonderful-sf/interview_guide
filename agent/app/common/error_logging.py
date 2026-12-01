import logging
import re
from contextvars import ContextVar
from traceback import format_exception

from starlette.datastructures import State

request_state: ContextVar[State | None] = ContextVar("error_log_request_state", default=None)
_credential = re.compile(
    r"""(?i)(Bearer +|["']?(?:api[_-]?key|password|token)["']?\s*[:=]\s*["']?)[^\s"',}]+"""
)


class _CredentialFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        if record.exc_info:
            trace = "".join(format_exception(*record.exc_info)).rstrip()
            state = request_state.get()
            key = getattr(state, "model_api_key", "")
            if key:
                trace = trace.replace(key, "[redacted]")
            record.exc_text = _credential.sub(r"\1[redacted]", trace)
        return True


log = logging.getLogger("uvicorn.error.hireu")
log.addFilter(_CredentialFilter())
