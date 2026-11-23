from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, field_validator

from app.core.model_client import ModelCallRequest, NonBlank


class ResumeAnalysisRequest(ModelCallRequest):
    resume_text: str = Field(alias="resumeText", min_length=1)
    attempt_id: NonBlank = Field(alias="attemptId")

    @field_validator("resume_text")
    @classmethod
    def validate_resume_text(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Resume text is required")
        return value


class ScoreDetail(BaseModel):
    model_config = ConfigDict(strict=True)

    content_score: int = Field(alias="contentScore", ge=0, le=15)
    structure_score: int = Field(alias="structureScore", ge=0, le=15)
    skill_match_score: int = Field(alias="skillMatchScore", ge=0, le=20)
    expression_score: int = Field(alias="expressionScore", ge=0, le=10)
    project_score: int = Field(alias="projectScore", ge=0, le=40)


class Suggestion(BaseModel):
    model_config = ConfigDict(strict=True)

    category: str
    priority: str
    issue: str
    recommendation: str


class ResumeAnalysisResult(BaseModel):
    model_config = ConfigDict(strict=True)

    overall_score: int = Field(alias="overallScore", ge=0, le=100)
    score_detail: ScoreDetail = Field(alias="scoreDetail")
    summary: NonBlank
    strengths: list[str]
    suggestions: list[Suggestion]
