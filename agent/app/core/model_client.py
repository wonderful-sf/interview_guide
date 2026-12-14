from asyncio import to_thread, timeout
from typing import Annotated, Literal

from fastapi import Request
from langchain_openai import ChatOpenAI, OpenAIEmbeddings
from langchain_core.runnables import Runnable
from langchain_core.messages import BaseMessage
import httpx
from openai import APITimeoutError
from pydantic import (
    AfterValidator,
    AnyHttpUrl,
    BaseModel,
    BeforeValidator,
    ConfigDict,
    Field,
    SecretStr,
    StringConstraints,
    UrlConstraints,
)

NonBlank = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]


def strip_text(value: object) -> object:
    return value.strip() if isinstance(value, str) else value


def endpoint_root(value: AnyHttpUrl) -> AnyHttpUrl:
    if any(getattr(value, part) is not None for part in ("username", "password", "query", "fragment")):
        raise ValueError("Model base URL must contain only the endpoint root")
    return value


ModelBaseUrl = Annotated[
    AnyHttpUrl,
    UrlConstraints(max_length=1000),
    BeforeValidator(strip_text),
    AfterValidator(endpoint_root),
]


class EndpointConnection(BaseModel):
    model_config = ConfigDict(hide_input_in_errors=True)
    base_url: ModelBaseUrl = Field(alias="baseUrl")
    model: NonBlank = Field(max_length=200)
    api_key: SecretStr = Field(alias="apiKey", min_length=1)


class ModelConnection(EndpointConnection):
    temperature: float = Field(ge=0, le=2, strict=True)


class EmbeddingConnection(EndpointConnection):
    dimensions: Literal[1024]


class TimedCall(BaseModel):
    model_config = ConfigDict(extra="forbid")
    timeout_ms: int = Field(alias="timeoutMs", gt=0, strict=True)

    @property
    def timeout_seconds(self) -> float:
        return self.timeout_ms / 1000


class RoutedChatModel(Runnable):
    """Preserve LangChain bindings and retry only before any output, within one budget."""

    def __init__(self, primary, fallback=None, *, timeout_seconds=120, transforms=()):
        self.primary, self.fallback = primary, fallback
        self.timeout_seconds, self.transforms = timeout_seconds, transforms

    def __getattr__(self, name):
        return getattr(self.primary, name)

    def _bind(self, name, *args, **kwargs):
        # Bind eagerly so callers can catch unsupported structured-output capabilities.
        primary = getattr(self._model(self.primary), name)(*args, **kwargs)
        fallback = getattr(self._model(self.fallback), name)(*args, **kwargs) if self.fallback is not None else None
        return RoutedChatModel(primary, fallback, timeout_seconds=self.timeout_seconds)

    def bind_tools(self, *args, **kwargs):
        return self._bind("bind_tools", *args, **kwargs)

    def with_structured_output(self, *args, **kwargs):
        return self._bind("with_structured_output", *args, **kwargs)

    def _model(self, target):
        for name, args, kwargs in self.transforms:
            target = getattr(target, name)(*args, **kwargs)
        return target

    @staticmethod
    def _input(value):
        from app.core.guardrails import redact_value
        if hasattr(value, "to_messages"):
            value = value.to_messages()
        return redact_value(value)

    @staticmethod
    def _retry(error):
        if isinstance(error, (TimeoutError, httpx.TimeoutException, APITimeoutError)):
            return False
        status = getattr(error, "status_code", None)
        if status is None:
            status = getattr(getattr(error, "response", None), "status_code", None)
        return status in {429, 502, 503, 504}

    def invoke(self, input, config=None, **kwargs):
        clean = self._input(input)
        try:
            return self._model(self.primary).invoke(clean, config=config, **kwargs)
        except Exception as error:
            if self.fallback is None or not self._retry(error):
                raise
            return self._model(self.fallback).invoke(clean, config=config, **kwargs)

    async def ainvoke(self, input, config=None, **kwargs):
        clean = self._input(input)
        async with timeout(self.timeout_seconds):
            try:
                return await self._model(self.primary).ainvoke(clean, config=config, **kwargs)
            except Exception as error:
                if self.fallback is None or not self._retry(error):
                    raise
                return await self._model(self.fallback).ainvoke(clean, config=config, **kwargs)

    async def astream(self, input, config=None, **kwargs):
        clean = self._input(input)
        emitted = False
        async with timeout(self.timeout_seconds):
            try:
                async for chunk in self._model(self.primary).astream(clean, config=config, **kwargs):
                    emitted = True
                    yield chunk
            except Exception as error:
                if emitted or self.fallback is None or not self._retry(error):
                    raise
                async for chunk in self._model(self.fallback).astream(clean, config=config, **kwargs):
                    yield chunk


async def chat_model(request: Request, options: TimedCall, connection: ModelConnection | None = None,
                     *, tier: Literal["fast", "strong"] = "strong") -> RoutedChatModel:
    fallback_connection = None
    if connection is None:
        from app.modules.providers import repository
        if tier == "fast":
            connection = await to_thread(repository.routed_chat, tier)
        else:
            connection = await to_thread(request.app.state.default_chat)
        fallback_connection = await to_thread(repository.fallback_chat)
    request.state.model_api_key = connection.api_key.get_secret_value()
    request.state.model_api_keys = [connection.api_key.get_secret_value()]
    if fallback_connection:
        request.state.model_api_keys.append(fallback_connection.api_key.get_secret_value())
    primary = _chat_client(request, options, connection)
    fallback = _chat_client(request, options, fallback_connection) if fallback_connection else None
    return RoutedChatModel(primary, fallback, timeout_seconds=options.timeout_seconds)


def _chat_client(request: Request, options: TimedCall, connection: ModelConnection) -> ChatOpenAI:
    return ChatOpenAI(
        base_url=str(connection.base_url).rstrip("/"),
        model=connection.model,
        api_key=connection.api_key,
        temperature=connection.temperature,
        timeout=options.timeout_seconds,
        max_retries=0,
        use_responses_api=False,
        http_socket_options=(),
        http_client=request.app.state.sync_http,
        http_async_client=request.app.state.async_http,
    )


async def embedding_model(
    request: Request, options: TimedCall, connection: EmbeddingConnection | None = None
) -> OpenAIEmbeddings:
    if connection is None:
        connection = await to_thread(request.app.state.default_embedding)
    request.state.model_api_key = connection.api_key.get_secret_value()
    return OpenAIEmbeddings(
        base_url=str(connection.base_url).rstrip("/"),
        model=connection.model,
        api_key=connection.api_key,
        dimensions=connection.dimensions,
        check_embedding_ctx_length=False,
        request_timeout=options.timeout_seconds,
        max_retries=0,
        http_client=request.app.state.sync_http,
        http_async_client=request.app.state.async_http,
    )
