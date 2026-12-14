from dataclasses import dataclass
from typing import Annotated, TypedDict

from fastapi import Request
from langchain_core.messages import AnyMessage
from langgraph.graph.message import add_messages

from app.core.model_client import TimedCall
from app.modules.assistants.java_client import JavaAssistantClient


class Turn(TypedDict):
    question: str
    answer: str


class CandidateAgentState(TypedDict, total=False):
    account_id: int
    question: str
    history: list[Turn]
    preset_skills: list[dict]
    completed_kb_ids: list[int]
    has_online_resume: bool
    latest_resume: dict | None
    intent: str
    need_clarification: bool
    clarify_question: str | None
    last_recommended_jobs: list[dict]
    found_jobs: list[dict]
    kb_sources: list[dict]
    used_tools: list[str]
    tool_steps: int
    tool_call_signatures: list[str]
    tool_observations: list[dict]
    turn_messages: Annotated[list[AnyMessage], add_messages]
    interview_draft: dict | None
    confirm_decision: str
    created_interview: dict | None
    answer: str
    cards: list[dict]


@dataclass(frozen=True, slots=True)
class CandidateRunContext:
    """当前请求和基础设施只在本次运行中使用，不写入 Checkpoint。"""

    request: Request
    options: TimedCall
    java_client: JavaAssistantClient
