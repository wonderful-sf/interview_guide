"""定义助手协议共用的基础模型。"""

from datetime import datetime
from enum import StrEnum
from typing import Annotated, Literal

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, StringConstraints, field_validator
from pydantic.alias_generators import to_camel

from app.core.model_client import NonBlank, TimedCall
class WireModel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, hide_input_in_errors=True)


class HistoryTurn(BaseModel):
    question: NonBlank = Field(max_length=4000)
    answer: NonBlank


ThreadId = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")]


AccountId = Annotated[int, Field(gt=0, le=2**63 - 1)]


OptionalText = Annotated[NonBlank | None, BeforeValidator(
    lambda value: None if isinstance(value, str) and not value.strip() else value
)]


class JobSummary(WireModel):
    id: int
    title: str
    city: str
    employment_type: Literal["FULL_TIME", "INTERNSHIP"]
    salary_negotiable: bool
    salary_min: float | None = None
    salary_max: float | None = None
    skill_tags: list[str]
    description: str
    experience_level: str
    education_level: str
    communicated: bool = False
    conversation_id: int | None = None


class KnowledgeSource(WireModel):
    ref: str
    chunk_id: str
    kb_id: int | None = None
    name: str
    filename: str | None = None
    excerpt: str


class AssistantCard(WireModel):
    type: Literal["JOB_RECOMMENDATION", "MOCK_INTERVIEW", "KNOWLEDGE_SOURCES",
                  "CANDIDATE_RECOMMENDATION", "CONVERSATION"]
    title: str
    subtitle: str | None = None
    summary: str
    url: str
    action_label: str
    meta: dict
