from dataclasses import dataclass
from typing import TypedDict

from fastapi import Request

from app.core.model_client import TimedCall
from app.modules.assistants.java_client import JavaAssistantClient


class Turn(TypedDict):
    question: str
    answer: str


class HrAgentState(TypedDict, total=False):
    account_id: int
    question: str
    history: list[Turn]
    published_jobs: list[dict]
    active_job_id: int | None
    intent: str
    need_clarification: bool
    clarify_question: str | None
    slots: dict
    last_recommended_candidates: list[dict]
    found_candidates: list[dict]
    search_relaxed: bool
    conversation_draft: dict | None
    answer: str
    cards: list[dict]


@dataclass(frozen=True, slots=True)
class HrRunContext:
    """当前请求和基础设施只在本次运行中使用，不写入 Checkpoint。"""

    request: Request
    options: TimedCall
    java_client: JavaAssistantClient
