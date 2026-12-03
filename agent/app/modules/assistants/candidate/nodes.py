import json
from collections.abc import AsyncIterator
from pathlib import Path

from fastapi import HTTPException
from langchain_core.exceptions import OutputParserException
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from langgraph.runtime import Runtime
from langgraph.types import StreamWriter

from app.core.generation import GenerationRequest, stream_text, structured_result
from app.core.model_client import chat_model
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.schemas import Intent, KnowledgeSource, KnowledgeSourcesCard, RouteDecision
from app.modules.knowledgebase import service as knowledge_service, vectors
from app.modules.knowledgebase.schemas import AnswerInput, HistoryMessage
from app.modules.knowledgebase.vector_schemas import VectorChunk, VectorQuery

PROMPTS = Path(__file__).resolve().parents[1] / "prompts"
ROUTE_SYSTEM = (PROMPTS / "candidate-route-system.st").read_text(encoding="utf-8")
ROUTE_USER = (PROMPTS / "candidate-route-user.st").read_text(encoding="utf-8")
CHAT_SYSTEM = (PROMPTS / "candidate-system.st").read_text(encoding="utf-8")
HISTORY_LIMIT = 5


async def load_profile_node(
    state: CandidateAgentState, runtime: Runtime[CandidateRunContext],
) -> CandidateAgentState:
    context = runtime.context
    profile = await context.java_client.get_profile_context(
        state["account_id"], request_id=context.request.state.request_id,
        timeout=min(5, context.options.timeout_seconds),
    )
    return {
        "preset_skills": [skill.model_dump() for skill in profile.preset_skills],
        "completed_kb_ids": profile.completed_kb_ids,
        "online_resume": profile.online_resume.model_dump() if profile.online_resume else None,
        "latest_resume": profile.latest_uploaded_resume.model_dump() if profile.latest_uploaded_resume else None,
    }


async def intent_router(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    context = runtime.context
    user = ROUTE_USER.format(
        question=state["question"],
        last_jobs=json.dumps(state.get("last_recommended_jobs", []), ensure_ascii=False),
        history=json.dumps(state.get("history", []), ensure_ascii=False),
        preset_skills=json.dumps(state["preset_skills"], ensure_ascii=False),
        has_knowledge="有" if state["completed_kb_ids"] else "无",
    )
    try:
        decision = await structured_result(context.request, context.options, ROUTE_SYSTEM, user, RouteDecision)
    except HTTPException as error:
        if not isinstance(error.__cause__, OutputParserException):
            raise
        decision = RouteDecision()
    if decision.intent == Intent.KNOWLEDGE_QA and not state["completed_kb_ids"]:
        decision = RouteDecision()
    return {
        "intent": decision.intent.value,
        "need_clarification": decision.need_clarification,
        "clarify_question": decision.clarify_question if decision.need_clarification else None,
        "slots": decision.slots.model_dump(exclude_none=True),
    }


def emit_answer(writer: StreamWriter, stage: str, text: str) -> CandidateAgentState:
    writer({"event": "stage", "stage": stage})
    writer({"event": "chunk", "text": text})
    return {"answer": text}


async def clarify_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    question = state["clarify_question"] or "你可以补充一下希望我帮你完成什么吗？"
    return {**emit_answer(runtime.stream_writer, "CLARIFY", question), "clarify_question": question}


async def general_chat_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    context = runtime.context
    runtime.stream_writer({"event": "stage", "stage": Intent.GENERAL_CHAT.value})
    messages = [SystemMessage(content=CHAT_SYSTEM)]
    for turn in state.get("history", []):
        messages.extend([HumanMessage(content=turn["question"]), AIMessage(content=turn["answer"])])
    messages.append(HumanMessage(content=state["question"]))
    model = await chat_model(context.request, context.options)
    answer = await emit_chunks(runtime.stream_writer, stream_text(model, context.options, messages))
    return {"answer": answer}


async def knowledge_qa_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    context = runtime.context
    runtime.stream_writer({"event": "stage", "stage": Intent.KNOWLEDGE_QA.value})
    hits = await vectors.search(
        context.request,
        VectorQuery(query=state["question"], kbIds=state["completed_kb_ids"], topK=6,
                    minScore=0.28, timeoutMs=context.options.timeout_ms),
    )
    if not hits.chunks:
        text = "知识库没有检索到能回答这个问题的片段。你可以补充技术名词或缩小问题范围。"
        runtime.stream_writer({"event": "chunk", "text": text})
        return {"answer": text}

    sources = [knowledge_source(index, chunk) for index, chunk in enumerate(hits.chunks, 1)]
    evidence = "\n\n---\n\n".join(
        f"[{source.ref}] 来源：{source.name}\n{chunk.text}"
        for source, chunk in zip(sources, hits.chunks, strict=True)
    )
    history = [
        HistoryMessage(role=role, content=turn[key])
        for turn in state.get("history", [])
        for role, key in (("user", "question"), ("assistant", "answer"))
    ]
    options = GenerationRequest[AnswerInput](
        timeoutMs=context.options.timeout_ms,
        input=AnswerInput(context=evidence, question=state["question"], history=history),
    )
    model = await chat_model(context.request, context.options)
    answer = await emit_chunks(runtime.stream_writer, knowledge_service.answer_chunks(model, options))
    card = KnowledgeSourcesCard(sources=sources).model_dump(by_alias=True)
    return {"answer": answer, "cards": [card]}


def knowledge_source(index: int, chunk: VectorChunk) -> KnowledgeSource:
    metadata = chunk.metadata
    kb_id = str(metadata.get("kb_id") or metadata.get("source_kb_id") or "")
    return KnowledgeSource(
        ref=f"S{index}", chunk_id=str(chunk.id), kb_id=int(kb_id) if kb_id.isdecimal() else None,
        name=" ".join(str(metadata.get("source_name") or "知识库片段").split()),
        filename=metadata.get("source_filename"), excerpt=chunk.text[:240],
    )


async def emit_chunks(writer: StreamWriter, chunks: AsyncIterator[str]) -> str:
    parts = []
    async for text in chunks:
        parts.append(text)
        writer({"event": "chunk", "text": text})
    answer = "".join(parts)
    if not answer.strip():
        raise HTTPException(status_code=502, detail="模型未返回有效回复")
    return answer


async def job_search_node(_state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    return emit_answer(runtime.stream_writer, Intent.JOB_SEARCH.value, "岗位搜索会在后续阶段开放。")


async def mock_interview_node(_state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    return emit_answer(runtime.stream_writer, Intent.MOCK_INTERVIEW.value, "模拟面试创建会在后续阶段开放。")


def save_turn_node(state: CandidateAgentState) -> CandidateAgentState:
    history = [*state.get("history", []), {"question": state["question"], "answer": state["answer"]}]
    return {"history": history[-HISTORY_LIMIT:]}
