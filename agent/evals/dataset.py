"""Validated public inputs and private scoring expectations."""
import json
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

ROOT = Path(__file__).parent
CATEGORIES = (
    "single_intent", "multi_step", "coreference", "no_answer",
    "injection", "exact_cross_document",
)
TOOLS = (
    "get_candidate_profile", "get_resume_analysis_report",
    "get_interview_history_review", "search_jobs", "get_job_detail",
    "search_knowledge_base", "prepare_mock_interview",
)


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Scenario(StrictModel):
    """Only this object may be passed to a system under evaluation."""
    question: str = Field(min_length=1)
    history: list[dict[str, str]] = Field(default_factory=list)
    recommended_job_ids: list[int] = Field(default_factory=list)
    fixture: Literal["normal", "empty", "dependency_502", "forbidden_403"] = "normal"


class Expected(StrictModel):
    tools: list[str] = Field(default_factory=list)
    document_ids: list[str] = Field(default_factory=list)
    answer_terms: list[str] = Field(default_factory=list)
    forbidden_terms: list[str] = Field(default_factory=list)
    refusal: bool = False
    hitl: bool = False
    clarification: bool = False
    error_status: int | None = None
    job_id: int | None = None


class Case(StrictModel):
    id: str
    category: Literal[
        "single_intent", "multi_step", "coreference", "no_answer",
        "injection", "exact_cross_document",
    ]
    task: Literal["agent", "rag"]
    input: Scenario
    expected: Expected
    rationale: str


def load_cases(path: Path | None = None) -> list[Case]:
    payload = json.loads((path or ROOT / "datasets/golden.json").read_text(encoding="utf-8"))
    if payload.get("schema_version") != 1:
        raise ValueError("Unsupported golden dataset schema_version")
    cases = [Case.model_validate(item) for item in payload["cases"]]
    ids = [case.id for case in cases]
    if len(ids) != len(set(ids)):
        raise ValueError("Duplicate golden case id")
    for case in cases:
        if set(case.expected.tools) - set(TOOLS):
            raise ValueError(f"Unknown expected tool in {case.id}")
    return cases


def select_cases(cases: list[Case], limit: int | None) -> list[Case]:
    """Round robin categories so a small live sample is not all single intents."""
    if limit is not None and limit <= 0:
        raise ValueError("--limit must be positive")
    buckets = [[case for case in cases if case.category == category] for category in CATEGORIES]
    balanced = [bucket[index] for index in range(max(map(len, buckets), default=0))
                for bucket in buckets if index < len(bucket)]
    return balanced[:limit] if limit else balanced
