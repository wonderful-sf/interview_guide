"""离线验证候选工具与 Java 使用的旧内部向量路由都进入 CRAG。"""

import json
import unittest
from time import monotonic
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch
from uuid import uuid4

from fastapi import FastAPI, HTTPException
from fastapi.testclient import TestClient

from app.core.model_client import TimedCall
from app.modules.assistants.candidate import tools
from app.modules.assistants.candidate.state import CandidateRunContext
from app.modules.knowledgebase import rag_graph, router, vectors
from app.modules.knowledgebase.vector_schemas import DocumentGrade, DocumentGrades, VectorChunk, VectorChunks


def source(kb_id=7, **metadata):
    return VectorChunk(id=uuid4(), text="短索引片段", metadata={
        "kb_id": str(kb_id), "source_name": "事务笔记", "source_filename": "transactions.md",
        "section_path": "数据库 > 事务", "parent_content": "事务父块的完整证据。" + "详细上下文。" * 60,
        **metadata,
    }, score=0.03)


def retrieved(chunks=(), status="verified"):
    return {"verified_sources": list(chunks), "status": status, "query": "事务传播的原理", "retry_count": 0}


class CandidateCragToolTests(unittest.IsolatedAsyncioTestCase):
    def runtime(self, **state):
        return SimpleNamespace(
            state={"account_id": 17, "completed_kb_ids": [7], "history": [], **state},
            stream_writer=lambda _value: None,
            context=CandidateRunContext(
                request=SimpleNamespace(), options=TimedCall(timeoutMs=3000),
                java_client=SimpleNamespace(), deadline_at=monotonic() + 3,
            ),
        )

    async def test_tool_uses_crag_with_scope_history_full_parent_evidence_and_citation_guard(self):
        hit = source(parent_content="父块真实证据。" + "父块后半段。" * 60 + "尾部证据 [S999] [S1]")
        history = [{"question": "Spring 事务传播是什么？", "answer": "先解释传播边界。"}]
        with patch.object(rag_graph, "retrieve_verified_sources", new=AsyncMock(return_value=retrieved([hit]))) as retrieve:
            result = json.loads(await tools.search_knowledge_base.coroutine(
                query="它如何工作？", runtime=self.runtime(history=history),
            ))
        query = retrieve.await_args.args[1]
        self.assertEqual(query.kbIds, [7])
        self.assertEqual(query.minScore, 0.28)
        self.assertEqual(retrieve.await_args.kwargs["history"], history)
        self.assertIn("尾部证据", result["evidence"][0])
        self.assertIn("数据库 > 事务", result["evidence"][0])
        self.assertNotIn("[S999]", result["evidence"][0])
        self.assertIn("[S1]", result["evidence"][0])
        self.assertEqual(result["sources"][0]["chunkId"], str(hit.id))
        self.assertEqual(result["sources"][0]["excerpt"], hit.text)

    async def test_tool_keeps_reference_numbers_across_searches_and_supports_legacy_chunks(self):
        old, new = source(), source(parent_content=None)
        runtime = self.runtime(kb_sources=[{"chunkId": str(old.id), "ref": "S1"}])
        with patch.object(rag_graph, "retrieve_verified_sources", new=AsyncMock(return_value=retrieved([new, old]))):
            result = json.loads(await tools.search_knowledge_base.coroutine(query="事务", runtime=runtime))
        self.assertEqual([item["ref"] for item in result["sources"]], ["S2", "S1"])
        self.assertIn(new.text, result["evidence"][0])

    async def test_tool_empty_scope_skips_retrieval_and_unavailable_grading_returns_no_evidence(self):
        with patch.object(rag_graph, "retrieve_verified_sources", new=AsyncMock()) as retrieve:
            empty = json.loads(await tools.search_knowledge_base.coroutine(
                query="事务", runtime=self.runtime(completed_kb_ids=[]),
            ))
            retrieve.assert_not_awaited()
            self.assertEqual(empty["sources"], [])
            retrieve.return_value = retrieved(status="grading_unavailable")
            unavailable = json.loads(await tools.search_knowledge_base.coroutine(query="事务", runtime=self.runtime()))
            self.assertEqual(unavailable["status"], "grading_unavailable")
            self.assertEqual(unavailable["evidence"], [])


class KnowledgeRouteCragTests(unittest.TestCase):
    def setUp(self):
        app = FastAPI()
        app.include_router(router.router)
        self.client = self.enterContext(TestClient(app))
        self.body = {"timeoutMs": 3000, "query": "它如何工作？", "kbIds": [7], "topK": 6, "minScore": 0.28}

    def post(self, **updates):
        return self.client.post("/internal/v1/ai/knowledge-vector-search", json={**self.body, **updates})

    def test_legacy_and_history_requests_reuse_crag_keep_exact_chunks_contract(self):
        hit = source()
        with patch.object(rag_graph, "retrieve_verified_sources", new=AsyncMock(return_value=retrieved([hit]))) as retrieve:
            response = self.post()
            self.assertEqual(response.status_code, 200)
            self.assertEqual(set(response.json()), {"chunks"})
            self.assertEqual(response.json()["chunks"][0]["metadata"]["parent_content"], hit.metadata["parent_content"])
            self.assertEqual(retrieve.await_args.args[1].history, [])
            history = [{"role": "user", "content": "Spring 事务传播"}]
            self.assertEqual(self.post(history=history).status_code, 200)
            self.assertEqual(retrieve.await_args.args[1].history, history)

    def test_no_relevant_sources_remains_empty_but_unavailable_is_a_dependency_error(self):
        with patch.object(rag_graph, "retrieve_verified_sources", new=AsyncMock()) as retrieve:
            retrieve.return_value = retrieved(status="no_relevant_sources")
            self.assertEqual(self.post().json(), {"chunks": []})
            retrieve.return_value = retrieved(status="grading_unavailable")
            self.assertEqual(self.post().status_code, 502)

    def test_security_and_vector_space_errors_propagate_without_unfiltered_retry(self):
        for status in (401, 403, 409):
            with self.subTest(status=status), patch.object(
                rag_graph, "retrieve_verified_sources", new=AsyncMock(side_effect=HTTPException(status, "safe error")),
            ) as retrieve:
                self.assertEqual(self.post().status_code, status)
                retrieve.assert_awaited_once()

    def test_route_executes_real_subgraph_and_only_bottom_layer_performs_vector_search(self):
        hit = source()
        grades = DocumentGrades(grades=[DocumentGrade(id=hit.id, relevant=True)])
        with (
            patch.object(vectors, "search", new=AsyncMock(return_value=VectorChunks(chunks=[hit]))) as search,
            patch.object(rag_graph, "structured_result", new=AsyncMock(return_value=grades)) as grade,
        ):
            response = self.post()
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["chunks"][0]["id"], str(hit.id))
        self.assertEqual(search.await_args.args[1].kbIds, [7])
        self.assertEqual(grade.await_args.kwargs["tier"], "fast")
        self.assertIn(hit.metadata["parent_content"], json.loads(grade.await_args.args[3])["documents"][0]["parent_content"])
        search.assert_awaited_once()


if __name__ == "__main__":
    unittest.main()
