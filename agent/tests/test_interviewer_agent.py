import unittest
import json
from contextlib import asynccontextmanager
from collections import deque
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from langchain_core.messages import AIMessage, AIMessageChunk
from langgraph.checkpoint.memory import MemorySaver
from langgraph.types import Command

from app.modules.interview.interviewer_graph import build_interviewer_graph, adaptive_config
from app.modules.interview.interviewer_graph import Outline, ReportSummary, TurnReview
from app.modules.interview.interviewer_router import CreateInterview, DetailRequest, _StreamRedactor, _lock, _run, _session_lock, delete as delete_interview


class Runnable:
    def __init__(self, model, schema): self.model, self.schema = model, schema
    async def ainvoke(self, _messages):
        value = self.model.structured.popleft()
        assert isinstance(value, self.schema)
        return value


class Model:
    def __init__(self, structured, questions=None):
        self.structured = deque(structured)
        self.questions = deque(questions or [])
    def with_structured_output(self, schema): return Runnable(self, schema)
    async def ainvoke(self, _messages): return AIMessage(content=self.questions.popleft())
    async def astream(self, _messages):
        value = self.questions.popleft()
        yield AIMessageChunk(content=value)


def review(depth="solid", followup="继续说明故障边界", hint="给出具体案例"):
    return TurnReview(score=82, depth=depth, feedback="回答具体", hint=hint, followup=followup,
                      strengths=["条理清晰"], gaps=["缺少边界"], recommendation="补充线上案例")


class StreamRedactorTests(unittest.TestCase):
    def test_wechat_prefix_streams_immediately_and_account_waits_for_boundary(self):
        redactor = _StreamRedactor()
        for text in ("先说明并发设计。微", "信", "号", " \t", "：", "\n"):
            self.assertEqual(redactor.feed(text), text)
        for text in ("abc12", "", "345"):
            self.assertEqual(redactor.feed(text), "")
        self.assertEqual(redactor.feed("，接着说明事务。"), "[WECHAT_1]，接着说明事务。")
        self.assertEqual(redactor.finish(), "")


class SessionLockTests(unittest.IsolatedAsyncioTestCase):
    async def test_postgres_advisory_lock_is_released_when_work_fails(self):
        statements = []

        class Connection:
            async def execute(self, sql, params=None):
                statements.append((sql, params))

        class ConnectionContext:
            async def __aenter__(self): return Connection()
            async def __aexit__(self, *_args): return False

        connect = AsyncMock(return_value=ConnectionContext())
        fake_driver = SimpleNamespace(connect=connect)
        with patch("app.modules.interview.interviewer_router.database_configured", return_value=True), \
             patch("app.modules.interview.interviewer_router.AsyncConnection", fake_driver):
            with self.assertRaisesRegex(RuntimeError, "simulated failure"):
                async with _session_lock("distributed-lock-test"):
                    raise RuntimeError("simulated failure")

        connect.assert_awaited_once()
        self.assertEqual(statements[2][0], "SELECT pg_advisory_lock(%s)")
        self.assertEqual(statements[3][0], "SELECT pg_advisory_unlock(%s)")
        self.assertEqual(statements[2][1], statements[3][1])


class InterviewerGraphTests(unittest.IsolatedAsyncioTestCase):
    def model(self, reviews, question_count=20):
        structured = [Outline(topics=["架构", "并发", "排障"]), *reviews,
                      ReportSummary(overallFeedback="整体良好", strengths=["有条理"],
                                    improvements=["补充边界"], weakTopics=["排障"], reviewAdvice=["复习并发"])]
        return Model(structured, [f"请说明考点{index}" for index in range(question_count)])

    async def test_plans_three_to_five_topics_and_interrupts_for_refresh(self):
        saver = MemorySaver()
        graph = build_interviewer_graph(saver)
        config = adaptive_config("session-a")
        config["configurable"]["model"] = self.model([])
        async for _ in graph.astream({"session_id": "session-a", "account_id": 4,
                "resume_text": "Java经历", "job_description": "后端工程师"}, config, stream_mode="updates"):
            pass
        snapshot = await graph.aget_state(config)
        self.assertEqual(snapshot.values["topics"], ["架构", "并发", "排障"])
        self.assertTrue(any(task.interrupts for task in snapshot.tasks))
        # 同一 thread_id 可以跨图实例读取已保存的中断状态。
        restored = await build_interviewer_graph(saver).aget_state(config)
        self.assertEqual(restored.values["question"], snapshot.values["question"])

    async def test_shallow_answer_gets_one_hint_then_advances(self):
        graph = build_interviewer_graph(MemorySaver()); config = adaptive_config("hint-case")
        config["configurable"]["model"] = self.model([review("shallow"), review("shallow")])
        async for _ in graph.astream({"session_id":"hint-case", "account_id":7, "resume_text":"", "job_description":"岗位"}, config, stream_mode="updates"):
            pass
        async for _ in graph.astream(Command(resume={"answer":"浅显回答", "turnId":"turn-hint-0001", "finish":False}), config, stream_mode="updates"):
            pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["question_kind"], "hint")
        self.assertEqual(state["followup_count"], 1)
        async for _ in graph.astream(Command(resume={"answer":"仍然较浅", "turnId":"turn-hint-0002", "finish":False}), config, stream_mode="updates"):
            pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["topic_index"], 1)
        self.assertEqual(state["followup_count"], 0)

    async def test_followups_capped_at_two_and_report_uses_recorded_turns(self):
        graph = build_interviewer_graph(MemorySaver()); config = adaptive_config("follow-case")
        config["configurable"]["model"] = self.model([review(), review()])
        async for _ in graph.astream({"session_id":"follow-case", "account_id":8, "resume_text":"", "job_description":"岗位"}, config, stream_mode="updates"):
            pass
        for index in range(2):
            async for _ in graph.astream(Command(resume={"answer":f"回答{index}", "turnId":f"turn-follow-{index:02d}", "finish":False}), config, stream_mode="updates"):
                pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["followup_count"], 2)
        self.assertEqual(state["adaptive_turn"], 2)
        self.assertEqual(state["last_turn_id"], "turn-follow-01")
        # End early through native interrupt; generation reuses the same graph/checkpoint.
        async for _ in graph.astream(Command(resume={"finish":True, "turnId":"turn-finish-0001"}), config, stream_mode="updates"):
            pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["status"], "COMPLETED")
        self.assertEqual(state["report"]["totalQuestions"], 2)
        self.assertEqual(state["report"]["categoryScores"][2]["score"], 0)

    async def test_stream_redacts_phone_email_and_id_split_across_chunks(self):
        class Snapshot:
            def __init__(self, values):
                self.values, self.next = values, ()
                self.tasks = [SimpleNamespace(interrupts=[{"value": "waiting"}])] if values else []

        class Graph:
            def __init__(self):
                self.reads = 0

            async def aget_state(self, _config):
                self.reads += 1
                if self.reads == 1:
                    return Snapshot({})
                return Snapshot({"account_id": 12, "status": "WAITING", "topics": ["安全"],
                                 "topic_index": 0, "question": "继续", "focus": "安全"})

            async def astream(self, _argument, _config, stream_mode):
                self.assert_stream_modes = stream_mode
                for text in ("电话 138001", "38000 邮箱 jane.doe+", "tag@example.",
                             "com 身份证 110105199001", "01123X 完成，联系 other.user@example.org."):
                    yield "custom", {"type": "chunk", "text": text}

        graph = Graph()
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(interviewer_graph=graph)))
        payload = CreateInterview(timeoutMs=1000, sessionId="pii-stream-test", accountId=12)
        with patch("app.modules.interview.interviewer_router.chat_model", new=AsyncMock(return_value=object())):
            events = [event async for event in _run(request, payload, creating=True)]

        joined = "".join(events)
        for secret in ("13800138000", "jane.doe+tag@example.com", "11010519900101123X", "other.user@example.org"):
            self.assertNotIn(secret, joined)
        emitted_text = "".join(
            json.loads(line[6:])["text"]
            for event in events if event.startswith("event: chunk\n")
            for line in event.splitlines() if line.startswith("data: ")
        )
        self.assertIn("[PHONE_1]", emitted_text)
        self.assertIn("[EMAIL_1]", emitted_text)
        self.assertIn("[IDCARD_1]", emitted_text)
        self.assertTrue(events[-1].startswith("event: done\n"))

    async def test_request_deadline_includes_waiting_for_session_lock(self):
        class Graph:
            calls = 0

            async def aget_state(self, _config):
                self.calls += 1
                return SimpleNamespace(values={}, next=(), tasks=[])

        graph = Graph()
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(interviewer_graph=graph)))
        payload = CreateInterview(timeoutMs=30, sessionId="lock-deadline-test", accountId=12)
        lock = _lock(payload.sessionId)
        await lock.acquire()
        try:
            events = [event async for event in _run(request, payload, creating=True)]
        finally:
            lock.release()
        self.assertEqual(graph.calls, 0)
        self.assertTrue(events[-1].startswith("event: error\n"))
        error = json.loads(events[-1].splitlines()[1][6:])
        self.assertEqual(error["status"], 504)

    async def test_delete_removes_owned_checkpoint_and_report_memories(self):
        graph = SimpleNamespace(aget_state=AsyncMock(return_value=SimpleNamespace(values={"account_id": 7})))
        item = SimpleNamespace(key="adaptive-memory", value={"source": "adaptive_interview", "session_id": "delete-test"})
        store = SimpleNamespace(asearch=AsyncMock(return_value=[item]), adelete=AsyncMock())
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(
            interviewer_graph=graph, checkpointer=object(), memory_store=store, memory_tasks=set())))
        payload = DetailRequest(sessionId="delete-test", accountId=7)

        with patch("app.modules.interview.interviewer_router.memory_enabled", return_value=True), \
             patch("app.modules.interview.interviewer_router.delete_thread", new_callable=AsyncMock) as remove_thread:
            response = await delete_interview(payload, request)

        self.assertEqual(response.status_code, 204)
        remove_thread.assert_awaited_once_with(request.app.state.checkpointer, "adaptive-interview-delete-test")
        store.asearch.assert_awaited_once_with(("candidate", "7"), filter={"session_id": "delete-test"}, limit=100)
        store.adelete.assert_awaited_once_with(("candidate", "7"), "adaptive-memory")

    async def test_delete_rejects_another_accounts_checkpoint(self):
        graph = SimpleNamespace(aget_state=AsyncMock(return_value=SimpleNamespace(values={"account_id": 7})))
        store = SimpleNamespace(asearch=AsyncMock(), adelete=AsyncMock())
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(
            interviewer_graph=graph, checkpointer=object(), memory_store=store, memory_tasks=set())))

        with patch("app.modules.interview.interviewer_router.delete_thread", new_callable=AsyncMock) as remove_thread:
            with self.assertRaises(Exception) as error:
                await delete_interview(DetailRequest(sessionId="delete-test", accountId=8), request)

        self.assertEqual(getattr(error.exception, "status_code", None), 404)
        remove_thread.assert_not_awaited()
        store.asearch.assert_not_awaited()

    async def test_delete_opens_cleanup_store_when_memory_feature_is_disabled(self):
        graph = SimpleNamespace(aget_state=AsyncMock(return_value=SimpleNamespace(values={"account_id": 7})))
        item = SimpleNamespace(key="adaptive-memory", value={"source": "adaptive_interview", "session_id": "delete-disabled"})
        store = SimpleNamespace(asearch=AsyncMock(return_value=[item]), adelete=AsyncMock())
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(
            interviewer_graph=graph, checkpointer=object(), memory_store=None, memory_tasks=set())))

        @asynccontextmanager
        async def cleanup_store():
            yield store

        with patch("app.modules.interview.interviewer_router.memory_enabled", return_value=False), \
             patch("app.modules.interview.interviewer_router.open_memory_cleanup_store", cleanup_store), \
             patch("app.modules.interview.interviewer_router.delete_thread", new_callable=AsyncMock):
            response = await delete_interview(DetailRequest(sessionId="delete-disabled", accountId=7), request)

        self.assertEqual(response.status_code, 204)
        store.adelete.assert_awaited_once_with(("candidate", "7"), "adaptive-memory")


if __name__ == "__main__":
    unittest.main()

