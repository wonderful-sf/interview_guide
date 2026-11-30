from contextlib import asynccontextmanager

import httpx
from fastapi import Depends, FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from app.common.dependencies import trace_request
from app.common.schemas import ErrorResponse
from app.core.internal_auth import require_service_token
from app.modules.assistants.router import router as assistant_router
from app.modules.interview.router import router as interview_router
from app.modules.interview_schedule.router import router as invite_router
from app.modules.knowledgebase.router import router as knowledge_router
from app.modules.providers import repository
from app.modules.providers.router import router as providers_router
from app.modules.resume_analysis.router import router as resume_router


@asynccontextmanager
async def lifespan(app: FastAPI):
    with httpx.Client(follow_redirects=False) as sync_http:
        async with httpx.AsyncClient(follow_redirects=False) as async_http:
            app.state.sync_http = sync_http
            app.state.async_http = async_http
            app.state.default_chat = repository.default_chat
            app.state.default_embedding = repository.default_embedding
            yield


app = FastAPI(title="HireU AI Service", lifespan=lifespan)
app.middleware("http")(trace_request)
internal_errors = {
    401: {"model": ErrorResponse, "description": "内部认证失败"},
    422: {"model": ErrorResponse, "description": "请求字段无效"},
    500: {"model": ErrorResponse, "description": "AI 服务执行失败"},
}
app.include_router(providers_router, dependencies=[Depends(require_service_token)], responses=internal_errors)
app.include_router(resume_router, dependencies=[Depends(require_service_token)], responses=internal_errors)
generation_errors = {
    **internal_errors,
    502: {"model": ErrorResponse, "description": "模型调用或结果校验失败"},
    504: {"model": ErrorResponse, "description": "模型调用超时"},
}
app.include_router(invite_router, dependencies=[Depends(require_service_token)], responses=generation_errors)
app.include_router(interview_router, dependencies=[Depends(require_service_token)], responses=generation_errors)
app.include_router(knowledge_router, dependencies=[Depends(require_service_token)], responses=generation_errors)
app.include_router(assistant_router, dependencies=[Depends(require_service_token)], responses=generation_errors)


@app.exception_handler(RequestValidationError)
async def invalid_request(_request: Request, _error: RequestValidationError):
    return JSONResponse(status_code=422, content={"detail": "请求字段无效"})


@app.exception_handler(repository.ProviderFailure)
async def provider_error(_request: Request, error: repository.ProviderFailure):
    return JSONResponse(status_code=error.status, content={
        "detail": {"code": error.code, "message": str(error)},
    })


@app.get("/health")
async def health():
    return {"status": "UP"}
