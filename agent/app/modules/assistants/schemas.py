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


class CandidateInput(WireModel):
    thread_id: ThreadId
    account_id: AccountId
    question: NonBlank = Field(max_length=4000)
    history: list[HistoryTurn] = Field(default_factory=list, max_length=5)


Difficulty = Literal["junior", "mid", "senior"]
OptionalText = Annotated[NonBlank | None, BeforeValidator(
    lambda value: None if isinstance(value, str) and not value.strip() else value
)]


class CandidateResumeInput(TimedCall, WireModel):
    timeout_ms: int = Field(default=120_000, alias="timeoutMs", gt=0, strict=True)
    thread_id: ThreadId
    account_id: AccountId
    decision: Literal["confirm", "cancel"]
    difficulty: Difficulty | None = None
    question_count: int | None = Field(default=None, ge=3, le=12)


class Intent(StrEnum):
    GENERAL_CHAT = "GENERAL_CHAT"
    JOB_SEARCH = "JOB_SEARCH"
    MOCK_INTERVIEW = "MOCK_INTERVIEW"
    KNOWLEDGE_QA = "KNOWLEDGE_QA"


class RouteSlots(BaseModel):
    query: OptionalText = None
    city: OptionalText = None
    skill_tag: OptionalText = None
    employment_type: Literal["FULL_TIME", "INTERNSHIP"] | None = None
    target_job_id: int | None = Field(default=None, gt=0)
    skill_id: OptionalText = None
    jd_text: OptionalText = None
    difficulty: Difficulty | None = None
    question_count: int | None = Field(default=None, gt=0)
    use_resume: bool | None = None

    @field_validator("question_count")
    @classmethod
    def clamp_question_count(cls, value: int | None) -> int | None:
        return min(12, max(3, value)) if value is not None else None


class RouteDecision(BaseModel):
    intent: Intent = Intent.GENERAL_CHAT
    need_clarification: bool = False
    clarify_question: OptionalText = Field(default=None, max_length=500)
    slots: RouteSlots = Field(default_factory=RouteSlots)


class ResumeFile(WireModel):
    id: int
    filename: str


class PresetSkill(WireModel):
    id: str
    name: str
    description: str | None


class OnlineResume(WireModel):
    job_intentions: list[str]
    skill_tags: list[str]
    work_experiences: list[dict]
    project_experiences: list[dict]
    education_experiences: list[dict]


class ProfileContext(WireModel):
    online_resume: OnlineResume | None = None
    latest_uploaded_resume: ResumeFile | None = None
    preset_skills: list[PresetSkill] = Field(default_factory=list)
    completed_kb_ids: list[int] = Field(default_factory=list)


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


class JobDetail(JobSummary):
    hr_nickname: str


class JobMatch(BaseModel):
    job_id: int
    reason: NonBlank = Field(max_length=180)
    missing_skills: list[NonBlank] = Field(default_factory=list, max_length=8)


class JobMatches(BaseModel):
    recommendations: list[JobMatch] = Field(max_length=10)


class ResumeSelection(WireModel):
    file_id: int | None = None


class MockInterviewRequest(WireModel):
    account_id: AccountId
    skill_id: str | None = None
    target_job_id: int | None = None
    jd_text: str | None = None
    difficulty: Difficulty = "mid"
    question_count: int = Field(default=6, ge=3, le=12)
    use_resume: bool = False
    request_id: str | None = None
    resume_selection: ResumeSelection | None = None


class MockInterviewResult(WireModel):
    session_id: str
    skill_name: str
    difficulty: str
    total_questions: int
    resume_label: str | None = None


class KnowledgeSource(WireModel):
    ref: str
    chunk_id: str
    kb_id: int | None = None
    name: str
    filename: str | None = None
    excerpt: str


class AssistantCard(WireModel):
    type: Literal["JOB_RECOMMENDATION", "MOCK_INTERVIEW", "KNOWLEDGE_SOURCES"]
    title: str
    subtitle: str | None = None
    summary: str
    url: str
    action_label: str
    meta: dict


class CandidateDone(WireModel):
    answer: str
    intent: Intent
    cards: list[AssistantCard]
    need_clarification: bool
    clarify_question: str | None
