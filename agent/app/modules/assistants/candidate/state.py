from dataclasses import dataclass
from typing import TypedDict

from fastapi import Request

from app.core.generation import GenerationRequest
from app.modules.assistants.java_client import JavaAssistantClient
from app.modules.assistants.schemas import CandidateInput


class Turn(TypedDict):
    question: str
    answer: str


class CandidateAgentState(TypedDict, total=False):
    account_id: int
    question: str
    history: list[Turn]
    preset_skills: list[dict]
    completed_kb_ids: list[int]
    online_resume: dict | None
    latest_resume: dict | None
    intent: str
    need_clarification: bool
    clarify_question: str | None
    slots: dict
    last_recommended_jobs: list[dict]
    found_jobs: list[dict]
    search_relaxed: bool
    interview_draft: dict | None
    answer: str
    cards: list[dict]


@dataclass(frozen=True, slots=True)
class CandidateRunContext:
    """当前请求和基础设施只在本次运行中使用，不写入 Checkpoint。"""

    request: Request
    options: GenerationRequest[CandidateInput]
    java_client: JavaAssistantClient
