"""提供 HR 搜索与沟通流程共用的时间判断和回答输出。"""

import json
from collections.abc import AsyncIterator
from pathlib import Path
from time import monotonic

from fastapi import HTTPException
from langchain_core.messages import HumanMessage, SystemMessage
from langgraph.runtime import Runtime
from langgraph.types import StreamWriter

from app.core.guardrails import redact_value
from app.core.model_client import chat_model
from app.modules.assistants.candidate.streaming import _stream_model, guarded_answer
from app.modules.assistants.hr.state import HrAgentState, HrRunContext, remaining_options
from app.modules.assistants.memory import history_context

FORCE_ANSWER_THRESHOLD_SECONDS = 15.0
CHAT_SYSTEM = (Path(__file__).resolve().parents[1] / "prompts" / "hr-system.st").read_text(encoding="utf-8")


def near_deadline(context: HrRunContext) -> bool:
    return context.deadline_at - monotonic() <= FORCE_ANSWER_THRESHOLD_SECONDS


def emit_answer(writer: StreamWriter, stage: str, text: str) -> HrAgentState:
    text = redact_value(text)
    writer({"event": "stage", "stage": stage})
    writer({"event": "chunk", "text": text})
    return {"answer": text}


async def emit_chunks(writer: StreamWriter, chunks: AsyncIterator[str]) -> str:
    parts = []
    async for text in chunks:
        parts.append(text)
    answer = "".join(parts)
    if not answer.strip():
        raise HTTPException(status_code=502, detail="模型未返回有效回复")
    for text in parts:
        writer({"event": "chunk", "text": text})
    return answer


async def force_answer_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    context = runtime.context
    runtime.stream_writer({"event": "stage", "stage": "FINAL_ANSWER"})
    messages = [SystemMessage(content=CHAT_SYSTEM + "\n本轮时间预算即将耗尽，请根据已有资料简要回答，不再检索或发起操作。"),
                HumanMessage(content=state["question"]),
                SystemMessage(content="本轮搜索结果数据：" + json.dumps(state.get("found_candidates", []), ensure_ascii=False))]
    messages[1:1] = history_context(state)
    model = await chat_model(context.request, remaining_options(context))
    _, answer = await _stream_model(model, messages, runtime.stream_writer, context, bind_tools=False,
                                   output_guard=lambda text: guarded_answer(text, state))
    return {"answer": answer, "need_clarification": False, "clarify_question": None, "conversation_draft": None}
