"""处理岗位搜索和候选人匹配。"""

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
from app.modules.assistants.hr.state import HrAgentState, HrRunContext, remaining_options, remaining_seconds
from app.modules.assistants.schemas import (
    AssistantCard, CandidateMatches, CandidateSummary, GreetingDraft, HrConversationRequest, HrIntent,
    HrRouteDecision,
)

from app.modules.assistants.hr.flow_support import near_deadline, force_answer_node

PROMPTS = Path(__file__).resolve().parents[1] / "prompts"
MATCH_SYSTEM = (PROMPTS / "hr-candidate-match-system.st").read_text(encoding="utf-8")
MATCH_USER = (PROMPTS / "hr-candidate-match-user.st").read_text(encoding="utf-8")
CANDIDATE_FILTERS = ("job_id", "skill_tags", "query")
RELAX_ORDER = ("job_id", "skill_tags")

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
        "answer": "".join(parts), "cards": cards,
        "last_recommended_candidates": [
            {"id": candidate_id, "name": candidates[candidate_id].display_name} for candidate_id in ranked
        ],
    }
def candidate_subtitle(candidate: CandidateSummary) -> str | None:
    parts = [*candidate.job_intentions[:2]]
    if candidate.age:
        parts.append(f"{candidate.age} 岁")
    return " · ".join(parts) or None
