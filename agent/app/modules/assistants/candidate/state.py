from dataclasses import dataclass
from time import monotonic
from typing import Annotated, TypedDict

from fastapi import HTTPException, Request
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
    conversation_summary: str
    recalled_memories: list[dict]
    memory_allowed: bool
    preset_skills: list[dict]
    completed_kb_ids: list[int]
    has_online_resume: bool
    latest_resume: dict | None
    intent: str
    need_clarification: bool
    clarify_question: str | None
    last_recommended_jobs: list[dict]
    found_jobs: list[dict]
    viewed_job_ids: list[int]
    report_resume_ids: list[int]
    kb_sources: list[dict]
    used_tools: list[str]
    tool_steps: int
    tool_call_signatures: list[str]
    tool_observations: list[dict]
    force_answer: bool
    turn_messages: Annotated[list[AnyMessage], add_messages]
    interview_draft: dict | None
    created_interview: dict | None
    answer: str
    cards: list[dict]


@dataclass(frozen=True, slots=True)
class CandidateRunContext:
    """当前请求和基础设施只在本次运行中使用，不写入 Checkpoint。"""

    request: Request
    options: TimedCall
    java_client: JavaAssistantClient
    deadline_at: float


def remaining_seconds(context: CandidateRunContext, *, cap: float | None = None) -> float:
    """返回当前回合剩余秒数；预算耗尽时以 504 结束本轮。"""
    remaining = context.deadline_at - monotonic()
    if remaining <= 0:
        raise HTTPException(status_code=504, detail="助手请求超时")
    return min(remaining, cap) if cap is not None else remaining


def remaining_options(context: CandidateRunContext) -> TimedCall:
    """创建使用本轮剩余预算的模型调用参数。"""
    return context.options.model_copy(update={
        "timeout_ms": max(1, int(remaining_seconds(context) * 1000)),
    })
