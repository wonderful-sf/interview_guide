import json
import math
import os
import re
from asyncio import timeout, to_thread
from time import monotonic
from uuid import uuid4

import psycopg
from fastapi import HTTPException, Request
from langchain_text_splitters import RecursiveCharacterTextSplitter
from openai import APITimeoutError, OpenAIError
from psycopg.types.json import Jsonb

from app.common.error_logging import log
from app.core.database import async_connection, connect
from app.core.model_client import EmbeddingConnection, TimedCall, embedding_model
from app.modules.knowledgebase.vector_schemas import SplitRequest, StoredChunks, VectorBatch, VectorChunk, VectorChunks, VectorQuery
from app.modules.providers.repository import embedding_space

MAX_PARENT_CONTEXT_CHARS = 4000


def _parent_context(section: str, child: str) -> str:
    """保留包含命中子块的章节上下文，并限制重复写入 JSONB 的体积。"""
    if len(section) <= MAX_PARENT_CONTEXT_CHARS:
        return section
    position = section.find(child)
    if position < 0:
        return section[:MAX_PARENT_CONTEXT_CHARS]
    window = MAX_PARENT_CONTEXT_CHARS - 2
    start = max(0, position - max(0, window - len(child)) // 2)
    end = min(len(section), start + window)
    start = max(0, end - window)
    excerpt = section[start:end]
    return ("…" if start else "") + excerpt + ("…" if end < len(section) else "")


def split_document(options: SplitRequest) -> VectorChunks:
    # 按 Markdown 标题切分章节，小块携带章节路径和所属章节上下文。
    splitter = RecursiveCharacterTextSplitter.from_tiktoken_encoder(
        encoding_name="cl100k_base",
        disallowed_special=(),
        chunk_size=options.chunkSize,
        chunk_overlap=options.chunkOverlap,
        separators=["\n\n", "\n", "。", "！", "？", "；", ". ", "! ", "? ", "; ", " ", ""],
        keep_separator="end",
    )
    sections: list[tuple[str, str]] = []
    headings: list[str] = []
    current: list[str] = []
    for line in options.text.splitlines():
        match = re.match(r"^(#{1,6})\s+(.+?)\s*#*\s*$", line)
        if match:
            if current:
                sections.append((" > ".join(headings), "\n".join(current).strip()))
                current = []
            level, title = len(match.group(1)), match.group(2).strip()
            headings = headings[:level - 1] + [title]
        current.append(line)
    if current:
        sections.append((" > ".join(headings), "\n".join(current).strip()))
    if not sections:
        sections = [("", options.text)]
    pieces = [
        (path, parent, piece)
        for path, parent in sections
        for piece in splitter.split_text(parent)
        if len(piece) > options.minChunkLengthToEmbed
    ]
    if len(pieces) > options.maxNumChunks:
        raise HTTPException(status_code=422, detail="知识库文档的分块数超过上限")

    parent = str(uuid4())
    metadata = {
        "source_kb_id": options.kbId,
        "source_name": options.sourceName,
        "source_filename": options.sourceFilename,
        "chunk_strategy": "langchain-recursive-v1",
        "parent_document_id": parent,
        "total_chunks": len(pieces),
    }
    ids = [uuid4() for _ in pieces]
    return VectorChunks(chunks=[
        VectorChunk(id=chunk_id, text=piece, metadata={
            **metadata, "chunk_index": index, "section_path": path[:1000],
            "parent_content": _parent_context(parent, piece),
            "previous_chunk_id": str(ids[index - 1]) if index else "",
            "next_chunk_id": str(ids[index + 1]) if index + 1 < len(ids) else "",
        })
        for index, (chunk_id, (path, parent, piece)) in enumerate(zip(ids, pieces, strict=True))
    ])


async def embed(
    request: Request, options: TimedCall, texts: list[str], connection: EmbeddingConnection | None = None
) -> list[list[float]]:
    # 文档分块和用户问题共用向量化入口。
    model = await embedding_model(request, options, connection)
    embeddings = await model.aembed_documents(texts)
    if len(embeddings) != len(texts) or any(
        len(vector) != model.dimensions or not all(map(math.isfinite, vector)) for vector in embeddings
    ):
        raise HTTPException(status_code=502, detail="向量模型未返回有效的 1024 维结果")
    return embeddings


def _write_batch(options: VectorBatch, embeddings: list[list[float]]) -> None:
    job_id = str(options.jobId)
    # 先写入临时分块，所有批次成功后由 Java 一次性替换正式索引。
    pending = {
        "source_kb_id": options.kbId,
        "kb_id": f"pending:{options.kbId}:{job_id}",
        "kb_target_id": options.kbId,
        "kb_vector_job_id": job_id,
        "kb_vector_attempt_id": options.attemptId,
    }
    rows = [
        (chunk.id, chunk.text, Jsonb({**chunk.metadata, **pending}), json.dumps(vector, allow_nan=False))
        for chunk, vector in zip(options.chunks, embeddings, strict=True)
    ]
    with connect() as connection, connection.cursor() as cursor:
        # 向量生成期间任务可能被回收，写入前在同一事务里确认执行权。
        owned = cursor.execute(
            "SELECT public.hireu_vector_attempt_active(%s, %s) AS active",
            (int(options.kbId), options.attemptId),
        ).fetchone()["active"]
        if not owned:
            raise HTTPException(status_code=409, detail="向量任务执行权已失效")
        cursor.executemany(
            """INSERT INTO vector_store (id, content, metadata, embedding)
               VALUES (%s, %s, %s, %s::public.vector) ON CONFLICT (id) DO NOTHING""",
            rows,
        )


async def _read_hits(options: VectorQuery, vector: list[float], version: int) -> VectorChunks:
    literal = json.dumps(vector, allow_nan=False)
    async with async_connection() as connection:
        # 版本检查和向量查询共用同一个数据库快照，避免混用切换前后的向量。
        await connection.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY")
        current_cursor = await connection.execute(
            "SELECT vector_space_version FROM public.llm_global_settings WHERE id = 1"
        )
        current = (await current_cursor.fetchone())["vector_space_version"]
        if current != version:
            raise HTTPException(status_code=409, detail="向量模型已切换，请重试检索")
        iterative_scan = os.environ.get("HNSW_ITERATIVE_SCAN", "").strip().lower()
        if iterative_scan in {"strict_order", "relaxed_order"}:
            await connection.execute(f"SET LOCAL hnsw.iterative_scan = '{iterative_scan}'")
        # 检索时排除已删除或正在重建的文档与尚未激活的分块。
        dense_cursor = await connection.execute(
            """SELECT id, content AS text, metadata, 1 - (embedding <=> %s::public.vector) AS score
               FROM vector_store
               WHERE metadata->>'kb_id' IN (
                   SELECT id::text FROM public.knowledge_bases
                   WHERE id = ANY(%s) AND vector_status = 'COMPLETED'
               )
                 AND NOT (metadata ? 'kb_vector_job_id')
                 AND (embedding <=> %s::public.vector) <= %s
               ORDER BY embedding <=> %s::public.vector
               LIMIT %s""",
            (literal, options.kbIds, literal, 1 - options.minScore, literal, 20),
        )
        dense = await dense_cursor.fetchall()
        extension_cursor = await connection.execute(
            """SELECT EXISTS (
                   SELECT 1 FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace
                   WHERE e.extname = 'pg_trgm' AND n.nspname = 'public'
               ) AS available"""
        )
        trgm_available = (await extension_cursor.fetchone())["available"]
        if trgm_available:
            sparse_cursor = await connection.execute(
                """SELECT id, content AS text, metadata,
                          GREATEST(
                              ts_rank_cd(to_tsvector('simple', content), plainto_tsquery('simple', %s)),
                              public.word_similarity(%s, content)
                          ) AS score
                   FROM vector_store
                   WHERE metadata->>'kb_id' IN (
                       SELECT id::text FROM public.knowledge_bases
                       WHERE id = ANY(%s) AND vector_status = 'COMPLETED'
                   )
                     AND NOT (metadata ? 'kb_vector_job_id')
                     AND (to_tsvector('simple', content) @@ plainto_tsquery('simple', %s)
                          OR %s OPERATOR(public.<%%) content)
                   ORDER BY score DESC, id
                   LIMIT %s""",
                (options.query, options.query, options.kbIds, options.query, options.query, 20),
            )
        else:
            sparse_cursor = await connection.execute(
                """SELECT id, content AS text, metadata,
                          ts_rank_cd(to_tsvector('simple', content), plainto_tsquery('simple', %s)) AS score
                   FROM vector_store
                   WHERE metadata->>'kb_id' IN (
                       SELECT id::text FROM public.knowledge_bases
                       WHERE id = ANY(%s) AND vector_status = 'COMPLETED'
                   )
                     AND NOT (metadata ? 'kb_vector_job_id')
                     AND to_tsvector('simple', content) @@ plainto_tsquery('simple', %s)
                   ORDER BY score DESC, id
                   LIMIT %s""",
                (options.query, options.kbIds, options.query, 20),
            )
        sparse = await sparse_cursor.fetchall()
    return _rrf(dense, sparse, 20)


def _rrf(dense: list[dict], sparse: list[dict], top_k: int, rank_constant: int = 60) -> VectorChunks:
    fused: dict[str, tuple[dict, float]] = {}
    for rows in (dense, sparse):
        for rank, row in enumerate(rows, start=1):
            key = str(row["id"])
            original, score = fused.get(key, (row, 0.0))
            fused[key] = (original, score + 1 / (rank_constant + rank))
    ranked = sorted(fused.values(), key=lambda item: (-item[1], str(item[0]["id"])))[:top_k]
    return VectorChunks(chunks=[
        VectorChunk.model_validate({**row, "score": score}) for row, score in ranked
    ])


async def _rerank(request: Request, query: str, chunks: VectorChunks, top_k: int, timeout_seconds: float) -> VectorChunks:
    base_url = os.environ.get("RERANK_BASE_URL", "").strip().rstrip("/")
    api_key, model = os.environ.get("RERANK_API_KEY", "").strip(), os.environ.get("RERANK_MODEL", "").strip()
    if not (base_url and api_key and model and chunks.chunks):
        return VectorChunks(chunks=chunks.chunks[:top_k])
    try:
        # 精排只占较小预算，超时后仍为原融合结果保留返回时间。
        rerank_timeout = min(3.0, timeout_seconds / 2)
        endpoint = base_url if base_url.endswith("/rerank") else f"{base_url}/rerank"
        async with timeout(rerank_timeout):
            response = await request.app.state.async_http.post(
                endpoint, headers={"Authorization": f"Bearer {api_key}"},
                json={"model": model, "query": query, "documents": [chunk.text for chunk in chunks.chunks],
                      "top_n": top_k}, timeout=rerank_timeout,
            )
        response.raise_for_status()
        results = response.json().get("results", [])
        ranked: dict[int, float] = {}
        for item in results:
            index = item.get("index")
            score = float(item.get("relevance_score", item.get("score", 0)))
            if type(index) is int and 0 <= index < len(chunks.chunks) and math.isfinite(score):
                ranked[index] = max(ranked.get(index, -math.inf), score)
        if len(ranked) < min(top_k, len(chunks.chunks)):
            raise ValueError("Invalid rerank result count")
        ordered = sorted(ranked, key=lambda index: (-ranked[index], index))[:top_k]
        return VectorChunks(chunks=[chunks.chunks[index].model_copy(update={"score": ranked[index]})
                                    for index in ordered])
    except Exception as error:
        # 供应商异常可能包含请求头/响应正文，不记录异常文本与 traceback。
        response = getattr(error, "response", None)
        status = getattr(response, "status_code", None)
        log.warning("Knowledge rerank failed; using RRF results (type=%s, status=%s)",
                    type(error).__name__, status if isinstance(status, int) else "unknown")
        return VectorChunks(chunks=chunks.chunks[:top_k])


async def write_batch(request: Request, options: VectorBatch) -> StoredChunks:
    try:
        async with timeout(options.timeout_seconds):
            embeddings = await embed(request, options, [chunk.text for chunk in options.chunks])
            await to_thread(_write_batch, options, embeddings)
            return StoredChunks(chunkCount=len(options.chunks))
    except (TimeoutError, APITimeoutError) as error:
        log.exception("Knowledge vector operation failed")
        raise HTTPException(status_code=504, detail="向量化超时") from error
    except (OpenAIError, psycopg.Error) as error:
        log.exception("Knowledge vector operation failed")
        raise HTTPException(status_code=502, detail="向量化或存储失败") from error


async def search(request: Request, options: VectorQuery) -> VectorChunks:
    try:
        async with timeout(options.timeout_seconds):
            deadline = monotonic() + options.timeout_seconds
            model, version = await to_thread(embedding_space)
            vector, = await embed(request, options, [options.query], model)
            hits = await _read_hits(options, vector, version)
            remaining = deadline - monotonic()
            if remaining < 0.05:
                return VectorChunks(chunks=hits.chunks[:options.topK])
            return await _rerank(request, options.query, hits, options.topK, remaining)
    except (TimeoutError, APITimeoutError) as error:
        log.exception("Knowledge vector operation failed")
        raise HTTPException(status_code=504, detail="向量检索超时") from error
    except (OpenAIError, psycopg.Error) as error:
        log.exception("Knowledge vector operation failed")
        raise HTTPException(status_code=502, detail="向量检索失败") from error
