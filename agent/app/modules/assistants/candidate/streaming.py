"""负责求职助手的模型流式调用、时限判断与输出安全校验。"""
from __future__ import annotations
import re
from time import monotonic
from typing import Any
from fastapi import HTTPException
from langchain_core.messages import AIMessage, AIMessageChunk, HumanMessage
from langchain_core.messages.utils import message_chunk_to_message
from langgraph.types import StreamWriter
from app.core.generation import generation_timeout
from app.core.guardrails import filter_entity_ids, redact_value, validate_citations
from app.modules.assistants.memory import bounded_model_context
from app.modules.assistants.candidate.state import CandidateRunContext, remaining_options, remaining_seconds
from app.modules.assistants.candidate.tools import TOOLS

FORCE_ANSWER_THRESHOLD_SECONDS = 15.0
AnyMessageLike = AIMessage | AIMessageChunk


def _near_deadline(context: CandidateRunContext) -> bool:
    return context.deadline_at - monotonic() <= FORCE_ANSWER_THRESHOLD_SECONDS


def _message_text(content: Any) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "".join(block.get("text", "") for block in content if isinstance(block, dict))
    return ""


def _has_tool_calls(message: AnyMessageLike) -> bool:
    return bool(getattr(message, "tool_calls", None) or getattr(message, "tool_call_chunks", None))


async def _stream_model(
    model: Any, messages: list[Any], writer: StreamWriter, context: CandidateRunContext, *, bind_tools: bool,
    output_guard=None,
) -> tuple[AIMessage, str]:
    if bind_tools:
        model = model.bind_tools(TOOLS)
    async def consume(request_messages: list[Any]) -> tuple[AIMessage, str, list[str]]:
        bounded = await bounded_model_context(context.request, remaining_options(context), request_messages)
        accumulated: AIMessageChunk | AIMessage | None = None
        answer_parts: list[str] = []
        async with generation_timeout(remaining_options(context)):
            async for chunk in model.astream(bounded):
                if not isinstance(chunk, (AIMessageChunk, AIMessage)):
                    continue
                if accumulated is None:
                    accumulated = chunk
                elif isinstance(accumulated, AIMessageChunk) and isinstance(chunk, AIMessageChunk):
                    accumulated = accumulated + chunk
                else:
                    accumulated = chunk
                text = _message_text(chunk.content)
                if text:
                    answer_parts.append(text)
        if accumulated is None:
            raise HTTPException(status_code=502, detail="模型未返回有效回复")
        parsed = message_chunk_to_message(accumulated) if isinstance(accumulated, AIMessageChunk) else accumulated
        # 保留并脱敏格式错误的调用详情，用于有限修复判断。
        parsed = redact_value(parsed)
        return parsed, "".join(answer_parts), answer_parts

    message, answer, answer_parts = await consume(messages)
    if not message.tool_calls and not answer.strip():
        invalid_calls = getattr(message, "invalid_tool_calls", None)
        if bind_tools and invalid_calls and remaining_seconds(context) > 3.0:
            names = ", ".join(str(call.get("name") or "未知工具")[:80] for call in invalid_calls[:5])
            repair = HumanMessage(content=(
                f"上次工具调用格式无效（工具：{names[:240]}）。请严格使用合法 JSON 重新发起工具调用，"
                "所有键名和字符串值都必须使用双引号；也可以直接用中文回答。"
            ))
            # 不携带格式错误的 AI 消息；兼容接口要求工具调用与 ToolMessage 匹配。
            message, answer, answer_parts = await consume([*messages, repair])
        if not message.tool_calls and not answer.strip():
            raise HTTPException(status_code=502, detail="模型未返回有效回复")
    if message.tool_calls:
        return message, ""
    # 整段结束后才确认文本属于答案，避免泄漏转工具前的过渡文本或断流半句。
    safe_answer = output_guard(answer) if output_guard else redact_value(answer)
    if safe_answer != answer:
        answer = safe_answer
        answer_parts = [safe_answer] if safe_answer else []
        message = message.model_copy(update={"content": safe_answer})
    for text in answer_parts:
        writer({"event": "chunk", "text": text})
    return message, answer


def guarded_answer(text: str, state: dict) -> str:
    """实体 ID 和知识引用只能来自可信工具结果。"""
    job_ids = {item.get("id") for field in ("found_jobs", "last_recommended_jobs", "published_jobs")
               for item in state.get(field, [])} - {None}
    job_ids.update(state.get("viewed_job_ids", []))
    candidate_ids = {item.get("candidate_account_id", item.get("id"))
                     for field in ("found_candidates", "last_recommended_candidates")
                     for item in state.get(field, [])} - {None}
    latest_resume = state.get("latest_resume") or {}
    resume_ids = {latest_resume.get("id"), latest_resume.get("resumeId")} - {None}
    resume_ids.update(state.get("report_resume_ids", []))
    allowed = {"job": job_ids, "candidate": candidate_ids,
               "account": {state.get("account_id")}, "resume": resume_ids}
    text = re.sub(r"(?<![\w])(candidate|job|resume|account)[_-]?id\s*[:=]?\s*(\d+)(?!\w)",
        lambda match: filter_entity_ids(match.group(0), allowed[match.group(1).lower()]),
        redact_value(text), flags=re.I)
    text = validate_citations(text, len(state.get("kb_sources", [])))
    return re.sub(r"/(jobs/|hr/resumes\?candidate=)(\d+)",
        lambda match: match.group(0) if int(match.group(2)) in
        (job_ids if match.group(1) == "jobs/" else candidate_ids) else "", text)
