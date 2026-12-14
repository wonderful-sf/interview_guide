import json
from asyncio import Lock, timeout_at
from collections.abc import AsyncGenerator
from contextlib import aclosing
from dataclasses import dataclass
from time import monotonic

import httpx
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import Response, StreamingResponse
from langgraph.types import Command

from app.common.error_logging import log, request_state
from app.core.generation import GenerationRequest
from app.core.tracing import assistant_trace
from app.core.guardrails import redact_value
from app.modules.assistants import memory
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.checkpoints import delete_thread
from app.modules.assistants.hr.state import HrAgentState, HrRunContext
from app.modules.assistants.schemas import (
    CandidateDone, CandidateInput, CandidateResumeInput, HrDone, HrInput, HrResumeInput, ThreadId, WireModel,
)

router = APIRouter(prefix="/internal/v1/ai")


@dataclass(frozen=True, slots=True)
class Role:
    """两种助手共用同一套 SSE 协议，只在图和确认流程上不同。"""

    name: str
    graph: str
    context: type
    done: type[WireModel]
    found: str
    draft: str
    confirm_node: str
    creating: tuple[str, ...]
    resume_fields: set[str]


CANDIDATE = Role("CANDIDATE", "candidate_graph", CandidateRunContext, CandidateDone, "found_jobs",
                 "interview_draft", "confirm_interview", ("create_interview",),
                 {"decision", "difficulty", "question_count"})
HR = Role("HR", "hr_graph", HrRunContext, HrDone, "found_candidates", "conversation_draft",
          "confirm_conversation", ("create_conversation",), {"decision", "job_id", "greeting"})
# 确认卡上的可编辑字段：创建失败后重试时，这些修改必须写回草稿而不是静默丢弃。
CANDIDATE_EDITABLE = (("difficulty", "difficulty"), ("question_count", "questionCount"))
HR_EDITABLE = (("job_id", "jobId"), ("greeting", "greeting"))


def edited_draft(role: Role, turn: CandidateResumeInput | HrResumeInput,
                 draft: dict | None) -> dict | None:
    """把确认卡重试携带的修改合并进服务器草稿；字段名统一转成草稿使用的驼峰键。"""
    if not draft:
        return None
    fields = CANDIDATE_EDITABLE if role is CANDIDATE else HR_EDITABLE
    merged = dict(draft)
    for request_field, draft_key in fields:
        if request_field in turn.model_fields_set:
            # Java 客户端会把未修改的可选字段显式序列化为 null（仍进入 model_fields_set），
            # 只有非 None 才视为用户修改，避免用 None 覆写已保存草稿（与首轮 exclude_none 一致）。
            value = getattr(turn, request_field)
            if value is not None:
                merged[draft_key] = value
    return merged


def role_of(options: GenerationRequest | CandidateResumeInput | HrResumeInput) -> Role:
    if isinstance(options, (CandidateResumeInput, HrResumeInput)):
        return HR if isinstance(options, HrResumeInput) else CANDIDATE
    return HR if isinstance(options.input, HrInput) else CANDIDATE


def stream_responses(role: Role) -> dict:
    schema = role.done.model_json_schema(mode="serialization", by_alias=True)
    definitions = schema.get("$defs", {})
    schema["properties"]["cards"]["items"] = definitions.pop("AssistantCard")
    if not definitions:
        schema.pop("$defs", None)
    return {
        200: {"content": {"text/event-stream": {"schema": {"type": "string"}}},
              "x-done-payload-schema": schema},
        503: {"description": "助手会话存储未配置"},
    }


@router.post("/assistant/candidate/stream", response_class=StreamingResponse, responses=stream_responses(CANDIDATE))
async def candidate_stream(options: GenerationRequest[CandidateInput], request: Request) -> StreamingResponse:
    return assistant_response(request, options)


@router.post("/assistant/candidate/resume", response_class=StreamingResponse, responses=stream_responses(CANDIDATE))
async def candidate_resume(options: CandidateResumeInput, request: Request) -> StreamingResponse:
    return assistant_response(request, options)


@router.post("/assistant/hr/stream", response_class=StreamingResponse, responses=stream_responses(HR))
async def hr_stream(options: GenerationRequest[HrInput], request: Request) -> StreamingResponse:
    return assistant_response(request, options)


@router.post("/assistant/hr/resume", response_class=StreamingResponse, responses=stream_responses(HR))
async def hr_resume(options: HrResumeInput, request: Request) -> StreamingResponse:
    return assistant_response(request, options)


def assistant_response(request: Request, options: GenerationRequest | CandidateResumeInput
                       | HrResumeInput) -> StreamingResponse:
    if getattr(request.app.state, role_of(options).graph) is None:
        raise HTTPException(status_code=503, detail="助手会话存储未配置")
    return StreamingResponse(
        stream_assistant_turn(request, options), media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


async def stream_assistant_turn(
    request: Request, options: GenerationRequest | CandidateResumeInput | HrResumeInput,
) -> AsyncGenerator[str, None]:
    role = role_of(options)
    deadline_at = monotonic() + options.timeout_seconds
    context_token = request_state.set(request.state)
    try:
        resuming = isinstance(options, (CandidateResumeInput, HrResumeInput))
        if not resuming:
            yield sse("stage", {"stage": "ROUTING"})
        turn = options if resuming else options.input
        lock = request.app.state.assistant_thread_locks.setdefault(turn.thread_id, Lock())
        async with timeout_at(deadline_at):
            async with lock, aclosing(assistant_events(request, options, turn, role, deadline_at)) as events:
                async for event in events:
                    yield event
    except Exception as error:
        log.exception("Assistant stream failed: requestId=%s role=%s", request.state.request_id, role.name)
        status = 504 if isinstance(error, TimeoutError) else error.status_code if isinstance(error, HTTPException) else (
            error.response.status_code if isinstance(error, httpx.HTTPStatusError) else 500
        )
        message = {
            400: "所选参数无效，请重新选择后再确认",
            401: "无法访问该助手资源",
            403: "无法访问该助手会话",
            409: "知识库配置有更新，请重试",
            502: "助手暂时无法生成回复，请重试",
            504: "助手请求超时，请重试",
        }.get(status, "助手执行失败，请重试")
        yield sse("error", {"code": status, "message": message})
    finally:
        request_state.reset(context_token)


async def assistant_events(
    request: Request, options: GenerationRequest | CandidateResumeInput | HrResumeInput,
    turn: CandidateInput | CandidateResumeInput | HrInput | HrResumeInput, role: Role, deadline_at: float,
) -> AsyncGenerator[str, None]:
    graph = getattr(request.app.state, role.graph)
    config = {"configurable": {"thread_id": turn.thread_id}}
    snapshot = await graph.aget_state(config)
    state: CandidateAgentState | HrAgentState = snapshot.values
    if state.get("account_id") not in (None, turn.account_id):
        raise HTTPException(status_code=403, detail="无法访问该助手会话")
    # Clean old checkpoints before adding a graph-level callback, including resume inputs.
    clean_state = redact_value(state)
    if clean_state != state:
        from langgraph.types import Overwrite
        updates = dict(clean_state)
        if role is CANDIDATE and "turn_messages" in updates:
            updates["turn_messages"] = Overwrite(updates["turn_messages"])
        config = await graph.aupdate_state(config, updates)
        snapshot = await graph.aget_state(config)
    state = clean_state
    allowed = memory.turn_memory_allowed(request, options)
    memory_budget = max(0.0, deadline_at - monotonic())
    recalled = await memory.recalled_context(request, role.name.lower(), turn.account_id,
        getattr(turn, "question", state.get("question", "")), enabled=allowed,
        timeout_seconds=min(2.0, memory_budget))
    memory_update = {"recalled_memories": recalled, "memory_allowed": allowed}

    creating = snapshot.next == role.creating
    if isinstance(turn, (CandidateResumeInput, HrResumeInput)):
        # 只要确认携带了岗位，就必须属于本 HR：无论首次确认还是创建失败后重试，都在续跑前拦下，
        # 否则会在创建节点变成 403 死锁，或静默丢弃用户的修改。
        if role is HR and turn.decision == "confirm" and turn.job_id is not None and not any(
                job["id"] == turn.job_id for job in state.get("published_jobs", [])):
            yield sse("error", {"code": 400,
                                "message": "所选岗位不在你在招的岗位列表中，请重新选择后再确认。"})
            return
        if snapshot.interrupts:
            decision = redact_value(turn.model_dump(include=role.resume_fields, by_alias=True, exclude_none=True))
            graph_input = Command(resume=decision, update=memory_update)
        elif creating and turn.decision == "confirm":
            # 创建节点失败后重试；若确认卡带回了新的可编辑字段，先写回草稿再以 None 续跑。
            current = state.get(role.draft)
            merged = edited_draft(role, turn, current)
            if merged is not None and merged != current:
                config = await graph.aupdate_state(config, {role.draft: redact_value(merged)}, as_node=role.confirm_node)
            config = await graph.aupdate_state(config, memory_update, as_node=role.confirm_node)
            graph_input = None
        elif creating:
            config = await graph.aupdate_state(config, {role.draft: None, **memory_update}, as_node=role.confirm_node)
            graph_input = None
        else:
            yield sse("error", {"code": 409, "message": "当前没有待确认的操作。"})
            return
    else:
        if snapshot.interrupts:
            yield sse("interrupt", redact_value(snapshot.interrupts[0].value))
            return
        if creating:
            yield sse("error", {"code": 409, "message": "请继续完成已确认的操作。"})
            return
        remaining = deadline_at - monotonic()
        if remaining <= 0:
            raise HTTPException(status_code=504, detail="助手请求超时")
        compacted = await memory.compress_turns(request, options.model_copy(update={
            "timeout_ms": max(1, int(remaining * 1000))}),
            state.get("history", [item.model_dump() for item in turn.history]),
            state.get("conversation_summary", ""))
        graph_input = redact_value({
            "account_id": turn.account_id, "question": turn.question,
            **compacted, **memory_update,
            role.found: [], role.draft: None, "search_relaxed": False, "answer": "", "cards": [],
            **({"search_job": None} if role is HR else {}),
        })

    runtime = role.context(request, options, request.app.state.java_assistant_client, deadline_at)
    pending = None
    with assistant_trace(request.state.request_id, turn.thread_id, turn.account_id, role.name) as trace_config:
        run_config = {**config, **trace_config,
                      "configurable": {**config.get("configurable", {}), **trace_config.get("configurable", {})}}
        async with aclosing(graph.astream(
            graph_input, run_config, context=runtime, stream_mode=["custom", "values", "updates"], durability="sync",
        )) as events:
            async for mode, data in events:
                if mode == "custom":
                    yield sse(data["event"], redact_value({key: value for key, value in data.items() if key != "event"}))
                elif mode == "values":
                    state = data
                elif "__interrupt__" in data:
                    pending = data["__interrupt__"][0].value
    if pending is not None:
        yield sse("interrupt", redact_value(pending))
        return
    result = role.done(
        answer=state["answer"], intent=state["intent"], cards=state["cards"],
        need_clarification=state["need_clarification"], clarify_question=state["clarify_question"],
    )
    payload = result.model_dump(by_alias=True, exclude={"cards"})
    payload["cards"] = [card.model_dump(by_alias=True, exclude_none=True) for card in result.cards]
    memory.schedule_memory_write(request, options, role.name.lower(), turn.account_id,
        json.dumps({"question": state.get("question", ""), "answer": result.answer}, ensure_ascii=False), enabled=allowed)
    payload = redact_value(payload)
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
    lock = request.app.state.assistant_thread_locks.setdefault(thread_id, Lock())
    async with lock:
        await delete_thread(saver, thread_id)
    return Response(status_code=204)
