import os
import asyncio
from contextlib import asynccontextmanager
from weakref import WeakValueDictionary

# 在加载模型模块前设置默认值，部署可通过环境变量显式启用追踪。
os.environ.setdefault("LANGSMITH_TRACING", "false")
os.environ.setdefault("LANGCHAIN_TRACING_V2", "false")

import httpx
from fastapi import Depends, FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from app.common.dependencies import trace_request
from app.common.schemas import ErrorResponse
from app.common.security import verify_internal_token
from app.core.config import JAVA_INTERNAL_BASE_URL
from app.core.database import open_pools
from app.core.tracing import initialize_tracing, shutdown_tracing
from app.modules.assistants.candidate.graph import build_candidate_graph
from app.modules.assistants.checkpoints import open_checkpointer
from app.modules.assistants.hr.graph import build_hr_graph
from app.modules.assistants.java_client import JavaAssistantClient
from app.modules.assistants.router import router as assistant_router
from app.modules.assistants.memory import open_memory_store
from app.modules.assistants.memory_router import router as memory_router
from app.modules.interview.interviewer_graph import build_interviewer_graph
from app.modules.interview.interviewer_router import router as interviewer_router
from app.modules.interview.router import router as interview_router
from app.modules.interview_schedule.router import router as invite_router
from app.modules.knowledgebase.router import router as knowledge_router
from app.modules.providers import repository
from app.modules.providers.router import router as providers_router
from app.modules.resume_analysis.router import router as resume_router


@asynccontextmanager
async def lifespan(app: FastAPI):
    app.state.memory_tasks = set()
    initialize_tracing()
    try:
        async with open_pools():
            with httpx.Client(follow_redirects=False) as sync_http:
                async with httpx.AsyncClient(follow_redirects=False) as async_http:
                    app.state.sync_http = sync_http
                    app.state.async_http = async_http
                    app.state.default_chat = repository.default_chat
                    app.state.default_embedding = repository.default_embedding
                    app.state.java_assistant_client = JavaAssistantClient(async_http, JAVA_INTERNAL_BASE_URL)
                    override = getattr(app.state, "checkpoint_saver_override", None)
                    async with open_checkpointer(override) as checkpointer:
                        async with open_memory_store() as memory_store:
                            app.state.checkpointer = checkpointer
                            app.state.memory_store = memory_store
                            app.state.assistant_thread_locks = WeakValueDictionary()
                            app.state.candidate_graph = build_candidate_graph(checkpointer) if checkpointer is not None else None
                            app.state.hr_graph = build_hr_graph(checkpointer) if checkpointer is not None else None
                            app.state.interviewer_graph = build_interviewer_graph(checkpointer) if checkpointer is not None else None
                            try:
                                yield
                            finally:
                                tasks = list(app.state.memory_tasks)
                                for task in tasks:
                                    task.cancel()
                                await asyncio.gather(*tasks, return_exceptions=True)
                                app.state.memory_tasks.clear()
                                app.state.memory_store = None
    finally:
        shutdown_tracing()


app = FastAPI(title="HireU AI Service", lifespan=lifespan)
app.middleware("http")(trace_request)
internal_errors = {
    422: {"model": ErrorResponse, "description": "请求字段无效"},
    500: {"model": ErrorResponse, "description": "AI 服务执行失败"},
}
# 所有 /internal/v1/** 业务路由统一挂载内部令牌依赖；/health 探针不挂载，保持可用。
internal_auth = [Depends(verify_internal_token)]
app.include_router(providers_router, responses=internal_errors, dependencies=internal_auth)
app.include_router(resume_router, responses=internal_errors, dependencies=internal_auth)
generation_errors = {
    **internal_errors,
    502: {"model": ErrorResponse, "description": "模型调用或结果校验失败"},
    504: {"model": ErrorResponse, "description": "模型调用超时"},
}
app.include_router(invite_router, responses=generation_errors, dependencies=internal_auth)
app.include_router(interview_router, responses=generation_errors, dependencies=internal_auth)
app.include_router(knowledge_router, responses=generation_errors, dependencies=internal_auth)
app.include_router(assistant_router, responses=generation_errors, dependencies=internal_auth)
app.include_router(interviewer_router, responses=generation_errors, dependencies=internal_auth)
app.include_router(memory_router, responses=generation_errors, dependencies=internal_auth)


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
