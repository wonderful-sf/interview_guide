"""共享来源检索子图：改写 → 混合召回/精排 → 审查 → 至多两次修正重搜。

Wave3 唯一接入点为 retrieve_verified_sources(request, options, history=[])。
options 使用 VectorQuery；结果包含 verified_sources/status/query/retry_count。
verified_sources 是 VectorChunk 列表，text 为小块，metadata.parent_content 为父块上下文。
status 为 verified / no_relevant_sources / grading_unavailable；审查失败不冒称已验证。
本模块不生成答案、不持久化会话、不自行扩大 kbIds 授权范围。
"""

import json
from asyncio import timeout
from dataclasses import dataclass
from pathlib import Path
from time import monotonic
from typing import Literal, TypedDict

from fastapi import HTTPException, Request
from langchain_core.messages import HumanMessage, SystemMessage
from langgraph.graph import END, START, StateGraph
from langgraph.runtime import Runtime

from app.common.error_logging import log
from app.core.generation import complete_text, structured_result
from app.modules.knowledgebase import vectors
from app.modules.knowledgebase.vector_schemas import DocumentGrades, VectorChunk, VectorQuery
from app.modules.providers.repository import ProviderFailure

PROMPTS = Path(__file__).with_name("prompts")
REWRITE = (PROMPTS / "crag-rewrite.st").read_text(encoding="utf-8")
REFORMULATE = (PROMPTS / "crag-reformulate.st").read_text(encoding="utf-8")
GRADE = (PROMPTS / "crag-grade.st").read_text(encoding="utf-8")


class RetrievalResult(TypedDict):
    verified_sources: list[VectorChunk]
    status: Literal["verified", "no_relevant_sources", "grading_unavailable"]
    query: str
    retry_count: int


class CragState(RetrievalResult, total=False):
    original_query: str
    history: list[dict[str, str]]
    queries: list[str]
    candidates: list[VectorChunk]


@dataclass(frozen=True)
class CragContext:
    request: Request
    options: VectorQuery
    deadline: float

    def remaining_options(self, **updates) -> VectorQuery:
        remaining = self.deadline - monotonic()
        if remaining <= 0:
            raise HTTPException(status_code=504, detail="知识库来源检索超时")
        return self.options.model_copy(update={"timeout_ms": max(1, int(remaining * 1000)), **updates})


def _recoverable(error: HTTPException | ProviderFailure) -> bool:
    status = error.status_code if isinstance(error, HTTPException) else error.status
    return status in (404, 429, 500, 502, 503, 504)


async def _query_text(context: CragContext, system: str, payload: dict, fallback: str) -> str:
    try:
        value = await complete_text(context.request, context.remaining_options(), [
            SystemMessage(content=system),
            HumanMessage(content=json.dumps(payload, ensure_ascii=False)),
        ], tier="fast")
        # 只接受有界单行查询；不把推理过程、空响应或长篇回答用于检索。
        value = value.strip()
        return value if value and "\n" not in value and len(value) <= 1000 else fallback
    except (HTTPException, ProviderFailure) as error:
        if not _recoverable(error):
            raise
        log.warning("CRAG query rewrite unavailable; preserving the prior query")
        return fallback


async def rewrite_query(state: CragState, runtime: Runtime[CragContext]) -> dict:
    original = state["original_query"]
    query = original
    if state["history"] and not runtime.context.options.skipRewrite:
        query = await _query_text(runtime.context, REWRITE, {
            "question": original, "history": state["history"],
        }, original)
    return {"query": query, "queries": [query]}


async def hybrid_retrieve_rerank(state: CragState, runtime: Runtime[CragContext]) -> dict:
    context = runtime.context
    options = context.remaining_options(query=state["query"], topK=min(context.options.topK, 6))
    # Top-20 RRF 候选 → 可选精排 → Top-6；未配置精排同样返回 RRF 前六项。
    hits = await vectors.search(context.request, options)
    return {"candidates": hits.chunks[:min(context.options.topK, 6)]}


async def grade_documents(state: CragState, runtime: Runtime[CragContext]) -> dict:
    if not state["candidates"]:
        return {"verified_sources": [], "status": "no_relevant_sources"}
    context = runtime.context
    try:
        result = await structured_result(context.request, context.remaining_options(), GRADE, json.dumps({
            "question": state["original_query"], "resolved_query": state["query"],
            "documents": [{
                "id": str(chunk.id), "text": chunk.text,
                "section_path": chunk.metadata.get("section_path", ""),
                "parent_content": str(chunk.metadata.get("parent_content", ""))[:12000],
            } for chunk in state["candidates"]],
        }, ensure_ascii=False), DocumentGrades, tier="fast")
    except (HTTPException, ProviderFailure) as error:
        if not _recoverable(error):
            raise
        log.warning("CRAG document grading unavailable; returning no verified sources")
        return {"verified_sources": [], "status": "grading_unavailable"}
    # 白名单匹配，不信任模型生成的未知 ID；重复或互相矛盾的判定按不通过处理。
    accepted = {grade.id for grade in result.grades if grade.relevant}
    rejected = {grade.id for grade in result.grades if not grade.relevant}
    sources = [chunk for chunk in state["candidates"] if chunk.id in accepted - rejected]
    return {"verified_sources": sources, "status": "verified" if sources else "no_relevant_sources"}


def after_grade(state: CragState) -> str:
    if state["status"] == "no_relevant_sources" and state["retry_count"] < 2:
        return "reformulate_query"
    return END


async def reformulate_query(state: CragState, runtime: Runtime[CragContext]) -> dict:
    query = await _query_text(runtime.context, REFORMULATE, {
        "question": state["original_query"], "resolved_query": state["queries"][0],
        "previous_queries": state["queries"],
    }, state["query"])
    return {"query": query, "queries": [*state["queries"], query], "retry_count": state["retry_count"] + 1}


def build_crag_graph():
    graph = StateGraph(CragState, context_schema=CragContext)
    graph.add_node("rewrite_query", rewrite_query)
    graph.add_node("hybrid_retrieve_rerank", hybrid_retrieve_rerank)
    graph.add_node("grade_documents", grade_documents)
    graph.add_node("reformulate_query", reformulate_query)
    graph.add_edge(START, "rewrite_query")
    graph.add_edge("rewrite_query", "hybrid_retrieve_rerank")
    graph.add_edge("hybrid_retrieve_rerank", "grade_documents")
    graph.add_conditional_edges("grade_documents", after_grade, {
        "reformulate_query": "reformulate_query", END: END,
    })
    graph.add_edge("reformulate_query", "hybrid_retrieve_rerank")
    return graph.compile()


_GRAPH = build_crag_graph()


async def retrieve_verified_sources(
    request: Request, options: VectorQuery, history: list[dict[str, str]] | None = None,
) -> RetrievalResult:
    """在整轮超时预算内返回来源与状态；history 省略时使用 options.history。

    history 可传 role/content 消息或 question/answer 历史轮次；最多取最近十项。
    404/429/5xx 改写失败保留原问，审查失败返回 grading_unavailable；鉴权错误、
    检索失败和向量空间 409 直接上抛，由现有调用者处理，避免错误地静默换空间。
    """
    context = CragContext(request, options, monotonic() + options.timeout_seconds)
    try:
        async with timeout(options.timeout_seconds):
            result = await _GRAPH.ainvoke({
                "original_query": options.query, "history": (options.history if history is None else history)[-10:],
                "query": options.query, "queries": [], "retry_count": 0,
                "verified_sources": [], "status": "no_relevant_sources", "candidates": [],
            }, context=context)
        return {key: result[key] for key in ("verified_sources", "status", "query", "retry_count")}
    except TimeoutError as error:
        raise HTTPException(status_code=504, detail="知识库来源检索超时") from error
