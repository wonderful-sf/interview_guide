import json
import math
from asyncio import timeout, to_thread
from uuid import uuid4

import psycopg
import tiktoken
from fastapi import HTTPException, Request
from langsmith import tracing_context
from openai import APITimeoutError, OpenAIError
from psycopg.types.json import Jsonb

from app.core.database import connect
from app.core.model_client import EmbeddingConnection, TimedCall, embedding_model
from app.modules.knowledgebase.vector_schemas import SplitRequest, StoredChunks, VectorBatch, VectorChunk, VectorChunks, VectorQuery
from app.modules.providers.repository import embedding_space


def split_document(options: SplitRequest) -> VectorChunks:
    tokenizer = tiktoken.get_encoding("cl100k_base")
    tokens = tokenizer.encode_ordinary(options.text)
    marks = ["\n" if mark == "\\n" else mark for mark in options.punctuationMarks]
    pieces = []
    truncated = 0
    offset = 0
    while offset < len(tokens) and truncated < options.maxNumChunks:
        content, count = _decode_chunk(tokenizer, tokens, offset, options.chunkSize)
        if not content.strip():
            offset += count
            continue
        if offset + count < len(tokens):
            last_mark = max(content.rfind(mark) for mark in marks)
            if last_mark > options.minChunkSizeChars:
                prefix = content[:last_mark + 1]
                prefix_count = len(tokenizer.encode_ordinary(prefix))
                if prefix_count <= count and tokenizer.decode_bytes(tokens[offset:offset + prefix_count]) == prefix.encode():
                    content, count = prefix, prefix_count
        body = content.strip() if options.keepSeparator else _without_line_breaks(content)
        if len(body) > options.minChunkLengthToEmbed:
            pieces.append(body)
        offset += count
        truncated += 1

    if offset < len(tokens):
        remaining = _without_line_breaks(tokenizer.decode(tokens[offset:]))
        if len(remaining) > options.minChunkLengthToEmbed:
            pieces.append(remaining)

    parent = str(uuid4())
    metadata = {
        "source_kb_id": options.kbId,
        "source_name": options.sourceName,
        "source_filename": options.sourceFilename,
        "chunk_strategy": options.strategyVersion,
        "parent_document_id": parent,
        "total_chunks": len(pieces),
    }
    return VectorChunks(chunks=[
        VectorChunk(id=uuid4(), text=piece, metadata={**metadata, "chunk_index": index})
        for index, piece in enumerate(pieces)
    ])


def _decode_chunk(tokenizer, tokens: list[int], offset: int, size: int) -> tuple[str, int]:
    count = min(size, len(tokens) - offset)
    while count > 0:
        try:
            return tokenizer.decode(tokens[offset:offset + count], errors="strict"), count
        except UnicodeDecodeError:
            count -= 1
    # With a very small target, one character may require more tokens than the limit.
    for count in range(size + 1, len(tokens) - offset + 1):
        try:
            return tokenizer.decode(tokens[offset:offset + count], errors="strict"), count
        except UnicodeDecodeError:
            continue
    raise ValueError("Invalid UTF-8 token boundary")


def _without_line_breaks(value: str) -> str:
    return value.replace("\r\n", " ").replace("\n", " ").strip()


async def embed(
    request: Request, options: TimedCall, texts: list[str], connection: EmbeddingConnection | None = None
) -> list[list[float]]:
    with tracing_context(enabled=False):
        model = await embedding_model(request, options, connection)
        embeddings = await model.aembed_documents(texts)
    if len(embeddings) != len(texts) or any(
        len(vector) != model.dimensions or not all(map(math.isfinite, vector)) for vector in embeddings
    ):
        raise HTTPException(status_code=502, detail="向量模型未返回有效的 1024 维结果")
    return embeddings


def _write_batch(options: VectorBatch, embeddings: list[list[float]]) -> None:
    job_id = str(options.jobId)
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


def _read_hits(options: VectorQuery, vector: list[float], version: int) -> VectorChunks:
    literal = json.dumps(vector, allow_nan=False)
    with connect() as connection:
        connection.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY")
        current = connection.execute(
            "SELECT vector_space_version FROM public.llm_global_settings WHERE id = 1"
        ).fetchone()["vector_space_version"]
        if current != version:
            raise HTTPException(status_code=409, detail="向量模型已切换，请重试检索")
        rows = connection.execute(
            """SELECT id, content AS text, metadata, 1 - (embedding <=> %s::public.vector) AS score
               FROM vector_store
               WHERE metadata->>'kb_id' = ANY(%s)
                 AND NOT (metadata ? 'kb_vector_job_id')
                 AND (embedding <=> %s::public.vector) <= %s
               ORDER BY embedding <=> %s::public.vector
               LIMIT %s""",
            (literal, options.kbIds, literal, 1 - options.minScore, literal, options.topK),
        ).fetchall()
    return VectorChunks(chunks=[VectorChunk.model_validate(row) for row in rows])


async def write_batch(request: Request, options: VectorBatch) -> StoredChunks:
    try:
        async with timeout(options.timeout_seconds):
            embeddings = await embed(request, options, [chunk.text for chunk in options.chunks])
            await to_thread(_write_batch, options, embeddings)
            return StoredChunks(chunkCount=len(options.chunks))
    except (TimeoutError, APITimeoutError):
        raise HTTPException(status_code=504, detail="向量化超时") from None
    except (OpenAIError, psycopg.Error):
        raise HTTPException(status_code=502, detail="向量化或存储失败") from None


async def search(request: Request, options: VectorQuery) -> VectorChunks:
    try:
        async with timeout(options.timeout_seconds):
            model, version = await to_thread(embedding_space)
            vector, = await embed(request, options, [options.query], model)
            return await to_thread(_read_hits, options, vector, version)
    except (TimeoutError, APITimeoutError):
        raise HTTPException(status_code=504, detail="向量检索超时") from None
    except (OpenAIError, psycopg.Error):
        raise HTTPException(status_code=502, detail="向量检索失败") from None
