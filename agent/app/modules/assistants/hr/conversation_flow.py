"""处理沟通草稿、确认及会话创建。"""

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
from app.modules.assistants.candidate.streaming import _stream_model, guarded_answer
from app.core.guardrails import redact_value
from app.modules.assistants.memory import compress_turns, history_context
from app.modules.assistants.hr.search_flow import active_job
from app.modules.assistants.hr.state import HrAgentState, HrRunContext, remaining_options, remaining_seconds
from app.modules.assistants.schemas import (
    AssistantCard, CandidateMatches, CandidateSummary, GreetingDraft, HrConversationRequest, HrIntent,
    HrRouteDecision,
)

from app.modules.assistants.hr.flow_support import (
    near_deadline, force_answer_node, emit_answer, emit_chunks,
)

PROMPTS = Path(__file__).resolve().parents[1] / "prompts"
GREETING_SYSTEM = (PROMPTS / "hr-greeting-system.st").read_text(encoding="utf-8")
GREETING_USER = (PROMPTS / "hr-greeting-user.st").read_text(encoding="utf-8")
CANDIDATE_ORDINAL = re.compile(
    r"第\s*(\d{1,2}|[一二两三四五六七八九十])\s*(?:个|位|份|名)\s*(?:候选人|人选)?"
    r"(?!\s*(?:岗位|职位|工作|问题|方向|简历|次|轮))"
)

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
