"""处理 HR 助手入口、意图路由、回答与轮次保存。"""
import json
from collections.abc import AsyncIterator
from pathlib import Path
from time import monotonic

from fastapi import HTTPException
from langchain_core.exceptions import OutputParserException
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from langgraph.runtime import Runtime
from langgraph.types import StreamWriter, interrupt

from app.core.generation import stream_text, structured_result
from app.core.model_client import chat_model
from app.modules.assistants.candidate.streaming import _stream_model, guarded_answer
from app.core.guardrails import redact_value
from app.modules.assistants.memory import compress_turns, history_context
from app.modules.assistants.hr.flow_support import near_deadline, emit_answer, emit_chunks, force_answer_node
from app.modules.assistants.hr.state import HrAgentState, HrRunContext, remaining_options, remaining_seconds
from app.modules.assistants.schemas import HrIntent, HrRouteDecision

PROMPTS = Path(__file__).resolve().parents[1] / "prompts"
ROUTE_SYSTEM = (PROMPTS / "hr-route-system.st").read_text(encoding="utf-8")
ROUTE_USER = (PROMPTS / "hr-route-user.st").read_text(encoding="utf-8")
CHAT_SYSTEM = (PROMPTS / "hr-system.st").read_text(encoding="utf-8")


async def load_hr_context_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    context = runtime.context
    hr_context = await context.java_client.get_hr_context(
        state["account_id"], request_id=context.request.state.request_id,
        timeout=remaining_seconds(context, cap=5),
    )
    return redact_value({"published_jobs": [job.model_dump() for job in hr_context.published_jobs]})


async def intent_router(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    context = runtime.context
    if near_deadline(context):
        return {"force_answer": True, "intent": HrIntent.GENERAL_CHAT.value,
                "need_clarification": False, "clarify_question": None, "slots": {}}
    user = ROUTE_USER.format(
        question=state["question"],
        published_jobs=json.dumps(state["published_jobs"], ensure_ascii=False),
        last_candidates=json.dumps(state.get("last_recommended_candidates", []), ensure_ascii=False),
        history=json.dumps({"history": state.get("history", []),
            "summary": state.get("conversation_summary", ""),
            "memories": state.get("recalled_memories", [])}, ensure_ascii=False),
    )
    try:
        decision = await structured_result(context.request, remaining_options(context), ROUTE_SYSTEM, user, HrRouteDecision, tier="fast")
    except HTTPException as error:
        if not isinstance(error.__cause__, OutputParserException):
            raise
        decision = HrRouteDecision()
    return {
        "intent": decision.intent.value,
        "need_clarification": decision.need_clarification,
        "clarify_question": decision.clarify_question if decision.need_clarification else None,
        "slots": decision.slots.model_dump(exclude_none=True),
        "force_answer": near_deadline(context),
    }


async def clarify_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    question = guarded_answer(state["clarify_question"] or "你可以补充一下希望我帮你完成什么吗？", state)
    return {**emit_answer(runtime.stream_writer, "CLARIFY", question), "clarify_question": question}


async def general_chat_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    from app.modules.assistants.hr.search_flow import jobs_summary
    context = runtime.context
    runtime.stream_writer({"event": "stage", "stage": HrIntent.GENERAL_CHAT.value})
    messages = [SystemMessage(content=f"{CHAT_SYSTEM}\nHR 当前在招岗位：\n{jobs_summary(state['published_jobs'])}")]
    messages.extend(history_context(state))
    messages.append(HumanMessage(content=state["question"]))
    options = remaining_options(context)
    model = await chat_model(context.request, options)
    _, answer = await _stream_model(model, messages, runtime.stream_writer, context, bind_tools=False,
                                   output_guard=lambda text: guarded_answer(text, state))
    return {"answer": answer}


async def save_turn_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    history = [*state.get("history", []), {"question": state["question"], "answer": state["answer"]}]
    return {**await compress_turns(runtime.context.request, remaining_options(runtime.context), history,
                                  state.get("conversation_summary", "")),
            "answer": guarded_answer(state["answer"], state),
            "cards": state.get("cards", [])}
