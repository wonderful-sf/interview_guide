import json
from asyncio import Lock
from collections.abc import AsyncGenerator
from contextlib import aclosing
from pathlib import Path
from typing import Literal

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import Response, StreamingResponse
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from langgraph.types import Command
from pydantic import BaseModel, Field

from app.common.error_logging import log, request_state
from app.core.generation import GenerationRequest, complete_text
from app.core.model_client import NonBlank
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.checkpoints import delete_thread
from app.modules.assistants.schemas import CandidateDone, CandidateInput, CandidateResumeInput, HistoryTurn, ThreadId

router = APIRouter(prefix="/internal/v1/ai")
DONE_SCHEMA = CandidateDone.model_json_schema(mode="serialization", by_alias=True)
DONE_SCHEMA["properties"]["cards"]["items"] = DONE_SCHEMA.pop("$defs")["AssistantCard"]
STREAM_RESPONSES = {
    200: {"content": {"text/event-stream": {"schema": {"type": "string"}}}, "x-done-payload-schema": DONE_SCHEMA},
    503: {"description": "助手会话存储未配置"},
}

PROMPT_DIR = Path(__file__).with_name("prompts")
PROMPTS = {
    role: (PROMPT_DIR / f"{role.lower()}-system.st").read_text(encoding="utf-8")
    for role in ("CANDIDATE", "HR")
}


class AssistantInput(BaseModel):
    role: Literal["CANDIDATE", "HR"]
    question: NonBlank = Field(max_length=4000)
    history: list[HistoryTurn] = Field(max_length=5)


class AssistantReply(BaseModel):
    text: str


@router.post("/assistant-reply")
async def reply(options: GenerationRequest[AssistantInput], request: Request) -> AssistantReply:
    context = options.input
    messages = [SystemMessage(content=PROMPTS[context.role])]
    for turn in context.history:
        messages.extend([HumanMessage(content=turn.question), AIMessage(content=turn.answer)])
    messages.append(HumanMessage(content=context.question))

    answer = (await complete_text(request, options, messages)).strip()
    if not answer:
        raise HTTPException(status_code=502, detail="模型未返回有效回复")
    return AssistantReply(text=answer)


@router.post("/assistant/candidate/stream", response_class=StreamingResponse, responses=STREAM_RESPONSES)
async def candidate_stream(options: GenerationRequest[CandidateInput], request: Request) -> StreamingResponse:
    return candidate_response(request, options)


@router.post("/assistant/candidate/resume", response_class=StreamingResponse, responses=STREAM_RESPONSES)
async def candidate_resume(options: CandidateResumeInput, request: Request) -> StreamingResponse:
    return candidate_response(request, options)


def candidate_response(request: Request, options: GenerationRequest[CandidateInput] | CandidateResumeInput) -> StreamingResponse:
    if request.app.state.candidate_graph is None:
        raise HTTPException(status_code=503, detail="助手会话存储未配置")
    return StreamingResponse(
        stream_candidate_turn(request, options), media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


async def stream_candidate_turn(
    request: Request, options: GenerationRequest[CandidateInput] | CandidateResumeInput,
) -> AsyncGenerator[str, None]:
    context_token = request_state.set(request.state)
    try:
        resuming = isinstance(options, CandidateResumeInput)
        if not resuming:
            yield sse("stage", {"stage": "ROUTING"})
        turn = options if resuming else options.input
        lock = request.app.state.candidate_thread_locks.setdefault(turn.thread_id, Lock())
        async with lock, aclosing(candidate_events(request, options, turn)) as events:
            async for event in events:
                yield event
    except Exception as error:
        log.exception("Candidate assistant stream failed: requestId=%s", request.state.request_id)
        status = error.status_code if isinstance(error, HTTPException) else 500
        message = {
            403: "无法访问该助手会话",
            409: "知识库配置有更新，请重试",
            502: "助手暂时无法生成回复，请重试",
            504: "助手请求超时，请重试",
        }.get(status, "助手执行失败，请重试")
        yield sse("error", {"code": status, "message": message})
    finally:
        request_state.reset(context_token)


async def candidate_events(
    request: Request, options: GenerationRequest[CandidateInput] | CandidateResumeInput,
    turn: CandidateInput | CandidateResumeInput,
) -> AsyncGenerator[str, None]:
    graph = request.app.state.candidate_graph
    config = {"configurable": {"thread_id": turn.thread_id}}
    snapshot = await graph.aget_state(config)
    state: CandidateAgentState = snapshot.values
    if state.get("account_id") not in (None, turn.account_id):
        raise HTTPException(status_code=403, detail="无法访问该助手会话")

    creating = snapshot.next == ("create_interview",)
    if isinstance(turn, CandidateResumeInput):
        if snapshot.interrupts:
            decision = turn.model_dump(include={"decision", "difficulty", "question_count"},
                                       by_alias=True, exclude_none=True)
            graph_input = Command(resume=decision)
        elif creating and turn.decision == "confirm":
            # 创建节点失败时重试已确认的参数和 requestId。
            graph_input = None
        elif creating:
            config = await graph.aupdate_state(config, {"interview_draft": None}, as_node="confirm_interview")
            graph_input = None
        else:
            yield sse("error", {"code": 409, "message": "当前没有待确认的模拟面试。"})
            return
    else:
        if snapshot.interrupts:
            yield sse("interrupt", snapshot.interrupts[0].value)
            return
        if creating:
            yield sse("error", {"code": 409, "message": "请继续创建已确认的模拟面试。"})
            return
        graph_input = {
            "account_id": turn.account_id, "question": turn.question,
            "history": state.get("history", [item.model_dump() for item in turn.history]),
            "found_jobs": [], "search_relaxed": False, "interview_draft": None, "answer": "", "cards": [],
        }

    runtime = CandidateRunContext(request, options, request.app.state.java_assistant_client)
    pending = None
    async with aclosing(graph.astream(
        graph_input, config, context=runtime, stream_mode=["custom", "values", "updates"], durability="sync",
    )) as events:
        async for mode, data in events:
            if mode == "custom":
                yield sse(data["event"], {key: value for key, value in data.items() if key != "event"})
            elif mode == "values":
                state = data
            elif "__interrupt__" in data:
                pending = data["__interrupt__"][0].value
    if pending is not None:
        yield sse("interrupt", pending)
        return
    result = CandidateDone(
        answer=state["answer"], intent=state["intent"], cards=state["cards"],
        need_clarification=state["need_clarification"], clarify_question=state["clarify_question"],
    )
    payload = result.model_dump(by_alias=True, exclude={"cards"})
    payload["cards"] = [card.model_dump(by_alias=True, exclude_none=True) for card in result.cards]
    yield sse("done", payload)


def sse(event: str, payload: dict) -> str:
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.delete("/assistant/threads/{thread_id}", status_code=204, responses={
    503: {"description": "助手会话存储未配置"},
})
async def delete_assistant_thread(thread_id: ThreadId, request: Request) -> Response:
    saver = request.app.state.checkpointer
    if saver is None:
        raise HTTPException(status_code=503, detail="助手会话存储未配置")
    lock = request.app.state.candidate_thread_locks.setdefault(thread_id, Lock())
    async with lock:
        await delete_thread(saver, thread_id)
    return Response(status_code=204)
