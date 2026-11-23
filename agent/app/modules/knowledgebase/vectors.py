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
from app.core.model_client import EmbeddingCall, embedding_model
from app.modules.knowledgebase.vector_schemas import SplitRequest, StoredChunks, VectorBatch, VectorChunk, VectorChunks, VectorQuery


def split_document(options: SplitRequest) -> VectorChunks:
    tokenizer = tiktoken.get_encoding("cl100k_base")
    tokens = tokenizer.encode_ordinary(options.text)
    marks = ["\n" if mark == "\\n" else mark for mark in options.punctuationMarks]
    pieces = []
    truncated = 0
    offset = 0
    while offset < len(tokens) and truncated < options.maxNumChunks:
        count = min(options.chunkSize, len(tokens) - offset)
        content = tokenizer.decode(tokens[offset:offset + count])
        if not content.strip():
            offset += count
            continue
        if offset + count < len(tokens):
            last_mark = max(content.rfind(mark) for mark in marks)
            if last_mark > options.minChunkSizeChars:
                content = content[:last_mark + 1]
                count = max(1, min(count, len(tokenizer.encode_ordinary(content))))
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


def _without_line_breaks(value: str) -> str:
    return value.replace("\r\n", " ").replace("\n", " ").strip()


async def embed(request: Request, options: EmbeddingCall, texts: list[str]) -> list[list[float]]:
    with tracing_context(enabled=False):
        embeddings = await embedding_model(request, options).aembed_documents(texts)
    if len(embeddings) != len(texts) or any(
        len(vector) != options.connection.dimensions or not all(map(math.isfinite, vector)) for vector in embeddings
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
        cursor.executemany(
            """INSERT INTO vector_store (id, content, metadata, embedding)
               VALUES (%s, %s, %s, %s::public.vector) ON CONFLICT (id) DO NOTHING""",
            rows,
        )


def _read_hits(options: VectorQuery, vector: list[float]) -> VectorChunks:
    literal = json.dumps(vector, allow_nan=False)
    with connect() as connection:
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
            vector, = await embed(request, options, [options.query])
            return await to_thread(_read_hits, options, vector)
    except (TimeoutError, APITimeoutError):
        raise HTTPException(status_code=504, detail="向量检索超时") from None
    except (OpenAIError, psycopg.Error):
        raise HTTPException(status_code=502, detail="向量检索失败") from None
