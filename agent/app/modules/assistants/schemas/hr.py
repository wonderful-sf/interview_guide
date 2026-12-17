"""定义 HR 助手专属的输入、路由与结果模型。"""

from datetime import datetime
from enum import StrEnum
from typing import Annotated, Literal

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, StringConstraints, field_validator
from pydantic.alias_generators import to_camel

from app.core.model_client import NonBlank, TimedCall
from .common import (AccountId, AssistantCard, HistoryTurn, JobSummary, OptionalText, ThreadId, WireModel)
class HrIntent(StrEnum):
    GENERAL_CHAT = "GENERAL_CHAT"
    CANDIDATE_SEARCH = "CANDIDATE_SEARCH"
    START_CONVERSATION = "START_CONVERSATION"


class HrInput(WireModel):
    thread_id: ThreadId
    account_id: AccountId
    question: NonBlank = Field(max_length=4000)
    history: list[HistoryTurn] = Field(default_factory=list, max_length=5)


class HrResumeInput(TimedCall, WireModel):
    timeout_ms: int = Field(default=120_000, alias="timeoutMs", gt=0, strict=True)
    thread_id: ThreadId
    account_id: AccountId
    decision: Literal["confirm", "cancel"]
    job_id: int | None = Field(default=None, gt=0)
    greeting: OptionalText = Field(default=None, max_length=500)


class HrRouteSlots(BaseModel):
    query: OptionalText = None
    skill_tags: list[NonBlank] = Field(default_factory=list, max_length=10)
    job_id: int | None = Field(default=None, gt=0)
    candidate_id: int | None = Field(default=None, gt=0)
    exclude_communicated: bool | None = None
    greeting_hint: OptionalText = Field(default=None, max_length=200)

    @field_validator("skill_tags", mode="before")
    @classmethod
    def drop_blank_tags(cls, value: object) -> object:
        if value is None:
            return []
        if isinstance(value, list):
            return [item for item in value if isinstance(item, str) and item.strip()]
        return value


class HrRouteDecision(BaseModel):
    intent: HrIntent = HrIntent.GENERAL_CHAT
    need_clarification: bool = False
    clarify_question: OptionalText = Field(default=None, max_length=500)
    slots: HrRouteSlots = Field(default_factory=HrRouteSlots)


class HrContext(WireModel):
    published_jobs: list[JobSummary]


class CandidateSummary(WireModel):
    """HR 助手可见的脱敏候选人摘要，不含手机号和微信号。"""

    candidate_account_id: int
    display_name: str
    gender: str | None = None
    age: int | None = None
    job_intentions: list[str] = Field(default_factory=list)
    skill_tags: list[str] = Field(default_factory=list)
    work_experiences: list[dict] = Field(default_factory=list)
    project_experiences: list[dict] = Field(default_factory=list)
    education_experiences: list[dict] = Field(default_factory=list)
    communicated: bool = False
    communicated_job_ids: list[int] = Field(default_factory=list)
    existing_conversation_id: int | None = None
    existing_conversation_status: str | None = None


class CandidateMatch(BaseModel):
    """真实模型偶尔会多给或留空字段，这里只做轻量清洗，避免整轮 502。"""

    candidate_id: int
    reason: NonBlank = Field(max_length=300)
    matched_skills: list[NonBlank] = Field(default_factory=list)
    verify_questions: list[NonBlank] = Field(default_factory=list)

    @field_validator("matched_skills", "verify_questions", mode="before")
    @classmethod
    def drop_blank_items(cls, value: object) -> object:
        if value is None:
            return []
        if isinstance(value, list):
            return [item for item in value if isinstance(item, str) and item.strip()]
        return value

    @field_validator("matched_skills")
    @classmethod
    def cap_matched_skills(cls, value: list[str]) -> list[str]:
        return value[:8]

    @field_validator("verify_questions")
    @classmethod
    def cap_verify_questions(cls, value: list[str]) -> list[str]:
        return value[:3]


class CandidateMatches(BaseModel):
    recommendations: list[CandidateMatch] = Field(max_length=10)


class GreetingDraft(BaseModel):
    greeting: NonBlank = Field(max_length=500)


class HrConversationRequest(WireModel):
    hr_account_id: AccountId
    candidate_id: AccountId
    job_id: AccountId
    greeting: OptionalText = Field(default=None, max_length=500)


class HrConversationResult(WireModel):
    conversation_id: int
    reused: bool
    status: str
    candidate_name: str
    job_title: str


class HrDone(WireModel):
    answer: str
    intent: HrIntent
    cards: list[AssistantCard]
    need_clarification: bool
    clarify_question: str | None
