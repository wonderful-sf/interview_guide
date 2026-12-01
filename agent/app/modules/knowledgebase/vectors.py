import json
import math
from asyncio import timeout, to_thread
from uuid import uuid4

import psycopg
from fastapi import HTTPException, Request
from langchain_text_splitters import RecursiveCharacterTextSplitter
from openai import APITimeoutError, OpenAIError
from psycopg.types.json import Jsonb

from app.common.error_logging import log
from app.core.database import connect
from app.core.model_client import EmbeddingConnection, TimedCall, embedding_model
from app.modules.knowledgebase.vector_schemas import SplitRequest, StoredChunks, VectorBatch, VectorChunk, VectorChunks, VectorQuery
from app.modules.providers.repository import embedding_space


def split_document(options: SplitRequest) -> VectorChunks:
    # 用 token 估算块长，优先沿段落和标点切分，最后才按字符拆分。
    splitter = RecursiveCharacterTextSplitter.from_tiktoken_encoder(
        encoding_name="cl100k_base",
        disallowed_special=(),
        chunk_size=options.chunkSize,
        chunk_overlap=options.chunkOverlap,
        separators=["\n\n", "\n", "。", "！", "？", "；", ". ", "! ", "? ", "; ", " ", ""],
        keep_separator="end",
    )
    pieces = [text for text in splitter.split_text(options.text) if len(text) > options.minChunkLengthToEmbed]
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
    return VectorChunks(chunks=[
        VectorChunk(id=uuid4(), text=piece, metadata={**metadata, "chunk_index": index})
        for index, piece in enumerate(pieces)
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


def _read_hits(options: VectorQuery, vector: list[float], version: int) -> VectorChunks:
    literal = json.dumps(vector, allow_nan=False)
    with connect() as connection:
        # 版本检查和向量查询共用同一个数据库快照，避免混用切换前后的向量。
        connection.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY")
        current = connection.execute(
            "SELECT vector_space_version FROM public.llm_global_settings WHERE id = 1"
        ).fetchone()["vector_space_version"]
        if current != version:
            raise HTTPException(status_code=409, detail="向量模型已切换，请重试检索")
        # 检索时排除已删除或正在重建的文档与尚未激活的分块。
        rows = connection.execute(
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
            (literal, options.kbIds, literal, 1 - options.minScore, literal, options.topK),
        ).fetchall()
    return VectorChunks(chunks=[VectorChunk.model_validate(row) for row in rows])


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
            model, version = await to_thread(embedding_space)
            vector, = await embed(request, options, [options.query], model)
            return await to_thread(_read_hits, options, vector, version)
    except (TimeoutError, APITimeoutError) as error:
        log.exception("Knowledge vector operation failed")
        raise HTTPException(status_code=504, detail="向量检索超时") from error
    except (OpenAIError, psycopg.Error) as error:
        log.exception("Knowledge vector operation failed")
        raise HTTPException(status_code=502, detail="向量检索失败") from error
