from enum import StrEnum
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from pydantic.alias_generators import to_camel

from app.core.model_client import NonBlank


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


class Intent(StrEnum):
    GENERAL_CHAT = "GENERAL_CHAT"
    JOB_SEARCH = "JOB_SEARCH"
    MOCK_INTERVIEW = "MOCK_INTERVIEW"
    KNOWLEDGE_QA = "KNOWLEDGE_QA"


class RouteSlots(BaseModel):
    query: str | None = None
    city: str | None = None
    skill_tag: str | None = None
    employment_type: Literal["FULL_TIME", "INTERNSHIP"] | None = None
    target_job_id: int | None = Field(default=None, gt=0)
    skill_id: str | None = None
    jd_text: str | None = None
    difficulty: Literal["junior", "mid", "senior"] | None = None
    question_count: int | None = Field(default=None, ge=3, le=12)
    use_resume: bool | None = None


class RouteDecision(BaseModel):
    intent: Intent = Intent.GENERAL_CHAT
    need_clarification: bool = False
    clarify_question: NonBlank | None = Field(default=None, max_length=500)
    slots: RouteSlots = Field(default_factory=RouteSlots)


class ResumeFile(WireModel):
    id: int
    filename: str


class PresetSkill(WireModel):
    id: str
    name: str
    description: str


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


class JobDetail(JobSummary):
    description: str
    experience_level: str
    education_level: str
    hr_nickname: str


class MockInterviewRequest(WireModel):
    account_id: AccountId
    skill_id: str | None = None
    target_job_id: int | None = None
    jd_text: str | None = None
    difficulty: Literal["junior", "mid", "senior"] = "mid"
    question_count: int = Field(default=6, ge=3, le=12)
    use_resume: bool = False
    request_id: str | None = None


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


class KnowledgeSourcesCard(WireModel):
    type: Literal["KNOWLEDGE_SOURCES"] = "KNOWLEDGE_SOURCES"
    url: Literal["/knowledgebase/chat"] = "/knowledgebase/chat"
    sources: list[KnowledgeSource]
