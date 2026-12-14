from typing import Annotated

from pydantic import BaseModel, Field, SecretStr, StringConstraints

from app.core.model_client import ModelBaseUrl

ProviderId = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_-]{1,64}$")]


class ProviderConfig(BaseModel):
    id: str
    baseUrl: str
    maskedApiKey: str = "********"
    model: str
    temperature: float
    defaultChatProvider: bool


class ProviderList(BaseModel):
    providers: list[ProviderConfig]


class ProviderUpdate(BaseModel):
    baseUrl: ModelBaseUrl | None = None
    apiKey: SecretStr | None = None
    model: str | None = Field(default=None, max_length=200)
    temperature: float | None = Field(default=None, ge=0, le=2)


class ProviderCreate(BaseModel):
    id: ProviderId
    baseUrl: ModelBaseUrl
    apiKey: SecretStr
    model: str = Field(max_length=200)
    temperature: float | None = Field(default=None, ge=0, le=2)


class DefaultProvider(BaseModel):
    defaultProvider: str | None


class RoutingSettings(BaseModel):
    fastChatProviderId: ProviderId | None = None
    fallbackChatProviderId: ProviderId | None = None


class EmbeddingConfig(BaseModel):
    baseUrl: str
    maskedApiKey: str = "********"
    model: str
    dimensions: int = 1024


class EmbeddingConfigResult(BaseModel):
    config: EmbeddingConfig | None


class EmbeddingUpdate(BaseModel):
    baseUrl: ModelBaseUrl
    model: str = Field(max_length=200)
    apiKey: SecretStr | None = None
    rebuild: bool


class EmbeddingAvailability(BaseModel):
    available: bool


class RebuildTask(BaseModel):
    kbId: int
    attemptId: str


class RebuildTasks(BaseModel):
    tasks: list[RebuildTask]


class ProviderTestResult(BaseModel):
    success: bool
    message: str
    model: str


class ProviderError(BaseModel):
    code: int
    message: str


class ProviderErrorResponse(BaseModel):
    detail: ProviderError
