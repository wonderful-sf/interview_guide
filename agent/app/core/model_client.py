from asyncio import get_running_loop, sleep, to_thread, timeout
import json
import os
from typing import Annotated, Any, Literal

from fastapi import Request
from langchain_openai import ChatOpenAI, OpenAIEmbeddings
from langchain_core.runnables import Runnable
from langchain_core.messages import BaseMessage
import httpx
from openai import APIConnectionError, APITimeoutError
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
        if isinstance(error, (APIConnectionError, httpx.ConnectError, httpx.RemoteProtocolError)):
            return True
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
        deadline = get_running_loop().time() + self.timeout_seconds
        retried = False
        async with timeout(self.timeout_seconds):
            target = self.primary
            while True:
                try:
                    return await self._model(target).ainvoke(clean, config=config, **kwargs)
                except Exception as error:
                    if not self._retry(error):
                        raise
                    if target is self.primary and self.fallback is not None:
                        target = self.fallback
                        continue
                    if self.fallback is None and not retried and deadline - get_running_loop().time() > 0.55:
                        retried = True
                        await sleep(0.5)
                        continue
                    raise

    async def astream(self, input, config=None, **kwargs):
        clean = self._input(input)
        emitted = False
        deadline = get_running_loop().time() + self.timeout_seconds
        target = self.primary
        retried = False
        async with timeout(self.timeout_seconds):
            while True:
                try:
                    async for chunk in self._model(target).astream(clean, config=config, **kwargs):
                        emitted = True
                        yield chunk
                    return
                except Exception as error:
                    if emitted or not self._retry(error):
                        raise
                    if target is self.primary and self.fallback is not None:
                        target = self.fallback
                        continue
                    if self.fallback is None and not retried and deadline - get_running_loop().time() > 0.55:
                        retried = True
                        await sleep(0.5)
                        continue
                    raise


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
    _record_model_key(request, connection.api_key.get_secret_value())
    if fallback_connection:
        if _same_connection(connection, fallback_connection):
            fallback_connection = None
        else:
            _record_model_key(request, fallback_connection.api_key.get_secret_value())
    primary = _chat_client(request, options, connection)
    fallback = _chat_client(request, options, fallback_connection) if fallback_connection else None
    return RoutedChatModel(primary, fallback, timeout_seconds=options.timeout_seconds)


def _chat_extra_body() -> dict[str, Any] | None:
    """从环境变量 AI_CHAT_EXTRA_BODY 读取可选 JSON 请求体扩展参数（如关闭思考模式）。"""
    raw = os.getenv("AI_CHAT_EXTRA_BODY", "").strip()
    if not raw:
        return None
    try:
        parsed = json.loads(raw)
    except json.JSONDecodeError as error:
        raise ValueError("AI_CHAT_EXTRA_BODY 必须是合法的 JSON 对象") from error
    if not isinstance(parsed, dict):
        raise ValueError("AI_CHAT_EXTRA_BODY 必须是 JSON 对象")
    return parsed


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
        extra_body=_chat_extra_body(),
    )


async def embedding_model(
    request: Request, options: TimedCall, connection: EmbeddingConnection | None = None
) -> OpenAIEmbeddings:
    if connection is None:
        connection = await to_thread(request.app.state.default_embedding)
    _record_model_key(request, connection.api_key.get_secret_value())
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


def _record_model_key(request: Request, key: str) -> None:
    request.state.model_api_key = key
    keys = list(getattr(request.state, "model_api_keys", []))
    if key not in keys:
        keys.append(key)
    request.state.model_api_keys = keys


def _same_connection(left, right) -> bool:
    return (str(left.base_url).rstrip("/"), left.model, left.api_key.get_secret_value()) == (
        str(right.base_url).rstrip("/"), right.model, right.api_key.get_secret_value())
