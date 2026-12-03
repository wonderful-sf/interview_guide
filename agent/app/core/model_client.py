from asyncio import to_thread
from typing import Annotated, Literal

from fastapi import Request
from langchain_openai import ChatOpenAI, OpenAIEmbeddings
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


async def chat_model(request: Request, options: TimedCall, connection: ModelConnection | None = None) -> ChatOpenAI:
    if connection is None:
        connection = await to_thread(request.app.state.default_chat)
    request.state.model_api_key = connection.api_key.get_secret_value()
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
