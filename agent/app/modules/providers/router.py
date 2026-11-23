from fastapi import APIRouter, Request

from app.core.model_client import ModelCallRequest, chat_model
from app.modules.providers.schemas import ProviderTestResult
from app.modules.providers.service import test_chat

router = APIRouter(prefix="/internal/v1/providers")


@router.post("/chat/test")
async def probe_chat(options: ModelCallRequest, request: Request) -> ProviderTestResult:
    return await test_chat(chat_model(request, options), options.connection.model, options.timeout_seconds)
