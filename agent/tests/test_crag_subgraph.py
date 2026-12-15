import os
import unittest
from contextlib import asynccontextmanager
from time import monotonic
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch
from uuid import uuid4

from fastapi import HTTPException
from app.modules.knowledgebase import rag_graph, vectors
from app.modules.knowledgebase.vector_schemas import (
    DocumentGrade, DocumentGrades, SplitRequest, VectorChunk, VectorChunks, VectorQuery,
)


def chunk(text: str, score: float = 0.5) -> VectorChunk:
    return VectorChunk(id=uuid4(), text=text, metadata={"section_path": "Database > Indexes"}, score=score)


def options(**updates) -> VectorQuery:
    return VectorQuery.model_validate({
        "query": "它如何工作？", "kbIds": [7], "topK": 6, "minScore": 0.2, "timeoutMs": 3000,
        **updates,
    })


class CragSubgraphTests(unittest.IsolatedAsyncioTestCase):
    async def test_skip_rewrite_preserves_original_query_even_when_history_exists(self):
        options_value = options(skipRewrite=True)
        context = SimpleNamespace(options=options_value)
        runtime = SimpleNamespace(context=context)
        state = {"original_query": "它呢", "query": "它呢", "history": [{"question": "事务"}], "queries": []}
        with patch.object(rag_graph, "_query_text", new=AsyncMock(side_effect=AssertionError("must skip rewrite"))):
            result = await rag_graph.rewrite_query(state, runtime)
        self.assertEqual({"query": "它呢", "queries": ["它呢"]}, result)

    async def test_rrf_merges_duplicate_dense_and_sparse_hits_in_stable_rank_order(self):
        first, second, third = chunk("first"), chunk("second"), chunk("third")
        dense = [first.model_dump(), second.model_dump()]
        sparse = [second.model_dump(), third.model_dump()]
        result = vectors._rrf(dense, sparse, 3)
        self.assertEqual([item.id for item in result.chunks], [second.id, first.id, third.id])
        self.assertGreater(result.chunks[1].score, result.chunks[2].score)

    async def test_split_stores_section_parent_content_with_a_bounded_size(self):
        section = "Detailed storage behavior and index maintenance. " * 180
        result = vectors.split_document(SplitRequest(
            kbId="7", sourceName="Storage notes", sourceFilename="storage.md",
            text=f"# Storage\n\n{section}\n\n## Index maintenance\n\n{section}",
            chunkSize=250, chunkOverlap=0, minChunkLengthToEmbed=0, maxNumChunks=100,
        ))
        self.assertGreater(len(result.chunks), 1)
        for item in result.chunks:
            self.assertIn(item.metadata["section_path"], ("Storage", "Storage > Index maintenance"))
            self.assertIn("Detailed storage behavior", item.metadata["parent_content"])
            self.assertLessEqual(len(item.metadata["parent_content"]), vectors.MAX_PARENT_CONTEXT_CHARS)

    async def test_rerank_is_optional_and_failure_returns_rrf_candidates(self):
        source = VectorChunks(chunks=[chunk("one"), chunk("two")])
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(async_http=SimpleNamespace(
            post=AsyncMock(side_effect=RuntimeError("request failed; Authorization: Bearer test-only")),
        ))))
        with patch.dict(os.environ, {"RERANK_BASE_URL": "", "RERANK_API_KEY": "", "RERANK_MODEL": ""}):
            result = await vectors._rerank(request, "query", source, 1, 1)
        self.assertEqual(result.chunks, source.chunks[:1])
        with patch.dict(os.environ, {
            "RERANK_BASE_URL": "https://rerank.invalid", "RERANK_API_KEY": "test-only", "RERANK_MODEL": "bge",
        }):
            with self.assertLogs("uvicorn.error.hireu", level="WARNING") as logs:
                result = await vectors._rerank(request, "query", source, 2, 1)
        self.assertEqual(result.chunks, source.chunks)
        diagnostic = "\n".join(logs.output)
        self.assertIn("RuntimeError", diagnostic)
        self.assertNotIn("test-only", diagnostic)
        self.assertNotIn("Authorization", diagnostic)

    async def test_rerank_reorders_valid_provider_results_and_rejects_bad_results(self):
        source = VectorChunks(chunks=[chunk("one"), chunk("two"), chunk("three")])

        class Response:
            def __init__(self, payload):
                self.payload = payload

            def raise_for_status(self):
                return None

            def json(self):
                return self.payload

        post = AsyncMock(return_value=Response({"results": [
            {"index": 2, "relevance_score": 0.9}, {"index": 0, "relevance_score": 0.4},
            {"index": 0, "relevance_score": 0.5},
        ]}))
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(
            async_http=SimpleNamespace(post=post),
        )))
        with patch.dict(os.environ, {
            "RERANK_BASE_URL": "https://rerank.invalid/v1", "RERANK_API_KEY": "test-only", "RERANK_MODEL": "bge",
        }):
            ranked = await vectors._rerank(request, "query", source, 2, 2)
            self.assertEqual(ranked.chunks, [source.chunks[2].model_copy(update={"score": 0.9}),
                                             source.chunks[0].model_copy(update={"score": 0.5})])
            self.assertEqual(post.await_args.args[0], "https://rerank.invalid/v1/rerank")

            post.return_value = Response({"results": [{"index": 99, "score": 1}]})
            with self.assertLogs("uvicorn.error.hireu", level="WARNING"):
                fallback = await vectors._rerank(request, "query", source, 2, 2)
        self.assertEqual(fallback.chunks, source.chunks[:2])

    async def test_history_rewrites_pronoun_query(self):
        context = rag_graph.CragContext(SimpleNamespace(), options(), monotonic() + 3)
        with patch.object(rag_graph, "complete_text", new=AsyncMock(return_value="PostgreSQL 的 HNSW 索引如何工作？")) as model:
            resolved = await rag_graph._query_text(context, rag_graph.REWRITE, {
                "question": "它如何工作？", "history": [{"role": "user", "content": "什么是 HNSW？"}],
            }, "它如何工作？")
        self.assertEqual(resolved, "PostgreSQL 的 HNSW 索引如何工作？")
        self.assertEqual(model.await_count, 1)
        payload = model.await_args.args[2][1].content
        self.assertIn("什么是 HNSW？", payload)
        self.assertEqual(model.await_args.kwargs["tier"], "fast")

    async def test_structured_grading_filters_irrelevant_and_unknown_ids(self):
        relevant, irrelevant = chunk("relevant"), chunk("irrelevant")
        candidates = [relevant, irrelevant]
        context = rag_graph.CragContext(SimpleNamespace(), options(), monotonic() + 3)
        result = DocumentGrades(grades=[
            DocumentGrade(id=relevant.id, relevant=True),
            DocumentGrade(id=irrelevant.id, relevant=False),
            DocumentGrade(id=uuid4(), relevant=True),
        ])
        state = {
            "original_query": "它如何工作？", "query": "HNSW 工作原理", "candidates": candidates,
        }
        with patch.object(rag_graph, "structured_result", new=AsyncMock(return_value=result)) as grade_model:
            graded = await rag_graph.grade_documents(state, SimpleNamespace(context=context))
        self.assertEqual(graded["status"], "verified")
        self.assertEqual(graded["verified_sources"], [relevant])
        self.assertEqual(grade_model.await_args.kwargs["tier"], "fast")

    async def test_no_relevant_sources_retry_twice_then_stop_after_three_searches(self):
        calls = []
        empty = VectorChunks(chunks=[])

        async def retrieve(_request, query_options):
            calls.append(query_options.query)
            return empty

        request = SimpleNamespace()
        query_options = options()
        with (
            patch.object(vectors, "search", new=AsyncMock(side_effect=retrieve)),
            patch.object(rag_graph, "complete_text", new=AsyncMock(side_effect=lambda *_a, **_k: "查询改写")),
        ):
            result = await rag_graph.retrieve_verified_sources(request, query_options, history=[])
        self.assertEqual(len(calls), 3)
        self.assertEqual(result["retry_count"], 2)
        self.assertEqual(result["status"], "no_relevant_sources")
        self.assertEqual(result["verified_sources"], [])

    async def test_model_grading_failure_is_reported_as_unavailable(self):
        candidate = chunk("source")
        context = rag_graph.CragContext(SimpleNamespace(), options(), monotonic() + 3)
        with patch.object(
            rag_graph, "structured_result", new=AsyncMock(side_effect=HTTPException(502, "unavailable")),
        ):
            result = await rag_graph.grade_documents({
                "original_query": "query", "query": "query", "candidates": [candidate],
            }, SimpleNamespace(context=context))
        self.assertEqual(result, {"verified_sources": [], "status": "grading_unavailable"})

    async def test_read_hits_keeps_snapshot_and_pending_filters_with_trigram_sparse_search(self):
        statements = []
        hit = chunk("PostgreSQL 中文关键词")
        hit_row = hit.model_dump()

        class Cursor:
            def __init__(self, sql):
                self.sql = sql

            async def fetchone(self):
                if "vector_space_version" in self.sql:
                    return {"vector_space_version": 5}
                return {"available": True}

            async def fetchall(self):
                return [hit_row]

        class Connection:
            async def execute(self, sql, _params=None):
                statements.append(sql)
                return Cursor(sql)

        @asynccontextmanager
        async def connection_scope():
            yield Connection()

        with (
            patch.object(vectors, "async_connection", connection_scope),
            patch.dict(os.environ, {"HNSW_ITERATIVE_SCAN": "strict_order"}),
        ):
            result = await vectors._read_hits(options(query="PostgreSQL 中文关键词"), [0.1] * 1024, 5)

        self.assertEqual(len(result.chunks), 1)
        sql = "\n".join(statements)
        self.assertIn("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY", sql)
        self.assertIn("vector_space_version", sql)
        self.assertIn("NOT (metadata ? 'kb_vector_job_id')", sql)
        self.assertIn("public.word_similarity(%s, content)", sql)
        self.assertIn("%s OPERATOR(public.<%%) content", sql)
        self.assertIn("SET LOCAL hnsw.iterative_scan", sql)


if __name__ == "__main__":
    unittest.main()
