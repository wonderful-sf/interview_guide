"""负责归并工具结果、知识来源引用及求职推荐卡片。"""
from __future__ import annotations
import json
import re
from typing import Any
from langchain_core.messages import AIMessage, ToolMessage
from langgraph.runtime import Runtime
from langgraph.types import Overwrite
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.candidate.streaming import _message_text, _near_deadline
from app.modules.assistants.schemas import AssistantCard, JobSummary, KnowledgeSource


def _tool_signature(call: dict) -> str:
    return call["name"] + ":" + json.dumps(call.get("args", {}), sort_keys=True, ensure_ascii=False,
                                             separators=(",", ":"), default=str)


def _tool_content(message: ToolMessage) -> str:
    return _message_text(message.content)


def capture_tool_results_node(
    state: CandidateAgentState, runtime: Runtime[CandidateRunContext],
) -> CandidateAgentState:
    messages = state.get("turn_messages", [])
    if len(messages) < 2 or not isinstance(messages[-1], ToolMessage):
        return {}
    assistant = next((message for message in reversed(messages[:-1])
                      if isinstance(message, AIMessage) and message.tool_calls), None)
    if assistant is None:
        return {}
    by_id = {message.tool_call_id: message for message in messages if isinstance(message, ToolMessage)}
    jobs = {item.get("id"): item for item in state.get("found_jobs", []) if item.get("id") is not None}
    viewed_job_ids = set(state.get("viewed_job_ids", []))
    report_resume_ids = set(state.get("report_resume_ids", []))
    sources: dict[str, dict] = {}
    used_refs: set[int] = set()

    def next_source_ref() -> int | None:
        return next((index for index in range(1, 13) if index not in used_refs), None)

    # 已有引用编号优先保留，避免新片段占用先前来源的编号。
    pending_existing = []
    for source in state.get("kb_sources", []):
        chunk_id = str(source.get("chunkId") or "")
        if not chunk_id or chunk_id in sources or len(sources) >= 12:
            continue
        item = dict(source)
        match = re.fullmatch(r"S([1-9][0-9]*)", str(item.get("ref", "")))
        ref_number = int(match[1]) if match and int(match[1]) <= 12 else None
        if ref_number is not None and ref_number not in used_refs:
            item["ref"] = f"S{ref_number}"
            used_refs.add(ref_number)
            sources[chunk_id] = item
        else:
            pending_existing.append((chunk_id, item))
    for chunk_id, item in pending_existing:
        if len(sources) >= 12:
            break
        ref_number = next_source_ref()
        if ref_number is None:
            break
        item["ref"] = f"S{ref_number}"
        used_refs.add(ref_number)
        sources[chunk_id] = item

    parsed_results: dict[str, dict] = {}
    for call in assistant.tool_calls:
        if call["name"] != "search_knowledge_base":
            continue
        tool_message = by_id.get(call["id"])
        if tool_message is None:
            continue
        try:
            result = json.loads(_tool_content(tool_message))
        except (TypeError, json.JSONDecodeError):
            continue
        if not isinstance(result, dict):
            continue
        parsed_results[call["id"]] = result
        result_sources = result.get("sources", [])
        if not isinstance(result_sources, list):
            result_sources = []
        result["sources"] = result_sources
        for source in result_sources:
            if not isinstance(source, dict):
                continue
            chunk_id = str(source.get("chunkId") or "")
            if not chunk_id or chunk_id in sources or len(sources) >= 12:
                continue
            ref_number = next_source_ref()
            if ref_number is None:
                continue
            item = {**source, "chunkId": chunk_id, "ref": f"S{ref_number}"}
            used_refs.add(ref_number)
            sources[chunk_id] = item

    rewritten_content: dict[str, str] = {}
    for call in assistant.tool_calls:
        if call["name"] != "search_knowledge_base" or call["id"] not in parsed_results:
            continue
        result = parsed_results[call["id"]]
        local_refs = {
            str(source.get("ref")): str(source.get("ref"))
            for source in state.get("kb_sources", [])
            if re.fullmatch(r"S[1-9][0-9]*", str(source.get("ref", "")))
        }
        included_local_refs: set[str] = set()
        excluded_local_refs: set[str] = set()
        seen_chunks: set[str] = set()
        rewritten_sources = []
        for source in result.get("sources", []):
            if not isinstance(source, dict):
                continue
            chunk_id = str(source.get("chunkId") or "")
            old_ref = str(source.get("ref", ""))
            canonical = sources.get(chunk_id)
            if canonical is None:
                if re.fullmatch(r"S[1-9][0-9]*", old_ref):
                    excluded_local_refs.add(old_ref)
                continue
            if re.fullmatch(r"S[1-9][0-9]*", old_ref):
                local_refs[old_ref] = canonical["ref"]
                included_local_refs.add(old_ref)
            if chunk_id not in seen_chunks:
                rewritten_sources.append({**source, **canonical})
                seen_chunks.add(chunk_id)
        result["sources"] = rewritten_sources
        evidence = result.get("evidence", [])
        rewritten_evidence = []
        if isinstance(evidence, list):
            citation_pattern = re.compile(r"\[S([0-9]+)\]")
            for excerpt in evidence:
                if not isinstance(excerpt, str):
                    continue
                owner = re.match(r"^\s*\[S([1-9][0-9]*)\]", excerpt)
                if owner is None or f"S{owner[1]}" not in included_local_refs:
                    continue
                citations = list(citation_pattern.finditer(excerpt))
                if any(f"S{match[1]}" not in local_refs or f"S{match[1]}" in excluded_local_refs
                       for match in citations):
                    continue
                rewritten_evidence.append(citation_pattern.sub(
                    lambda match: f"[{local_refs['S' + match[1]]}]", excerpt,
                ))
        result["evidence"] = rewritten_evidence
        rewritten_content[call["id"]] = json.dumps(result, ensure_ascii=False)

    rewritten_messages = [
        message.model_copy(update={"content": rewritten_content[message.tool_call_id]})
        if isinstance(message, ToolMessage) and message.tool_call_id in rewritten_content else message
        for message in messages
    ]
    rewritten_by_id = {message.tool_call_id: message for message in rewritten_messages
                       if isinstance(message, ToolMessage)}
    used_tools = list(state.get("used_tools", []))
    signatures = list(state.get("tool_call_signatures", []))
    observations = list(state.get("tool_observations", []))
    draft = state.get("interview_draft")
    need_clarification = False
    clarification = None

    for call in assistant.tool_calls:
        name = call["name"]
        signature = _tool_signature(call)
        signatures.append(signature)
        if name not in used_tools:
            used_tools.append(name)
        tool_message = rewritten_by_id.get(call["id"])
        if tool_message is None:
            continue
        content = _tool_content(tool_message)
        observations.append({"tool": name, "result": content[:1800]})
        try:
            result = json.loads(content)
        except (TypeError, json.JSONDecodeError):
            continue
        if isinstance(result, dict) and result.get("ok") is False:
            continue
        if isinstance(result, dict) and isinstance(result.get("error"), str):
            need_clarification = True
            clarification = result["error"]
            continue
        if name == "search_jobs" and isinstance(result, dict):
            for job in result.get("jobs", []):
                if isinstance(job, dict) and isinstance(job.get("id"), int):
                    jobs[job["id"]] = job
        elif name == "get_job_detail" and isinstance(result, dict):
            job_id = result.get("id", result.get("jobId"))
            if isinstance(job_id, int):
                viewed_job_ids.add(job_id)
        elif name == "get_resume_analysis_report" and isinstance(result, list):
            report_resume_ids.update(item.get("resumeId") for item in result
                                     if isinstance(item, dict) and isinstance(item.get("resumeId"), int))
        elif name == "search_knowledge_base" and isinstance(result, dict):
            for source in result.get("sources", []):
                if isinstance(source, dict) and source.get("chunkId"):
                    sources[source["chunkId"]] = source
        elif name == "prepare_mock_interview" and isinstance(result, dict):
            if isinstance(result.get("draft"), dict):
                draft = result["draft"]
            if isinstance(result.get("clarification"), str):
                need_clarification = True
                clarification = result["clarification"]

    return {
        "found_jobs": list(jobs.values())[:10],
        "viewed_job_ids": sorted(viewed_job_ids),
        "report_resume_ids": sorted(report_resume_ids),
        "kb_sources": list(sources.values())[:12],
        "used_tools": used_tools,
        "tool_steps": state.get("tool_steps", 0) + len(assistant.tool_calls),
        "tool_call_signatures": signatures,
        "tool_observations": observations[-6:],
        "turn_messages": Overwrite(rewritten_messages),
        "interview_draft": draft,
        "need_clarification": need_clarification,
        "clarify_question": clarification,
        "force_answer": _near_deadline(runtime.context),
    }


def _job_card(job_data: dict) -> dict:
    job = JobSummary.model_validate(job_data)
    salary = "薪资面议" if job.salary_negotiable else (
        f"{job.salary_min:g}–{job.salary_max:g} 元/月"
        if job.salary_min is not None and job.salary_max is not None else "薪资未标明"
    )
    meta: dict[str, Any] = {
        "jobId": job.id, "missingSkills": [], "communicated": job.communicated,
    }
    if job.conversation_id is not None:
        meta["conversationId"] = job.conversation_id
    return AssistantCard(
        type="JOB_RECOMMENDATION", title=job.title, subtitle=f"{job.city} · {salary}",
        summary=job.description[:240], url=f"/jobs/{job.id}", action_label="查看岗位", meta=meta,
    ).model_dump(by_alias=True, exclude_none=True)


def knowledge_source(index: int, chunk: Any) -> KnowledgeSource:
    metadata = chunk.metadata
    kb_id = str(metadata.get("kb_id") or metadata.get("source_kb_id") or "")
    return KnowledgeSource(
        ref=f"S{index}", chunk_id=str(chunk.id), kb_id=int(kb_id) if kb_id.isdecimal() else None,
        name=" ".join(str(metadata.get("source_name") or "知识库片段").split()),
        filename=metadata.get("source_filename"), excerpt=chunk.text[:240],
    )
