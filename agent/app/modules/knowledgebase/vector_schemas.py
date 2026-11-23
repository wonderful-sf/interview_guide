from typing import Annotated
from uuid import UUID

from pydantic import BaseModel, Field, JsonValue, StringConstraints

from app.core.model_client import EmbeddingCall, NonBlank

KnowledgeId = Annotated[str, StringConstraints(pattern=r"^[1-9][0-9]*$")]


class SplitRequest(BaseModel):
    kbId: KnowledgeId
    sourceName: str
    sourceFilename: str
    text: NonBlank
    chunkSize: int = Field(gt=0)
    minChunkSizeChars: int = Field(gt=0)
    minChunkLengthToEmbed: int = Field(ge=0)
    maxNumChunks: int = Field(gt=0)
    keepSeparator: bool
    punctuationMarks: list[str] = Field(min_length=1)
    strategyVersion: NonBlank


class VectorChunk(BaseModel):
    id: UUID
    text: NonBlank
    metadata: dict[str, JsonValue]
    score: float | None = None


class VectorChunks(BaseModel):
    chunks: list[VectorChunk]


class VectorBatch(EmbeddingCall):
    kbId: KnowledgeId
    jobId: UUID
    attemptId: NonBlank
    chunks: list[VectorChunk] = Field(min_length=1, max_length=10)


class StoredChunks(BaseModel):
    chunkCount: int


class VectorQuery(EmbeddingCall):
    query: NonBlank
    kbIds: list[KnowledgeId] = Field(min_length=1)
    topK: int = Field(gt=0)
    minScore: float = Field(ge=0, le=1)
