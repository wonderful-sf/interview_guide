import json
import os
import unittest
from asyncio import SelectorEventLoop
from unittest.mock import AsyncMock, patch
from uuid import uuid4

import httpx
from fastapi import HTTPException, Request
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage, AIMessageChunk
from langchain_core.runnables import RunnableLambda
from langgraph.checkpoint.memory import MemorySaver
from starlette.datastructures import State
from uvicorn import Config

from app.common.error_logging import request_state
from app.core import generation
from app.main import app
from app.modules.assistants.candidate import nodes
from app.modules.assistants.java_client import JavaAssistantClient
from app.modules.assistants.router import stream_candidate_turn
from app.modules.assistants.schemas import CandidateInput, MockInterviewRequest, ProfileContext
from app.modules.knowledgebase.vector_schemas import VectorChunk, VectorChunks

BASE = "/internal/v1/ai/assistant"
REQUEST_ID = "candidate-phase2-test"
MODEL_KEY = "secret-value-without-label-for-test"


class LocalModel(RunnableLambda):
    def __init__(self):
        super().__init__(self.route_answer)
        self.decision = {"intent": "GENERAL_CHAT"}
        self.parts = ["你好，", "有什么想聊的？"]
        self.fail_stream = False
        self.route_inputs = []
        self.chat_inputs = []

    def route_answer(self, messages):
        self.route_inputs.append(messages)
        return AIMessage(content=json.dumps(self.decision))

    async def astream(self, messages, **_kwargs):
        self.chat_inputs.append(messages)
        for text in self.parts:
            yield AIMessageChunk(content=text)
        if self.fail_stream:
            raise RuntimeError(f"synthetic provider error mentions {MODEL_KEY}")


class CandidateGraphTests(unittest.TestCase):
    def setUp(self):
        self.saver = MemorySaver()
        self.model = LocalModel()
        self.java = AsyncMock(spec=JavaAssistantClient)
        self.java.get_profile_context.return_value = ProfileContext()
        self.search = self.enterContext(patch.object(nodes.vectors, "search", new_callable=AsyncMock))

        async def model_for_request(request, _options):
            request.state.model_api_key = MODEL_KEY
            self.assertIs(request_state.get(), request.state)
            return self.model

        self.enterContext(patch.object(generation, "chat_model", model_for_request))
        self.enterContext(patch.object(nodes, "chat_model", model_for_request))
        self.enterContext(patch.object(app.state, "checkpoint_saver_override", self.saver, create=True))
        self.client = self.enterContext(TestClient(app))
        self.enterContext(patch.object(app.state, "java_assistant_client", self.java))

    def stream(self, thread_id="candidate-17", *, question="你好", history=None, account_id=17):
        response = self.client.post(BASE + "/candidate/stream", headers={"X-Request-Id": REQUEST_ID}, json={
            "timeoutMs": 2000,
            "input": {"threadId": thread_id, "accountId": account_id, "question": question, "history": history or []},
        })
        self.assertEqual(response.status_code, 200, response.text)
        self.assertTrue(response.headers["content-type"].startswith("text/event-stream"))
        self.assertEqual(response.headers["x-request-id"], REQUEST_ID)
        frames = []
        for frame in response.text.strip().split("\n\n"):
            event, data = frame.splitlines()
            frames.append((event.removeprefix("event: "), json.loads(data.removeprefix("data: "))))
        return frames

    def test_streams_general_chat_and_checkpoints_turn(self):
        frames = self.stream()

        self.assertEqual([event for event, _ in frames], ["stage", "stage", "chunk", "chunk", "done"])
        self.assertEqual([data["text"] for event, data in frames if event == "chunk"], self.model.parts)
        self.assertEqual(frames[-1][1], {
            "intent": "GENERAL_CHAT", "answer": "".join(self.model.parts), "cards": [],
            "needClarification": False, "clarifyQuestion": None,
        })
        self.java.get_profile_context.assert_awaited_once_with(17, request_id=REQUEST_ID, timeout=2)
        self.search.assert_not_called()
        saved = self.client.portal.call(self.saver.aget_tuple, self.thread_config())
        self.assertEqual(saved.checkpoint["channel_values"]["history"][-1]["question"], "你好")
        self.assertNotIn(MODEL_KEY, str(saved.checkpoint))

    def test_routes_job_search_and_mock_interview_to_phase_three_placeholders(self):
        for intent in ("JOB_SEARCH", "MOCK_INTERVIEW"):
            with self.subTest(intent=intent):
                self.model.decision = {"intent": intent, "slots": {"query": "Java"}}
                frames = self.stream(thread_id=intent)

                self.assertEqual(frames[1], ("stage", {"stage": intent}))
                self.assertEqual(frames[-1][1]["intent"], intent)
                self.assertIn("后续阶段", frames[-1][1]["answer"])
        self.assertFalse(self.model.chat_inputs)
        self.search.assert_not_called()
        self.java.search_jobs.assert_not_called()
        self.java.create_mock_interview.assert_not_called()

    def test_clarifies_without_running_selected_branch(self):
        self.model.decision = {
            "intent": "MOCK_INTERVIEW", "need_clarification": True, "clarify_question": "想练哪个方向？",
        }
        frames = self.stream()

        self.assertEqual(frames[1], ("stage", {"stage": "CLARIFY"}))
        self.assertEqual(frames[2], ("chunk", {"text": "想练哪个方向？"}))
        self.assertTrue(frames[-1][1]["needClarification"])
        self.assertEqual(frames[-1][1]["clarifyQuestion"], "想练哪个方向？")
        self.assertFalse(self.model.chat_inputs)

    def test_searches_knowledge_in_process_and_returns_reference_card(self):
        self.model.decision = {"intent": "KNOWLEDGE_QA"}
        self.model.parts = ["事务保证原子性", " [S1]。"]
        self.java.get_profile_context.return_value = ProfileContext(completed_kb_ids=[11, 12])
        chunk_id = uuid4()
        self.search.return_value = VectorChunks(chunks=[VectorChunk(
            id=chunk_id, text="事务保证原子性。", metadata={
                "kb_id": "11", "source_name": "数据库笔记", "source_filename": "db.md",
            }, score=0.91,
        )])

        frames = self.stream(question="知识库里事务有什么特性？")

        self.assertEqual(frames[1], ("stage", {"stage": "KNOWLEDGE_QA"}))
        self.assertIn("[S1]", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [{
            "type": "KNOWLEDGE_SOURCES", "url": "/knowledgebase/chat", "sources": [{
                "ref": "S1", "chunkId": str(chunk_id), "kbId": 11, "name": "数据库笔记",
                "filename": "db.md", "excerpt": "事务保证原子性。",
            }],
        }])
        self.search.assert_awaited_once()
        query = self.search.await_args.args[1]
        self.assertEqual(query.kbIds, [11, 12])
        self.assertEqual(query.query, "知识库里事务有什么特性？")
        self.assertIn("[S1] 来源：数据库笔记", self.model.chat_inputs[0][-1].content)

    def test_missing_knowledge_falls_back_to_general_chat_without_vector_search(self):
        self.model.decision = {"intent": "KNOWLEDGE_QA", "need_clarification": True}
        frames = self.stream(question="帮我查知识库")

        self.assertEqual(frames[-1][1]["intent"], "GENERAL_CHAT")
        self.assertFalse(frames[-1][1]["needClarification"])
        self.assertEqual(frames[-1][1]["cards"], [])
        self.search.assert_not_called()
        self.assertEqual(len(self.model.chat_inputs), 1)

    def test_knowledge_no_hits_returns_empty_sources_without_guessing(self):
        self.model.decision = {"intent": "KNOWLEDGE_QA"}
        self.java.get_profile_context.return_value = ProfileContext(completed_kb_ids=[11])
        self.search.return_value = VectorChunks(chunks=[])

        frames = self.stream(question="知识库里有答案吗")

        self.assertEqual(frames[-1][1]["intent"], "KNOWLEDGE_QA")
        self.assertIn("没有检索到", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        self.assertFalse(self.model.chat_inputs)

    def test_unknown_intent_falls_back_to_general_chat(self):
        self.model.decision = {"intent": "UNRECOGNIZED"}
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream()
        self.assertEqual(frames[-1][1]["intent"], "GENERAL_CHAT")

    def test_history_bootstraps_first_turn_then_checkpoint_is_authoritative(self):
        self.stream(history=[{"question": "历史问题", "answer": "历史答案"}])
        self.client.portal.call(app.state.candidate_graph.aupdate_state, self.thread_config(), {
            "last_recommended_jobs": [{"id": 33, "title": "上次推荐的岗位"}],
        })
        self.model.decision = {"intent": "JOB_SEARCH"}
        self.stream(question="看看第一个", history=[{"question": "应忽略的旧输入", "answer": "不同的答案"}])

        first, second = (messages[-1].content for messages in self.model.route_inputs)
        self.assertIn("历史答案", first)
        self.assertIn("上次推荐的岗位", second)
        self.assertIn("历史答案", second)
        self.assertNotIn("应忽略的旧输入", second)

    def test_stream_error_redacts_exact_request_key_and_sends_no_done(self):
        self.model.fail_stream = True
        with self.assertLogs("uvicorn.error.hireu", level="ERROR") as logs:
            frames = self.stream()

        self.assertEqual([event for event, _ in frames][-2:], ["chunk", "error"])
        self.assertEqual(frames[-1][1]["code"], 500)
        self.assertNotIn(MODEL_KEY, str(frames))
        message = "\n".join(logs.output)
        self.assertIn(f"requestId={REQUEST_ID}", message)
        self.assertIn("synthetic provider error mentions [redacted]", message)
        self.assertNotIn(MODEL_KEY, message)

    def test_cannot_continue_another_candidates_thread(self):
        self.stream()
        self.java.reset_mock()
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream(account_id=79)

        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 403)
        self.java.get_profile_context.assert_not_called()

    def test_delete_removes_only_the_selected_thread(self):
        self.stream()
        self.stream(thread_id="candidate-18")

        response = self.client.delete(BASE + "/threads/candidate-17")

        self.assertEqual(response.status_code, 204)
        self.assertFalse(response.content)
        self.assertIsNone(self.client.portal.call(self.saver.aget_tuple, self.thread_config()))
        self.assertIsNotNone(self.client.portal.call(self.saver.aget_tuple, self.thread_config("candidate-18")))
        self.assertEqual(self.client.delete(BASE + "/threads/candidate-17").status_code, 204)

    @staticmethod
    def thread_config(thread_id="candidate-17"):
        return {"configurable": {"thread_id": thread_id}}


class CheckpointLifespanTests(unittest.TestCase):
    def test_uvicorn_checkpoint_loop_is_compatible_with_psycopg(self):
        factory = Config("app.main:app", loop="app.core.config:postgres_loop_factory").get_loop_factory()
        loop = factory()
        try:
            self.assertIsInstance(loop, SelectorEventLoop)
        finally:
            loop.close()

    def test_unconfigured_database_keeps_startup_available(self):
        with patch.dict(os.environ, {}, clear=True), TestClient(app) as client:
            self.assertEqual(client.get("/health").json(), {"status": "UP"})
            self.assertIsNone(app.state.checkpointer)
            self.assertEqual(client.post(BASE + "/candidate/stream", json={
                "timeoutMs": 2000, "input": {"threadId": "candidate-1", "accountId": 1, "question": "你好"},
            }).status_code, 503)
            self.assertEqual(client.delete(BASE + "/threads/candidate-1").status_code, 503)


class StreamContextTests(unittest.IsolatedAsyncioTestCase):
    async def test_closing_stream_early_restores_previous_request_state(self):
        request = Request({"type": "http", "state": {}})
        options = generation.GenerationRequest[CandidateInput](
            timeoutMs=2000, input=CandidateInput(threadId="candidate-1", accountId=1, question="你好"),
        )
        previous = State()
        token = request_state.set(previous)
        try:
            stream = stream_candidate_turn(request, options)
            self.assertIn("event: stage", await anext(stream))
            self.assertIs(request_state.get(), request.state)
            await stream.aclose()
            self.assertIs(request_state.get(), previous)
        finally:
            request_state.reset(token)


class JavaAssistantClientTests(unittest.IsolatedAsyncioTestCase):
    async def test_shared_client_routes_arguments_and_request_id(self):
        requests = []
        job = {"id": 7, "title": "工程师", "city": "杭州", "employmentType": "INTERNSHIP",
               "salaryNegotiable": True, "skillTags": ["Java"]}
        data = [
            {"completedKbIds": [3]},
            [job],
            {**job, "description": "Java 开发", "experienceLevel": "UNLIMITED",
             "educationLevel": "BACHELOR", "hrNickname": "招聘人员"},
            {"sessionId": "interview-7", "skillName": "Java", "difficulty": "mid", "totalQuestions": 6},
        ]

        def handle(request):
            requests.append(request)
            return httpx.Response(200, json={"code": 200, "data": data.pop(0)})

        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as http:
            java = JavaAssistantClient(http, "http://java-service:8080/")
            profile = await java.get_profile_context(17, request_id=REQUEST_ID)
            jobs = await java.search_jobs(q="Java", city="杭州", employment_type="INTERNSHIP", request_id=REQUEST_ID)
            detail = await java.get_job(7, request_id=REQUEST_ID)
            interview = await java.create_mock_interview(
                MockInterviewRequest(account_id=17, target_job_id=7, request_id="interview-request-1"),
                request_id=REQUEST_ID,
            )

        self.assertEqual(profile.completed_kb_ids, [3])
        self.assertEqual(jobs[0].id, 7)
        self.assertEqual(detail.description, "Java 开发")
        self.assertEqual(interview.session_id, "interview-7")
        self.assertEqual([request.url.path for request in requests], [
            "/internal/v1/assistant-tools/candidates/17/profile-context",
            "/internal/v1/assistant-tools/jobs", "/internal/v1/assistant-tools/jobs/7",
            "/internal/v1/assistant-tools/mock-interviews",
        ])
        self.assertTrue(all(request.headers["x-request-id"] == REQUEST_ID for request in requests))
        self.assertEqual(dict(requests[1].url.params), {
            "q": "Java", "city": "杭州", "employmentType": "INTERNSHIP", "limit": "10",
        })
        self.assertEqual(json.loads(requests[3].content)["requestId"], "interview-request-1")

    async def test_java_business_errors_do_not_return_original_message(self):
        def handle(_request):
            return httpx.Response(200, json={"code": 404, "message": "内部业务细节"})

        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as http:
            with self.assertRaises(HTTPException) as error:
                await JavaAssistantClient(http, "http://java-service").get_job(99, request_id=REQUEST_ID)
        self.assertEqual(error.exception.status_code, 502)
        self.assertNotIn("内部业务细节", error.exception.detail)
