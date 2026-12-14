from asyncio import to_thread

from fastapi import APIRouter, Request, Response
from app.core.model_client import TimedCall, chat_model, embedding_model
from app.modules.providers import repository
from app.modules.providers.schemas import (
    DefaultProvider, EmbeddingAvailability, EmbeddingConfigResult, EmbeddingUpdate, ProviderConfig,
    ProviderCreate, ProviderErrorResponse, ProviderId, ProviderList, ProviderTestResult, ProviderUpdate, RebuildTasks, RoutingSettings,
)
from app.modules.providers.service import test_chat, test_embedding

router = APIRouter(prefix="/internal/v1/providers", responses={
    status: {"model": ProviderErrorResponse}
    for status in (400, 404, 409, 500)
})


@router.get("/routing")
def get_routing() -> RoutingSettings:
    return repository.routing_settings()


@router.put("/routing", status_code=204)
def save_routing(options: RoutingSettings) -> Response:
    repository.save_routing_settings(options)
    return Response(status_code=204)


@router.get("/chat")
def list_chat() -> ProviderList:
    return ProviderList(providers=repository.list_providers())


@router.get("/chat/{provider_id}")
def get_chat(provider_id: ProviderId) -> ProviderConfig:
    return repository.get_provider(provider_id)


@router.post("/chat", status_code=204)
def create_chat(options: ProviderCreate) -> Response:
    repository.create_provider(options)
    return Response(status_code=204)


@router.put("/chat/{provider_id}", status_code=204)
def update_chat(provider_id: ProviderId, options: ProviderUpdate) -> Response:
    repository.update_provider(provider_id, options)
    return Response(status_code=204)


@router.delete("/chat/{provider_id}", status_code=204)
def delete_chat(provider_id: ProviderId) -> Response:
    repository.delete_provider(provider_id)
    return Response(status_code=204)


@router.post("/chat/{provider_id}/test")
async def test_saved_chat(provider_id: ProviderId, options: TimedCall, request: Request) -> ProviderTestResult:
    connection = await to_thread(repository.selected_chat, provider_id)
    model = await chat_model(request, options, connection)
    return await test_chat(model, connection.model, options.timeout_seconds)


@router.get("/default-chat")
def get_default_chat() -> DefaultProvider:
    return DefaultProvider(defaultProvider=repository.get_default_id())


@router.put("/default-chat", status_code=204)
def set_default_chat(options: DefaultProvider) -> Response:
    repository.set_default_provider(options.defaultProvider or "")
    return Response(status_code=204)


@router.get("/embedding")
def get_embedding() -> EmbeddingConfigResult:
    return EmbeddingConfigResult(config=repository.get_embedding())


@router.get("/embedding/availability")
def embedding_availability() -> EmbeddingAvailability:
    return EmbeddingAvailability(available=repository.embedding_available())


@router.put("/embedding")
def update_embedding(options: EmbeddingUpdate) -> RebuildTasks:
    return RebuildTasks(tasks=repository.save_embedding(options))


@router.post("/embedding/test")
async def test_saved_embedding(options: TimedCall, request: Request) -> ProviderTestResult:
    connection = await to_thread(repository.selected_embedding)
    model = await embedding_model(request, options, connection)
    return await test_embedding(model, options.timeout_seconds)


@router.post("/seed", status_code=204)
def seed() -> Response:
    repository.seed_environment()
    return Response(status_code=204)
