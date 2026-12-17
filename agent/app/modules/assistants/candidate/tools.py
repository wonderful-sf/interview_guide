import json
from typing import Literal
from uuid import uuid4

import httpx
from fastapi import HTTPException
from langchain_core.tools import BaseTool, tool
from langgraph.prebuilt import ToolRuntime
from langgraph.prebuilt.tool_node import ToolInvocationError
from pydantic import ValidationError

from app.core.guardrails import validate_citations
from app.modules.assistants.candidate.state import (
    CandidateAgentState, CandidateRunContext, remaining_options, remaining_seconds,
)
from app.modules.knowledgebase import rag_graph
from app.modules.knowledgebase.vector_schemas import VectorQuery


def _emit(runtime: ToolRuntime[CandidateRunContext, CandidateAgentState], message: str) -> None:
    runtime.stream_writer({"event": "stage", "stage": "TOOL_CALL", "message": message})


def _account_id(runtime: ToolRuntime[CandidateRunContext, CandidateAgentState]) -> int:
    account_id = runtime.state.get("account_id")
    if not isinstance(account_id, int) or account_id <= 0:
        raise HTTPException(status_code=403, detail="无法访问该助手会话")
    return account_id


def _request_id(runtime: ToolRuntime[CandidateRunContext, CandidateAgentState]) -> str:
    return runtime.context.request.state.request_id


def _json(value: object) -> str:
    return json.dumps(value, ensure_ascii=False, default=str)


def handle_tool_error(error: Exception) -> str:
    """让模型修复参数或基于结构化依赖错误继续回答，权限错误保持失败。"""
    if isinstance(error, ToolInvocationError):
        return _json({
            "error": {"type": "invalid_arguments", "message": error.message},
            "action": "Correct the tool arguments using the validation details, then retry once.",
        })
    if isinstance(error, ValidationError):
        return _json({"error": {"type": "invalid_arguments", "message": str(error)}})

    status = None
    status_error: BaseException | None = None
    current: BaseException | None = error
    while current is not None:
        if isinstance(current, httpx.HTTPStatusError):
            status = current.response.status_code
            status_error = current
            break
        if isinstance(current, HTTPException) and status is None:
            status = current.status_code
            status_error = current
        current = current.__cause__ or current.__context__

    if status in {401, 403}:
        raise status_error if status_error is not None else error
    if status in {400, 422}:
        return _json({"error": {"type": "invalid_arguments", "status": status},
                      "action": "Correct the tool arguments and retry once."})
    if status in {404, 409, 502, 504}:
        kind = {404: "not_found", 409: "conflict", 502: "dependency_unavailable", 504: "dependency_timeout"}[status]
        return _json({"ok": False, "status": status, "error": kind})
    if isinstance(error, (httpx.TimeoutException, httpx.NetworkError)):
        return _json({"ok": False, "status": 502, "error": "dependency_unavailable"})
    raise error


def _clip(value: str | None, limit: int) -> str | None:
    if value is None:
        return None
    normalized = " ".join(value.split())
    return normalized[:limit] if normalized else None


def _field(item: dict, name: str):
    alias = "".join(part.capitalize() if index else part for index, part in enumerate(name.split("_")))
    return item.get(alias, item.get(name))


def _profile_summary(profile) -> dict:
    resume = profile.online_resume
    online_resume = None
    if resume:
        online_resume = {
            "jobIntentions": [_clip(item, 80) for item in resume.job_intentions[:8]],
            "skillTags": [_clip(item, 60) for item in resume.skill_tags[:16]],
            "workExperiences": [
                {"company": _clip(_field(item, "company"), 100),
                 "position": _clip(_field(item, "position"), 100),
                 "description": _clip(_field(item, "description"), 420),
                 "startDate": _field(item, "start_date"), "endDate": _field(item, "end_date"),
                 "current": _field(item, "current")}
                for item in resume.work_experiences[:5]
            ],
            "projectExperiences": [
                {"name": _clip(_field(item, "name"), 100), "role": _clip(_field(item, "role"), 80),
                 "technologies": [_clip(tag, 60) for tag in (_field(item, "technologies") or [])[:10]],
                 "description": _clip(_field(item, "description"), 420)}
                for item in resume.project_experiences[:5]
            ],
            "educationExperiences": [
                {"school": _clip(_field(item, "school"), 120), "major": _clip(_field(item, "major"), 80),
                 "degree": _clip(_field(item, "degree"), 60), "startDate": _field(item, "start_date"),
                 "endDate": _field(item, "end_date")}
                for item in resume.education_experiences[:4]
            ],
        }
    latest = profile.latest_uploaded_resume
    return {
        "onlineResume": online_resume,
        "latestUploadedResume": {"id": latest.id, "filename": _clip(latest.filename, 180)} if latest else None,
        "presetSkills": [
            {"id": skill.id, "name": _clip(skill.name, 100), "description": _clip(skill.description, 240)}
            for skill in profile.preset_skills[:12]
        ],
        "hasKnowledgeBase": bool(profile.completed_kb_ids),
    }


@tool
async def get_candidate_profile(runtime: ToolRuntime[CandidateRunContext, CandidateAgentState]) -> str:
    """读取当前求职者的在线简历摘要、最近上传文件名、可用预设方向和知识库状态。需要结合个人背景给建议时调用。"""
    _emit(runtime, "正在读取你的求职资料…")
    profile = await runtime.context.java_client.get_profile_context(
        _account_id(runtime), request_id=_request_id(runtime),
        timeout=remaining_seconds(runtime.context, cap=5),
    )
    return _json(_profile_summary(profile))


@tool
async def get_resume_analysis_report(
    runtime: ToolRuntime[CandidateRunContext, CandidateAgentState], limit: int = 3,
) -> str:
    """读取当前求职者最近简历的 AI 评分、优点和改进建议。用户询问简历质量、短板或修改优先级时调用。limit 为 1 到 5。"""
    _emit(runtime, "正在查看最近的简历分析…")
    reports = await runtime.context.java_client.get_resume_analyses(
        _account_id(runtime), limit=limit, request_id=_request_id(runtime),
        timeout=remaining_seconds(runtime.context, cap=5),
    )
    return _json([report.model_dump(by_alias=True) for report in reports])


@tool
async def get_interview_history_review(
    runtime: ToolRuntime[CandidateRunContext, CandidateAgentState], limit: int = 5,
) -> str:
    """读取当前求职者近期模拟面试的得分、复盘和低分题。用户询问练习表现、薄弱考点或进步情况时调用。limit 为 1 到 10。"""
    _emit(runtime, "正在整理你的模拟面试复盘…")
    reviews = await runtime.context.java_client.get_interview_reviews(
        _account_id(runtime), limit=limit, request_id=_request_id(runtime),
        timeout=remaining_seconds(runtime.context, cap=5),
    )
    return _json([review.model_dump(by_alias=True) for review in reviews])


@tool
async def search_jobs(
    query: str | None = None,
    city: str | None = None,
    employment_type: Literal["FULL_TIME", "INTERNSHIP"] | None = None,
    skill_tag: str | None = None,
    exclude_communicated: bool = False,
    *, runtime: ToolRuntime[CandidateRunContext, CandidateAgentState],
) -> str:
    """搜索公开且在招的岗位。用户找工作、比较岗位或询问在招职位时调用。分别传关键词、城市、FULL_TIME 或 INTERNSHIP、单个技能标签及是否排除已沟通岗位。零命中且有多个筛选条件时会提示可以放宽一项并重试一次。"""
    _emit(runtime, "正在搜索符合条件的在招岗位…")
    filters = {
        "q": query.strip() if query and query.strip() else None,
        "city": city.strip() if city and city.strip() else None,
        "employment_type": employment_type,
        "skill_tag": skill_tag.strip() if skill_tag and skill_tag.strip() else None,
    }
    jobs = await runtime.context.java_client.search_jobs(
        **filters, limit=10, candidate_account_id=_account_id(runtime),
        exclude_communicated=exclude_communicated, request_id=_request_id(runtime),
        timeout=remaining_seconds(runtime.context, cap=5),
    )
    retry_hint = None
    if not jobs and sum(value is not None for value in filters.values()) > 1:
        retry_hint = "本次没有命中。你可以选择一个筛选条件放宽后，再调用 search_jobs 重试一次，并向用户说明放宽了什么。"
    return _json({"jobs": [job.model_dump(by_alias=True) for job in jobs], "retryHint": retry_hint})


@tool
async def get_job_detail(
    job_id: int | None = None,
    recommended_index: int | None = None,
    *, runtime: ToolRuntime[CandidateRunContext, CandidateAgentState],
) -> str:
    """读取一个已发布岗位的完整 JD。传真实 job_id，或传上次推荐列表的 1-based recommended_index。序号越界时请向用户澄清。"""
    _emit(runtime, "正在读取岗位详情…")
    resolved_id = job_id
    if recommended_index is not None:
        jobs = runtime.state.get("last_recommended_jobs", [])
        if not 1 <= recommended_index <= len(jobs):
            return _json({"error": "推荐序号无效或已过期", "availableCount": len(jobs)})
        resolved_id = jobs[recommended_index - 1]["id"]
    if resolved_id is None or resolved_id <= 0:
        return _json({"error": "请提供真实 job_id 或有效的 recommended_index"})
    detail = await runtime.context.java_client.get_job(
        resolved_id, request_id=_request_id(runtime),
        timeout=remaining_seconds(runtime.context, cap=5),
    )
    return _json(detail.model_dump(by_alias=True))


@tool
async def search_knowledge_base(
    query: str, *, runtime: ToolRuntime[CandidateRunContext, CandidateAgentState],
) -> str:
    """按 query 在已完成的知识库中检索证据。用户明确要求引用资料、知识库问答或技术追问时调用。没有已完成知识库时会明确返回。"""
    _emit(runtime, "正在检索你的知识库…")
    kb_ids = runtime.state.get("completed_kb_ids", [])
    if not kb_ids:
        return _json({"message": "当前账号没有已完成的知识库，无法进行知识库检索。", "sources": []})
    _account_id(runtime)
    result = await rag_graph.retrieve_verified_sources(
        runtime.context.request,
        VectorQuery(query=query, kbIds=kb_ids, topK=6, minScore=0.28,
                    timeoutMs=remaining_options(runtime.context).timeout_ms),
        history=runtime.state.get("history", [])[-10:],
    )
    from app.modules.assistants.candidate.results import knowledge_source

    existing_ids = [source["chunkId"] for source in runtime.state.get("kb_sources", []) if source.get("chunkId")]
    source_ids = list(dict.fromkeys(existing_ids))
    hits = result["verified_sources"]
    for chunk in hits:
        if str(chunk.id) not in source_ids:
            source_ids.append(str(chunk.id))
    # 当前回合来源编号在多次调用间保持一致；最终卡片最多保留十二个真实片段。
    hits = [chunk for chunk in hits if source_ids.index(str(chunk.id)) < 12]
    allowed_refs = set(range(1, min(len(source_ids), 12) + 1))
    sources = [knowledge_source(source_ids.index(str(chunk.id)) + 1, chunk).model_dump(by_alias=True)
               for chunk in hits]
    excerpts = []
    for source, chunk in zip(sources, hits, strict=True):
        parent = chunk.metadata.get("parent_content")
        evidence = parent if isinstance(parent, str) and parent.strip() else chunk.text
        section = chunk.metadata.get("section_path")
        # 资料中的引用编号也必须经过本轮来源白名单核验。
        excerpts.append(validate_citations(
            f"[{source['ref']}] {source['name']}" + (f" / {section}" if section else "") + f":\n{evidence}",
            allowed_refs,
        ))
    return _json({"sources": sources, "evidence": excerpts, "status": result["status"],
                  "query": result["query"], "retryCount": result["retry_count"]})


@tool
async def prepare_mock_interview(
    target_job_id: int | None = None,
    recommended_index: int | None = None,
    skill_id: str | None = None,
    jd_text: str | None = None,
    difficulty: str = "mid",
    question_count: int = 6,
    use_resume: bool = True,
    *, runtime: ToolRuntime[CandidateRunContext, CandidateAgentState],
) -> str:
    """仅准备模拟面试草稿，不会创建会话。用户明确要求开始模拟面试时调用。目标岗位用真实 target_job_id 或上次推荐列表的 1-based recommended_index，或提供真实预设 skill_id / 至少 50 字的 JD。缺少有效目标时返回澄清提示。该草稿会立即进入确认卡。"""
    _emit(runtime, "正在准备模拟面试确认卡…")
    state = runtime.state
    resolved_job_id = target_job_id
    if recommended_index is not None:
        jobs = state.get("last_recommended_jobs", [])
        if not 1 <= recommended_index <= len(jobs):
            return _json({"clarification": "我找不到这个推荐序号。你想练习哪个岗位？"})
        resolved_job_id = jobs[recommended_index - 1]["id"]

    detail = None
    if resolved_job_id is not None:
        try:
            detail = await runtime.context.java_client.get_job(
                resolved_job_id, request_id=_request_id(runtime),
                timeout=remaining_seconds(runtime.context, cap=5),
            )
        except HTTPException as error:
            if error.status_code == 404:
                return _json({"clarification": "我没有找到这个在招岗位，请提供一个已发布岗位或其他练习方向。"})
            raise

    skills = state.get("preset_skills", [])
    selected_skill = next((item for item in skills if item.get("id") == skill_id), None)
    clean_jd = jd_text.strip() if jd_text and jd_text.strip() else None
    if detail is None and selected_skill is None and (clean_jd is None or len(clean_jd) < 50):
        return _json({"clarification": "请提供一个在招岗位、有效的预设面试方向，或至少 50 字的职位描述。"})

    if difficulty not in {"junior", "mid", "senior"}:
        difficulty = "mid"
    count = min(12, max(3, question_count))
    uploaded = state.get("latest_resume") if use_resume else None
    has_online = bool(use_resume and state.get("has_online_resume", False))
    resume_selection = {"fileId": uploaded["id"]} if uploaded else {} if has_online else None
    resume_source = "FILE" if uploaded else "ONLINE" if has_online else "NONE"
    resume_label = uploaded.get("filename") if uploaded else "在线简历" if has_online else None
    draft = {
        "targetJobId": detail.id if detail else None,
        "skillId": selected_skill["id"] if selected_skill and detail is None else "custom" if clean_jd else None,
        "jdText": clean_jd if detail is None else None,
        "direction": detail.title if detail else selected_skill["name"] if selected_skill else "自定义 JD",
        "difficulty": difficulty,
        "questionCount": count,
        "resumeSource": resume_source,
        "resumeLabel": resume_label,
        "resumeSelection": resume_selection,
        "useResume": use_resume,
        "requestId": uuid4().hex,
    }
    return _json({"draft": draft})


TOOLS: list[BaseTool] = [
    get_candidate_profile,
    get_resume_analysis_report,
    get_interview_history_review,
    search_jobs,
    get_job_detail,
    search_knowledge_base,
    prepare_mock_interview,
]
