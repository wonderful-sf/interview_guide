from typing import Literal

from pydantic import BaseModel, Field

from app.core.model_client import NonBlank


class JdInput(BaseModel):
    job_description: NonBlank = Field(alias="jobDescription")
    references: str


class InterviewCategory(BaseModel):
    key: str | None = None
    label: str | None = None
    priority: str | None = None
    ref: str | None = None
    shared: bool | None = None


class JdCategories(BaseModel):
    categories: list[InterviewCategory | None]


class QuestionInput(BaseModel):
    source: Literal["resume", "skill"]
    questionCount: int = Field(gt=0, strict=True)
    followUpCount: int = Field(ge=0, le=2, strict=True)
    skillName: str
    skillDescription: str
    difficultyDescription: str
    historicalSection: str
    persona: str
    resumeText: str = ""
    allocationTable: str = ""
    referenceSection: str = ""
    jdSection: str = ""


class Question(BaseModel):
    question: str | None = None
    type: str | None = None
    category: str | None = None
    topicSummary: str | None = None
    followUps: list[str | None] | None = None


class InterviewQuestions(BaseModel):
    questions: list[Question | None]


class EvaluationInput(BaseModel):
    resumeText: str
    qaRecords: NonBlank
    referenceContext: str


class EvaluationSummary(BaseModel):
    overallFeedback: NonBlank
    strengths: list[NonBlank]
    improvements: list[NonBlank]


class QuestionEvaluation(BaseModel):
    questionIndex: int = Field(ge=0, strict=True)
    score: int = Field(ge=0, le=100, strict=True)
    feedback: NonBlank
    referenceAnswer: NonBlank
    keyPoints: list[NonBlank]


class InterviewEvaluation(EvaluationSummary):
    questionEvaluations: list[QuestionEvaluation]


class SummaryInput(BaseModel):
    evaluation: NonBlank
