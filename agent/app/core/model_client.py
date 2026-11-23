from typing import Annotated, Literal

from fastapi import Request
from langchain_openai import ChatOpenAI, OpenAIEmbeddings
from pydantic import AnyHttpUrl, BaseModel, Field, SecretStr, StringConstraints, field_validator

NonBlank = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]


class EndpointConnection(BaseModel):
    base_url: AnyHttpUrl = Field(alias="baseUrl", max_length=1000)
    model: NonBlank = Field(max_length=200)
    api_key: SecretStr = Field(alias="apiKey", min_length=1)

    @field_validator("base_url")
    @classmethod
    def validate_base_url(cls, value: AnyHttpUrl) -> AnyHttpUrl:
        if any(getattr(value, part) is not None for part in ("username", "password", "query", "fragment")):
            raise ValueError("Model base URL must contain only the endpoint root")
        return value


class ModelConnection(EndpointConnection):
    temperature: float = Field(ge=0, le=2, strict=True)


class EmbeddingConnection(EndpointConnection):
    dimensions: Literal[1024]


class TimedCall(BaseModel):
    timeout_ms: int = Field(alias="timeoutMs", gt=0, strict=True)

    @property
    def timeout_seconds(self) -> float:
        return self.timeout_ms / 1000


class ModelCallRequest(TimedCall):
    connection: ModelConnection = Field(alias="modelConfig")


class EmbeddingCall(TimedCall):
    connection: EmbeddingConnection = Field(alias="modelConfig")


def chat_model(request: Request, options: ModelCallRequest) -> ChatOpenAI:
    connection = options.connection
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


def embedding_model(request: Request, options: EmbeddingCall) -> OpenAIEmbeddings:
    connection = options.connection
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
