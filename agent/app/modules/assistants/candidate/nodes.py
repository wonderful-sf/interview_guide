import json
import re
from collections.abc import AsyncIterator
from pathlib import Path
from uuid import uuid4

from fastapi import HTTPException
from langchain_core.exceptions import OutputParserException
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from langgraph.runtime import Runtime
from langgraph.types import StreamWriter, interrupt

from app.common.error_logging import log
from app.core.generation import GenerationRequest, stream_text, structured_result
from app.core.model_client import chat_model
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.schemas import (
    AssistantCard, Intent, JobMatches, JobSummary, KnowledgeSource, MockInterviewRequest, RouteDecision,
)
from app.modules.knowledgebase import service as knowledge_service, vectors
from app.modules.knowledgebase.schemas import AnswerInput, HistoryMessage
from app.modules.knowledgebase.vector_schemas import VectorChunk, VectorQuery

PROMPTS = Path(__file__).resolve().parents[1] / "prompts"
ROUTE_SYSTEM = (PROMPTS / "candidate-route-system.st").read_text(encoding="utf-8")
ROUTE_USER = (PROMPTS / "candidate-route-user.st").read_text(encoding="utf-8")
CHAT_SYSTEM = (PROMPTS / "candidate-system.st").read_text(encoding="utf-8")
JOB_MATCH_SYSTEM = (PROMPTS / "candidate-job-match-system.st").read_text(encoding="utf-8")
JOB_MATCH_USER = (PROMPTS / "candidate-job-match-user.st").read_text(encoding="utf-8")
HISTORY_LIMIT = 5
JOB_FILTERS = ("query", "city", "employment_type", "skill_tag")
# 序号必须指向岗位；「第一个方向」「第2份简历」这类非岗位名词不能被当成推荐岗位。
JOB_ORDINAL = re.compile(
    r"第\s*(\d{1,2}|[一二两三四五六七八九十])\s*(?:个|份|条|岗位|职位)"
    r"(?!\s*(?:方向|简历|问题|技能|次|轮))"
)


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
        VectorQuery(query=state["slots"].get("query") or state["question"], kbIds=state["completed_kb_ids"], topK=6,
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
    card = AssistantCard(
        type="KNOWLEDGE_SOURCES", title="知识库来源", summary=f"本次检索引用了 {len(sources)} 个片段。",
        url="/knowledgebase/chat", action_label="前往知识库问答",
        meta={"sources": [source.model_dump(by_alias=True) for source in sources]},
    ).model_dump(by_alias=True, exclude_none=True)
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


async def job_search_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    runtime.stream_writer({"event": "stage", "stage": Intent.JOB_SEARCH.value})
    return {"found_jobs": await search_jobs(state["slots"], runtime.context, state["account_id"])}


async def search_jobs(slots: dict, context: CandidateRunContext, account_id: int) -> list[dict]:
    jobs = await context.java_client.search_jobs(
        q=slots.get("query"), city=slots.get("city"), employment_type=slots.get("employment_type"),
        skill_tag=slots.get("skill_tag"), limit=10, candidate_account_id=account_id,
        exclude_communicated=bool(slots.get("exclude_communicated")),
        request_id=context.request.state.request_id, timeout=min(5, context.options.timeout_seconds),
    )
    return [job.model_dump() for job in jobs]


async def relax_search_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    slots = state["slots"].copy()
    relaxed_key = next(key for key in ("skill_tag", "employment_type", "city") if slots.get(key))
    del slots[relaxed_key]
    runtime.stream_writer({"event": "stage", "stage": "RELAX_SEARCH"})
    return {
        "found_jobs": await search_jobs(slots, runtime.context, state["account_id"]),
        "search_relaxed": True,
    }


async def job_match_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    writer = runtime.stream_writer
    jobs = {job["id"]: JobSummary.model_validate(job) for job in state["found_jobs"]}
    if not jobs:
        message = "暂时没有找到符合条件的岗位。你可以换一个更宽泛的岗位关键词，或减少筛选条件。"
        writer({"event": "chunk", "text": message})
        return {"answer": message, "last_recommended_jobs": []}

    resume = state["online_resume"]
    context = runtime.context
    user = JOB_MATCH_USER.format(
        question=state["question"], resume=json.dumps(resume, ensure_ascii=False),
        jobs=json.dumps(state["found_jobs"], ensure_ascii=False),
    )
    try:
        matches = await structured_result(context.request, context.options, JOB_MATCH_SYSTEM, user, JobMatches)
    except HTTPException as error:
        # 模型偶尔给出不合规 JSON：降级为按搜索顺序展示真实岗位，不把整轮打成 502。
        if not isinstance(error.__cause__, OutputParserException):
            raise
        log.warning("岗位匹配结果无法解析，降级为按搜索顺序展示: requestId=%s",
                    context.request.state.request_id)
        matches = None
    ranked = {}
    if matches is None:
        # 解析失败没有推荐语义，直接列出本次检索到的岗位。
        ranked = dict.fromkeys(jobs)
    else:
        for match in matches.recommendations:
            if match.job_id in jobs:
                ranked.setdefault(match.job_id, match)
        if not matches.recommendations:
            # 与 HR 助手一致：模型显式给出空推荐时尊重空列表语义，不强行推出全部搜索结果。
            message = "暂时没有找到匹配度足够高的岗位。你可以补充技能方向、换个关键词，或放宽城市和用工类型。"
            writer({"event": "chunk", "text": message})
            return {"answer": message, "cards": [], "last_recommended_jobs": []}
        if not ranked:
            ranked = dict.fromkeys(jobs)

    parts = []
    cards = []
    if state["search_relaxed"]:
        parts.append("首次没有命中，以下是放宽一项筛选条件后找到的岗位。\n\n")
    for index, (job_id, match) in enumerate(ranked.items(), 1):
        job = jobs[job_id]
        reason = match.reason if match else "来自本次岗位搜索结果。"
        missing = match.missing_skills if match and resume else []
        parts.append(f"{index}. **{job.title}**（{job.city}） · {reason}\n")
        salary = "薪资面议" if job.salary_negotiable else f"{job.salary_min:g}–{job.salary_max:g} 元/月"
        meta = {"jobId": job.id, "missingSkills": missing, "communicated": job.communicated}
        if job.conversation_id is not None:
            meta["conversationId"] = job.conversation_id
        cards.append(AssistantCard(
            type="JOB_RECOMMENDATION", title=job.title, subtitle=f"{job.city} · {salary}",
            summary=reason, url=f"/jobs/{job.id}", action_label="查看岗位", meta=meta,
        ).model_dump(by_alias=True, exclude_none=True))
    if resume is None:
        parts.append("\n完善在线简历后，我可以结合你的经历和技能给出更具体的匹配建议。")
    for part in parts:
        writer({"event": "chunk", "text": part})
    return {
        "answer": "".join(parts), "cards": cards,
        "last_recommended_jobs": [{"id": job_id, "title": jobs[job_id].title} for job_id in ranked],
    }


def recommended_job(state: CandidateAgentState) -> tuple[bool, int | None]:
    reference = JOB_ORDINAL.search(state["question"])
    if reference is None:
        return False, None
    number = reference[1].replace("两", "二")
    index = int(number) if number.isascii() else "一二三四五六七八九十".index(number) + 1
    jobs = state.get("last_recommended_jobs", [])
    return True, jobs[index - 1]["id"] if 1 <= index <= len(jobs) else None


async def prepare_interview_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    slots = state["slots"]
    referenced, job_id = recommended_job(state)
    if not referenced:
        job_id = slots.get("target_job_id")
    skill_id = slots.get("skill_id")
    jd_text = slots.get("jd_text")
    skill = next((skill for skill in state["preset_skills"] if skill["id"] == skill_id), None)
    if referenced and job_id is None:
        return {"need_clarification": True, "clarify_question": "我找不到这个推荐序号。你想练习哪个岗位？"}
    if job_id is None and not jd_text and skill is None:
        return {"need_clarification": True, "clarify_question": "你想练习哪个方向？也可以发岗位名称或职位描述。"}

    context = runtime.context
    job = await context.java_client.get_job(
        job_id, request_id=context.request.state.request_id, timeout=min(5, context.options.timeout_seconds),
    ) if job_id is not None else None
    use_resume = slots.get("use_resume", True)
    uploaded = state["latest_resume"] if use_resume else None
    online = use_resume and state["online_resume"] is not None
    selection = {"fileId": uploaded["id"]} if uploaded else {} if online else None
    resume_label = uploaded["filename"] if uploaded else "在线简历" if online else None
    direction = job.title if job else skill["name"] if skill else "自定义 JD"
    return {"need_clarification": False, "clarify_question": None, "interview_draft": {
        "targetJobId": job_id, "skillId": skill_id if skill else None, "jdText": jd_text if not job else None,
        "direction": direction, "difficulty": slots.get("difficulty", "mid"), "questionCount": slots.get("question_count", 6),
        "resumeSource": "FILE" if uploaded else "ONLINE" if online else "NONE", "resumeLabel": resume_label,
        "resumeSelection": selection, "requestId": uuid4().hex,
    }}


def confirm_interview_node(state: CandidateAgentState) -> CandidateAgentState:
    draft = state["interview_draft"]
    choice = interrupt({
        "actionType": "MOCK_INTERVIEW",
        "title": "确认创建模拟面试",
        "summary": f"{draft['direction']} · {draft['questionCount']} 题 · {draft['resumeLabel'] or '无简历'}",
        "payload": {key: value for key, value in draft.items() if key not in {"requestId", "resumeSelection"}},
    })
    if choice["decision"] == "cancel":
        return {"interview_draft": None}
    return {"interview_draft": {**draft, **{key: choice[key] for key in ("difficulty", "questionCount") if key in choice}}}


async def create_interview_node(state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    draft = state["interview_draft"]
    context = runtime.context
    runtime.stream_writer({"event": "stage", "stage": "CREATING_INTERVIEW", "message": "正在生成面试题目并创建会话…"})
    request = MockInterviewRequest(
        account_id=state["account_id"], skill_id=draft["skillId"], target_job_id=draft["targetJobId"],
        jd_text=draft["jdText"], difficulty=draft["difficulty"], question_count=draft["questionCount"],
        resume_selection=draft["resumeSelection"], request_id=draft["requestId"],
    )
    created = await context.java_client.create_mock_interview(
        request, request_id=context.request.state.request_id, timeout=context.options.timeout_seconds,
    )
    answer = f"模拟面试已创建，共 {created.total_questions} 题。"
    runtime.stream_writer({"event": "chunk", "text": answer})
    card = AssistantCard(
        type="MOCK_INTERVIEW", title=created.skill_name, summary=answer,
        url=f"/interview/session/{created.session_id}", action_label="进入模拟面试",
        meta={**created.model_dump(by_alias=True), "resumeSource": draft["resumeSource"]},
    ).model_dump(by_alias=True, exclude_none=True)
    return {"answer": answer, "cards": [card], "interview_draft": None}


async def cancel_node(_state: CandidateAgentState, runtime: Runtime[CandidateRunContext]) -> CandidateAgentState:
    return {**emit_answer(runtime.stream_writer, "CANCELLED", "已取消创建模拟面试。"), "interview_draft": None}


def save_turn_node(state: CandidateAgentState) -> CandidateAgentState:
    history = [*state.get("history", []), {"question": state["question"], "answer": state["answer"]}]
    return {"history": history[-HISTORY_LIMIT:]}
