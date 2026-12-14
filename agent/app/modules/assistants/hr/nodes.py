import json
import re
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
from app.modules.assistants.candidate.nodes import _stream_model, guarded_answer, guarded_card_data
from app.core.guardrails import redact_value
from app.modules.assistants.memory import compress_turns, history_context
from app.modules.assistants.hr.state import HrAgentState, HrRunContext, remaining_options, remaining_seconds
from app.modules.assistants.schemas import (
    AssistantCard, CandidateMatches, CandidateSummary, GreetingDraft, HrConversationRequest, HrIntent,
    HrRouteDecision,
)

PROMPTS = Path(__file__).resolve().parents[1] / "prompts"
ROUTE_SYSTEM = (PROMPTS / "hr-route-system.st").read_text(encoding="utf-8")
ROUTE_USER = (PROMPTS / "hr-route-user.st").read_text(encoding="utf-8")
CHAT_SYSTEM = (PROMPTS / "hr-system.st").read_text(encoding="utf-8")
MATCH_SYSTEM = (PROMPTS / "hr-candidate-match-system.st").read_text(encoding="utf-8")
MATCH_USER = (PROMPTS / "hr-candidate-match-user.st").read_text(encoding="utf-8")
GREETING_SYSTEM = (PROMPTS / "hr-greeting-system.st").read_text(encoding="utf-8")
GREETING_USER = (PROMPTS / "hr-greeting-user.st").read_text(encoding="utf-8")

CANDIDATE_FILTERS = ("job_id", "skill_tags", "query")
RELAX_ORDER = ("job_id", "skill_tags")
FORCE_ANSWER_THRESHOLD_SECONDS = 15.0


def near_deadline(context: HrRunContext) -> bool:
    return context.deadline_at - monotonic() <= FORCE_ANSWER_THRESHOLD_SECONDS
# 序号必须指向人；「第2个岗位」「第一个方向」这类非候选人名词不能被当成候选人序号。
CANDIDATE_ORDINAL = re.compile(
    r"第\s*(\d{1,2}|[一二两三四五六七八九十])\s*(?:个|位|份|名)\s*(?:候选人|人选)?"
    r"(?!\s*(?:岗位|职位|工作|问题|方向|简历|次|轮))"
)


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


async def clarify_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    question = guarded_answer(state["clarify_question"] or "你可以补充一下希望我帮你完成什么吗？", state)
    return {**emit_answer(runtime.stream_writer, "CLARIFY", question), "clarify_question": question}


async def general_chat_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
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


def jobs_summary(jobs: list[dict]) -> str:
    if not jobs:
        return "（当前没有已发布的岗位）"
    return "\n".join(
        f"- {job['title']}（{job['city']}，{'、'.join(job['skill_tags']) or '无技能标签'}）" for job in jobs
    )


def own_job(state: HrAgentState) -> dict | None:
    """只匹配 HR 自己的在招岗位：先按显式 ID，再按岗位名出现在问题里。"""
    slot_id = state["slots"].get("job_id")
    if slot_id is not None:
        return next((job for job in state["published_jobs"] if job["id"] == slot_id), None)
    return next((job for job in state["published_jobs"] if job["title"] in state["question"]), None)


def active_job(state: HrAgentState) -> dict | None:
    return next((job for job in state["published_jobs"] if job["id"] == state.get("active_job_id")), None)


async def search_candidates(state: HrAgentState, context: HrRunContext, job: dict | None) -> list[dict]:
    candidates = await context.java_client.search_hr_candidates(
        state["account_id"], q=state["slots"].get("query"), skill_tags=state["slots"].get("skill_tags"),
        job_id=job["id"] if job else None,
        exclude_communicated=bool(state["slots"].get("exclude_communicated")), limit=10,
        request_id=context.request.state.request_id, timeout=remaining_seconds(context, cap=5),
    )
    return [candidate.model_dump() for candidate in candidates]


async def candidate_search_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    runtime.stream_writer({"event": "stage", "stage": HrIntent.CANDIDATE_SEARCH.value})
    job = own_job(state)
    return {
        "found_candidates": await search_candidates(state, runtime.context, job),
        "search_job": job,
        "active_job_id": job["id"] if job else state.get("active_job_id"),
        "force_answer": near_deadline(runtime.context),
    }


async def relax_search_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    slots = state["slots"].copy()
    relaxed_key = next(key for key in RELAX_ORDER if slots.get(key))
    del slots[relaxed_key]
    runtime.stream_writer({"event": "stage", "stage": "RELAX_SEARCH"})
    relaxed = {**state, "slots": slots}
    # 放宽岗位绑定后不能再按岗位名回退，否则等于没有放宽。
    job = None if relaxed_key == "job_id" else own_job(relaxed)
    # 同步写回放宽后的槽位，后续匹配节点才不会用已放开的岗位打分。
    return {
        "slots": slots, "search_relaxed": True,
        "search_job": job,
        "found_candidates": await search_candidates(relaxed, runtime.context, job),
        "force_answer": near_deadline(runtime.context),
    }


async def candidate_match_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    if near_deadline(runtime.context):
        return await force_answer_node(state, runtime)
    writer = runtime.stream_writer
    candidates = {item["candidate_account_id"]: CandidateSummary.model_validate(item)
                  for item in state["found_candidates"]}
    if not candidates:
        message = "暂时没有找到符合条件的候选人。你可以换一个关键词、减少技能条件，或先看看未沟通过的其他人选。"
        writer({"event": "chunk", "text": message})
        return {"answer": message, "last_recommended_candidates": []}

    context = runtime.context
    # 只用本轮绑定的岗位打分，避免上一轮的 active_job_id 污染本轮推荐。
    user = MATCH_USER.format(
        question=state["question"], job=json.dumps(state.get("search_job"), ensure_ascii=False),
        candidates=json.dumps(state["found_candidates"], ensure_ascii=False),
    )
    matches = await structured_result(context.request, remaining_options(context), MATCH_SYSTEM, user, CandidateMatches)
    if not matches.recommendations:
        message = "暂时没有找到符合条件的候选人。你可以换一个关键词、减少技能条件，或先看看未沟通过的其他人选。"
        writer({"event": "chunk", "text": message})
        return {"answer": message, "cards": [], "last_recommended_candidates": []}
    ranked: dict[int, object] = {}
    for match in matches.recommendations:
        if match.candidate_id in candidates:
            ranked.setdefault(match.candidate_id, match)
    if not ranked:
        ranked = dict.fromkeys(candidates)

    parts = []
    cards = []
    if state["search_relaxed"]:
        parts.append("首次没有命中，以下是放宽一项筛选条件后找到的候选人。\n\n")
    for index, (candidate_id, match) in enumerate(ranked.items(), 1):
        candidate = candidates[candidate_id]
        reason = guarded_answer(match.reason if match else "来自本次候选人搜索结果。", state)
        parts.append(f"{index}. **{candidate.display_name}** · {reason}\n")
        cards.append(AssistantCard(
            type="CANDIDATE_RECOMMENDATION", title=candidate.display_name, subtitle=candidate_subtitle(candidate),
            summary=reason, url=f"/hr/resumes?candidate={candidate_id}", action_label="查看简历",
            meta={
                "candidateId": candidate_id,
                "matchedSkills": [guarded_answer(value, state) for value in match.matched_skills] if match else [],
                "verifyQuestions": [guarded_answer(value, state) for value in match.verify_questions] if match else [],
                "communicated": candidate.communicated,
                "existingConversationId": candidate.existing_conversation_id,
            },
        ).model_dump(by_alias=True, exclude_none=True))
    for part in parts:
        writer({"event": "chunk", "text": part})
    return {
        "answer": "".join(parts), "cards": guarded_card_data(cards, state),
        "last_recommended_candidates": [
            {"id": candidate_id, "name": candidates[candidate_id].display_name} for candidate_id in ranked
        ],
    }


def candidate_subtitle(candidate: CandidateSummary) -> str | None:
    parts = [*candidate.job_intentions[:2]]
    if candidate.age:
        parts.append(f"{candidate.age} 岁")
    return " · ".join(parts) or None


def ordinal_index(question: str) -> int | None:
    reference = CANDIDATE_ORDINAL.search(question)
    if reference is None:
        return None
    number = reference[1].replace("两", "二")
    return int(number) if number.isascii() else "一二三四五六七八九十".index(number) + 1


def target_job(state: HrAgentState) -> dict | None:
    """本轮指定优先，其次记住的沟通岗位，最后在只有一个在招岗位时自动选中。"""
    jobs = state["published_jobs"]
    slot_id = state["slots"].get("job_id")
    if slot_id is not None:
        return next((job for job in jobs if job["id"] == slot_id), None)
    return active_job(state) or (jobs[0] if len(jobs) == 1 else None)


def target_candidate(state: HrAgentState) -> tuple[int | None, str | None]:
    """序号指代优先于模型填写的 candidate_id，避免模型把序号 1 当成候选人 ID。"""
    index = ordinal_index(state["question"])
    recommended = state.get("last_recommended_candidates", [])
    if index is not None:
        if not 1 <= index <= len(recommended):
            return None, "我找不到这个推荐序号。你想联系哪位候选人？"
        return recommended[index - 1]["id"], None
    slot_id = state["slots"].get("candidate_id")
    if slot_id is not None:
        return slot_id, None
    return None, "你想联系哪位候选人？可以说明序号，或直接给我候选人 ID。"


async def prepare_conversation_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    context = runtime.context
    if near_deadline(context):
        return await force_answer_node(state, runtime)
    if not state["published_jobs"]:
        return {"need_clarification": True, "clarify_question": "你还没有已发布的岗位，先发布一个岗位再发起沟通。"}
    job = target_job(state)
    if job is None:
        return {"need_clarification": True, "clarify_question": "你想用哪个在招岗位发起沟通？"}
    candidate_id, missing = target_candidate(state)
    if candidate_id is None:
        return {"need_clarification": True, "clarify_question": missing}

    candidate = await context.java_client.get_hr_candidate(
        state["account_id"], candidate_id, job_id=job["id"],
        request_id=context.request.state.request_id, timeout=remaining_seconds(context, cap=5),
    )
    if candidate.existing_conversation_id is not None:
        message = f"{candidate.display_name} 已就「{job['title']}」沟通过，已为你打开原会话，不需要重复发起。"
        return {
            **emit_answer(runtime.stream_writer, "CONVERSATION_REUSED", message),
            "cards": [conversation_card(candidate.existing_conversation_id, True, job["title"],
                                        candidate.display_name, message)],
            # 复用已有会话必须显式清掉澄清标记，否则 after_prepare 会误路由进 CLARIFY 覆盖正文。
            "need_clarification": False, "clarify_question": None,
            "conversation_draft": None, "active_job_id": job["id"],
        }

    user = GREETING_USER.format(
        job=json.dumps(job, ensure_ascii=False),
        candidate=json.dumps(candidate.model_dump(), ensure_ascii=False),
        hint=json.dumps(state["slots"].get("greeting_hint"), ensure_ascii=False),
    )
    draft = await structured_result(context.request, remaining_options(context), GREETING_SYSTEM, user, GreetingDraft)
    return {
        "need_clarification": False, "clarify_question": None, "active_job_id": job["id"],
        "conversation_draft": {
            "candidateId": candidate.candidate_account_id, "candidateName": candidate.display_name,
            "jobId": job["id"], "jobTitle": job["title"], "greeting": draft.greeting,
        },
    }


def conversation_card(conversation_id: int, reused: bool, title: str, subtitle: str, summary: str) -> dict:
    return AssistantCard(
        type="CONVERSATION", title=title, subtitle=subtitle, summary=summary,
        url=f"/messages/{conversation_id}", action_label="前往沟通",
        meta={"conversationId": conversation_id, "reused": reused, "communicated": True},
    ).model_dump(by_alias=True, exclude_none=True)


def conversation_payload(state: HrAgentState, draft: dict) -> dict:
    """确认卡载荷；岗位下拉永远以本 HR 当前在招岗位为准。"""
    return {
        "actionType": "START_CONVERSATION",
        "title": "确认发起沟通",
        "summary": f"{draft['candidateName']} · {draft['jobTitle']}",
        "payload": {
            "candidateId": draft["candidateId"], "candidateName": draft["candidateName"],
            "jobId": draft["jobId"], "jobTitle": draft["jobTitle"], "greeting": draft["greeting"],
            "publishedJobs": [{"id": job["id"], "title": job["title"], "city": job["city"]}
                              for job in state["published_jobs"]],
        },
    }


def confirm_conversation_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    draft = state["conversation_draft"]
    choice = interrupt(conversation_payload(state, draft))
    if choice["decision"] == "cancel":
        return {"conversation_draft": None}
    edited = {key: choice[key] for key in ("jobId", "greeting") if key in choice}
    # 岗位必须仍属于本 HR。HTTP 入口已在 router 提前校验并给出明确提示，
    # 这里保留同一规则作为直接调用图时的兜底，避免用他人岗位推进到创建节点。
    if not any(job["id"] == edited.get("jobId", draft["jobId"]) for job in state["published_jobs"]):
        raise HTTPException(status_code=400, detail="所选岗位不在你在招的岗位列表中，请重新选择后再确认。")
    return {"conversation_draft": {**draft, **edited}}


async def create_conversation_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    draft = state["conversation_draft"]
    context = runtime.context
    # 招呼语长度和非空已由 HrResumeInput 与 GreetingDraft 校验，这里只需确认岗位仍归属本人。
    if not any(job["id"] == draft["jobId"] for job in state["published_jobs"]):
        raise HTTPException(status_code=403, detail="请选择自己发布的岗位")
    runtime.stream_writer({"event": "stage", "stage": "CREATING_CONVERSATION", "message": "正在发起沟通…"})
    created = await context.java_client.start_hr_conversation(
        HrConversationRequest(hr_account_id=state["account_id"], candidate_id=draft["candidateId"],
                              job_id=draft["jobId"], greeting=draft["greeting"]),
        request_id=context.request.state.request_id, timeout=remaining_seconds(context),
    )
    answer = (f"{created.candidate_name} 之前已就这个岗位沟通过，已直接进入原会话。"
              if created.reused else f"已向 {created.candidate_name} 发起沟通，招呼语已发送。")
    runtime.stream_writer({"event": "chunk", "text": answer})
    return {
        "answer": answer, "conversation_draft": None,
        # 记住本次沟通使用的岗位，后续「继续联系其他人」默认沿用同一岗位。
        "active_job_id": draft["jobId"],
        "cards": [conversation_card(created.conversation_id, created.reused, created.job_title,
                                    created.candidate_name, answer)],
    }


async def cancel_node(_state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    return {**emit_answer(runtime.stream_writer, "CANCELLED", "已取消发起沟通。"), "conversation_draft": None}


async def save_turn_node(state: HrAgentState, runtime: Runtime[HrRunContext]) -> HrAgentState:
    history = [*state.get("history", []), {"question": state["question"], "answer": state["answer"]}]
    return {**await compress_turns(runtime.context.request, remaining_options(runtime.context), history,
                                  state.get("conversation_summary", "")),
            "answer": guarded_answer(state["answer"], state),
            "cards": guarded_card_data(state.get("cards", []), state)}
