import logging
import re
from time import perf_counter
from uuid import uuid4

from fastapi import Request
from fastapi.responses import JSONResponse

log = logging.getLogger("uvicorn.error")
REQUEST_ID = re.compile(r"[a-zA-Z0-9._-]{1,100}")


async def trace_request(request: Request, call_next):
    request_id = request.headers.get("X-Request-Id", "")
    if not REQUEST_ID.fullmatch(request_id):
        request_id = uuid4().hex
    started = perf_counter()
    try:
        response = await call_next(request)
    except Exception as error:
        log.error("AI request failed: requestId=%s type=%s", request_id, type(error).__name__)
        response = JSONResponse(status_code=500, content={"detail": "AI 服务执行失败"})
    response.headers["X-Request-Id"] = request_id
    if request.url.path.startswith("/internal/"):
        log.info(
            "AI request: requestId=%s status=%s elapsedMs=%s",
            request_id, response.status_code, round((perf_counter() - started) * 1000),
        )
    return response
