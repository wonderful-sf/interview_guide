from typing import Literal

from pydantic import BaseModel, Field

from app.core.model_client import NonBlank


class HistoryMessage(BaseModel):
    role: Literal["user", "assistant"]
    content: str


class AnswerInput(BaseModel):
    context: NonBlank
    question: NonBlank
    history: list[HistoryMessage] = Field(default_factory=list)


class RewriteInput(BaseModel):
    question: NonBlank
    history: str


class TextResult(BaseModel):
    text: str


class QuestionBankInput(BaseModel):
    knowledgeBaseName: str
    difficulty: str
    questionCount: int
    followUpCount: int
    categoryLimit: int
    existingCategories: str
    existingQuestions: str
    context: NonBlank


class FollowUp(BaseModel):
    question: str | None = None
    referenceAnswer: str | None = None
    keyPoints: list[str | None] | None = None
    scoringRubric: str | None = None


class BankQuestion(FollowUp):
    type: str | None = None
    category: str | None = None
    topicSummary: str | None = None
    followUps: list[FollowUp | None] | None = None


class GeneratedQuestions(BaseModel):
    questions: list[BankQuestion | None]
