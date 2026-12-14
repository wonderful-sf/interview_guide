from typing import Annotated
from uuid import UUID

from pydantic import BaseModel, Field, JsonValue, StringConstraints, model_validator

from app.core.model_client import NonBlank, TimedCall

KnowledgeId = Annotated[str, StringConstraints(pattern=r"^[1-9][0-9]*$")]
SearchKnowledgeId = Annotated[int, Field(gt=0, le=2**63 - 1)]


class SplitRequest(BaseModel):
    kbId: KnowledgeId
    sourceName: str
    sourceFilename: str
    text: NonBlank
    chunkSize: int = Field(gt=0)
    chunkOverlap: int = Field(default=0, ge=0)
    minChunkLengthToEmbed: int = Field(ge=0)
    maxNumChunks: int = Field(gt=0)

    @model_validator(mode="after")
    def validate_overlap(self) -> "SplitRequest":
        if self.chunkOverlap >= self.chunkSize:
            raise ValueError("chunkOverlap must be smaller than chunkSize")
        return self


class VectorChunk(BaseModel):
    id: UUID
    text: NonBlank
    metadata: dict[str, JsonValue]
    score: float | None = None


class VectorChunks(BaseModel):
    chunks: list[VectorChunk]


class VectorBatch(TimedCall):
    kbId: KnowledgeId
    jobId: UUID
    attemptId: NonBlank
    chunks: list[VectorChunk] = Field(min_length=1, max_length=10)


class StoredChunks(BaseModel):
    chunkCount: int


class VectorQuery(TimedCall):
    query: NonBlank
    kbIds: list[SearchKnowledgeId] = Field(min_length=1)
    topK: int = Field(gt=0)
    minScore: float = Field(ge=0, le=1)
    history: list[dict[str, str]] = Field(default_factory=list, max_length=10)
    skipRewrite: bool = False


class DocumentGrade(BaseModel):
    id: UUID
    relevant: bool
    reason: str = ""


class DocumentGrades(BaseModel):
    grades: list[DocumentGrade]
