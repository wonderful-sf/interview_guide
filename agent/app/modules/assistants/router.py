import json
from collections.abc import AsyncGenerator
from contextlib import aclosing
from pathlib import Path
from typing import Literal

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import Response, StreamingResponse
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from pydantic import BaseModel, Field

from app.common.error_logging import log, request_state
from app.core.generation import GenerationRequest, complete_text
from app.core.model_client import NonBlank
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.checkpoints import delete_thread
from app.modules.assistants.schemas import CandidateInput, HistoryTurn, ThreadId

router = APIRouter(prefix="/internal/v1/ai")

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


@router.post("/assistant/candidate/stream", response_class=StreamingResponse, responses={
    200: {"content": {"text/event-stream": {"schema": {"type": "string"}}}},
    503: {"description": "助手会话存储未配置"},
})
async def candidate_stream(options: GenerationRequest[CandidateInput], request: Request) -> StreamingResponse:
    if request.app.state.candidate_graph is None:
        raise HTTPException(status_code=503, detail="助手会话存储未配置")
    return StreamingResponse(
        stream_candidate_turn(request, options), media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


async def stream_candidate_turn(
    request: Request, options: GenerationRequest[CandidateInput],
) -> AsyncGenerator[str, None]:
    context_token = request_state.set(request.state)
    try:
        yield sse("stage", {"stage": "ROUTING"})
        graph = request.app.state.candidate_graph
        turn = options.input
        config = {"configurable": {"thread_id": turn.thread_id}}
        previous = (await graph.aget_state(config)).values
        if previous.get("account_id") not in (None, turn.account_id):
            raise HTTPException(status_code=403, detail="无法访问该助手会话")
        state: CandidateAgentState = {
            "account_id": turn.account_id,
            "question": turn.question,
            "history": previous["history"] if "history" in previous else [item.model_dump() for item in turn.history],
            "last_recommended_jobs": previous.get("last_recommended_jobs", []),
            "interview_draft": previous.get("interview_draft"),
            "found_jobs": [],
            "search_relaxed": False,
            "answer": "",
            "cards": [],
        }
        runtime = CandidateRunContext(request, options, request.app.state.java_assistant_client)
        async with aclosing(graph.astream(state, config, context=runtime, stream_mode=["custom", "values"])) as events:
            async for mode, data in events:
                if mode == "custom":
                    event = data["event"]
                    yield sse(event, {key: value for key, value in data.items() if key != "event"})
                elif mode == "values":
                    state = data
        yield sse("done", {
            "answer": state["answer"], "intent": state["intent"], "cards": state["cards"],
            "needClarification": state["need_clarification"], "clarifyQuestion": state["clarify_question"],
        })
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


def sse(event: str, payload: dict) -> str:
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.delete("/assistant/threads/{thread_id}", status_code=204, responses={
    503: {"description": "助手会话存储未配置"},
})
async def delete_assistant_thread(thread_id: ThreadId, request: Request) -> Response:
    saver = request.app.state.checkpointer
    if saver is None:
        raise HTTPException(status_code=503, detail="助手会话存储未配置")
    await delete_thread(saver, thread_id)
    return Response(status_code=204)
