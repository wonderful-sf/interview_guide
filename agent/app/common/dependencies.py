import re
from time import perf_counter
from uuid import uuid4

from fastapi import Request
from fastapi.responses import JSONResponse

from app.common.error_logging import log, request_state

REQUEST_ID = re.compile(r"[a-zA-Z0-9._-]{1,100}")


async def trace_request(request: Request, call_next):
    request_id = request.headers.get("X-Request-Id", "")
    if not REQUEST_ID.fullmatch(request_id):
        request_id = uuid4().hex
    request.state.request_id = request_id
    started = perf_counter()
    context = request_state.set(request.state)
    try:
        response = await call_next(request)
    except Exception:
        log.exception("AI request failed: requestId=%s", request_id)
        response = JSONResponse(status_code=500, content={"detail": "AI 服务执行失败"})
    finally:
        request_state.reset(context)
    response.headers["X-Request-Id"] = request_id
    if request.url.path.startswith("/internal/"):
        log.info(
            "AI request: requestId=%s status=%s elapsedMs=%s",
            request_id, response.status_code, round((perf_counter() - started) * 1000),
        )
    return response
