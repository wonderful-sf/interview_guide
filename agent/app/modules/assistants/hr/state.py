from dataclasses import dataclass
from time import monotonic
from typing import TypedDict

from fastapi import HTTPException, Request

from app.core.model_client import TimedCall
from app.modules.assistants.java_client import JavaAssistantClient


class Turn(TypedDict):
    question: str
    answer: str


class HrAgentState(TypedDict, total=False):
    account_id: int
    question: str
    history: list[Turn]
    conversation_summary: str
    recalled_memories: list[dict]
    memory_allowed: bool
    published_jobs: list[dict]
    active_job_id: int | None
    intent: str
    need_clarification: bool
    clarify_question: str | None
    slots: dict
    last_recommended_candidates: list[dict]
    found_candidates: list[dict]
    search_job: dict | None
    search_relaxed: bool
    force_answer: bool
    conversation_draft: dict | None
    answer: str
    cards: list[dict]


@dataclass(frozen=True, slots=True)
class HrRunContext:
    """当前请求和基础设施只在本次运行中使用，不写入 Checkpoint。"""

    request: Request
    options: TimedCall
    java_client: JavaAssistantClient
    deadline_at: float


def remaining_seconds(context: HrRunContext, *, cap: float | None = None) -> float:
    """返回当前回合剩余秒数；预算耗尽时以 504 结束本轮。"""
    remaining = context.deadline_at - monotonic()
    if remaining <= 0:
        raise HTTPException(status_code=504, detail="助手请求超时")
    return min(remaining, cap) if cap is not None else remaining


def remaining_options(context: HrRunContext) -> TimedCall:
    """创建使用本轮剩余预算的模型调用参数。"""
    return context.options.model_copy(update={
        "timeout_ms": max(1, int(remaining_seconds(context) * 1000)),
    })
