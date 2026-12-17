"""Offline graph integration boundaries for context, memory, model tiers and privacy."""
import asyncio
import json
import unittest
from contextlib import asynccontextmanager, contextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

from fastapi.testclient import TestClient
from langchain_core.callbacks import BaseCallbackHandler
from langchain_core.messages import AIMessage, AIMessageChunk, HumanMessage, SystemMessage, ToolMessage
from langchain_core.runnables import RunnableLambda
from langgraph.checkpoint.memory import MemorySaver

from app.core import generation
from app.core.model_client import TimedCall
from app.main import app
from app.modules.assistants import memory, router
from app.modules.assistants.memory import context as memory_context, store as memory_store
from app.modules.assistants.candidate import nodes as candidate_nodes
from app.modules.assistants.hr import nodes as hr_nodes


@asynccontextmanager
async def _memory_connection(connection):
    yield connection
from app.modules.assistants.java_client import JavaAssistantClient
from app.modules.assistants.schemas import CandidateInput, HrContext, ProfileContext


class _Model(RunnableLambda):
    def __init__(self):
        super().__init__(self.respond)
        self.inputs = []
        self.answer = "已整理建议。"

    def respond(self, messages):
        self.inputs.append(messages)
        system = messages[0].content
        if system.startswith("压缩"):
            return AIMessage(content="已压缩历史事实。")
        if system.startswith("从对话抽取"):
            return AIMessage(content=json.dumps({"facts": ["希望在杭州工作，电话13812345678"]}, ensure_ascii=False))
        return AIMessage(content='{"intent":"GENERAL_CHAT"}')

    def bind_tools(self, *_args, **_kwargs):
        return self

    async def astream(self, messages, **_kwargs):
        self.inputs.append(messages)
        yield AIMessageChunk(content=self.answer)


class AssistantMemoryIntegrationTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict("os.environ", {"AI_LONG_TERM_MEMORY_ENABLED": "false"}))
        self.model, self.tiers = _Model(), []
        async def factory(request, options, *, tier="strong"):
            self.tiers.append(tier)
            return self.model
        for module in (generation, candidate_nodes, hr_nodes):
            self.enterContext(patch.object(module, "chat_model", factory))
        self.saver = MemorySaver()
        self.enterContext(patch.object(app.state, "checkpoint_saver_override", self.saver, create=True))
        self.client = self.enterContext(TestClient(app))
        self.java = AsyncMock(spec=JavaAssistantClient)
        self.java.get_profile_context.return_value = ProfileContext()
        self.java.get_hr_context.return_value = HrContext(published_jobs=[])
        self.enterContext(patch.object(app.state, "java_assistant_client", self.java))
        self.store = Mock()
        self.store.asearch = AsyncMock(return_value=[SimpleNamespace(value={"text": "事务隔离是薄弱点"})])
        self.store.aput = AsyncMock()
        self.enterContext(patch.object(app.state, "memory_store", self.store))

    def stream(self, role="candidate", *, question="你好", headers=None):
        response = self.client.post(f"/internal/v1/ai/assistant/{role}/stream", json={
            "timeoutMs": 60000, "input": {"threadId": f"{role}-memory-it",
            "accountId": 17, "question": question}}, headers=headers or {})
        self.assertEqual(200, response.status_code)
        frames = [(lines[0][7:], json.loads(lines[1][6:])) for lines in
                  (frame.splitlines() for frame in response.text.strip().split("\n\n"))]
        self.assertEqual("done", frames[-1][0], response.text)
        return frames

    def state(self, role="candidate"):
        graph = getattr(app.state, f"{role}_graph")
        return self.client.portal.call(graph.aget_state, {"configurable": {"thread_id": f"{role}-memory-it"}}).values

    def test_graph_input_and_model_history_are_redacted_before_callbacks(self):
        inputs = []
        class Capture(BaseCallbackHandler):
            def on_chain_start(self, serialized, values, *, parent_run_id=None, **kwargs):
                if parent_run_id is None:
                    inputs.append(values)
        @contextmanager
        def trace(*args):
            yield {"callbacks": [Capture()]}
        with patch.object(router, "assistant_trace", trace):
            self.stream(question="电话13812345678 邮箱a@example.com")
        self.assertTrue(inputs)
        self.assertNotIn("13812345678", str(inputs))
        self.assertNotIn("a@example.com", str(self.model.inputs))
        self.assertNotIn("13812345678", str(self.state()))
        self.assertEqual(["strong"], self.tiers)
        self.store.asearch.assert_not_awaited()
        self.store.aput.assert_not_awaited()

    def test_both_roles_recall_own_namespace_inject_and_schedule_redacted_fast_write(self):
        with patch.object(memory_store, "memory_enabled", return_value=True):
            for role in ("candidate", "hr"):
                self.stream(role)
                self.assertIn("事务隔离是薄弱点", str(self.model.inputs))
                async def drain():
                    await asyncio.gather(*list(app.state.memory_tasks))
                    await asyncio.sleep(0)
                self.client.portal.call(drain)
                self.assertEqual(set(), app.state.memory_tasks)
        self.assertEqual({("candidate", "17"), ("hr", "17")},
                         {call.args[0] for call in self.store.asearch.await_args_list})
        self.assertEqual({("candidate", "17"), ("hr", "17")},
                         {call.args[0] for call in self.store.aput.await_args_list})
        self.assertNotIn("13812345678", str(self.store.aput.await_args_list))
        self.assertEqual(3, self.tiers.count("fast"))  # HR routing and two extractors.

    def test_per_message_opt_out_clears_recalled_context_and_never_touches_store(self):
        with patch.object(memory_store, "memory_enabled", return_value=True):
            self.stream(headers={"X-Assistant-Memory-Enabled": "false"})
        self.store.asearch.assert_not_awaited()
        self.store.aput.assert_not_awaited()
        self.assertEqual([], self.state()["recalled_memories"])
        self.assertEqual(["strong"], self.tiers)
        self.assertEqual(set(), app.state.memory_tasks)

    def test_expired_deadline_skips_memory_lookup_before_graph(self):
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(memory_store=Mock())))
        async def run():
            return await memory.recalled_context(request, "candidate", 1, "q",
                                                 enabled=True, timeout_seconds=0)
        with patch.object(memory_store, "memory_enabled", return_value=True):
            self.assertEqual([], asyncio.run(run()))
        request.app.state.memory_store.asearch.assert_not_called()

    def test_small_histories_keep_more_than_five_turns_without_summary_calls(self):
        for index in range(7):
            self.stream(question=f"问题{index}")
        self.assertEqual(7, len(self.state()["history"]))
        self.assertEqual("", self.state()["conversation_summary"])
        self.assertEqual(["strong"] * 7, self.tiers)

    def test_candidate_agent_uses_single_strong_call_even_when_fast_route_is_configured(self):
        frames = self.stream()
        self.assertEqual(["strong"], self.tiers)
        self.assertEqual(1, sum(event == "chunk" for event, _ in frames))

    def test_summary_is_checkpointed_and_injected_on_following_turn(self):
        history = [{"question": "目标城市杭州，薪资底线30k。" + "旧经历 " * 1200,
                    "answer": "旧回答 " * 600} for _ in range(4)]
        config = {"configurable": {"thread_id": "candidate-memory-it"}}
        self.client.portal.call(app.state.candidate_graph.aupdate_state, config,
                                {"account_id": 17, "history": history})
        with patch.dict("os.environ", {"AI_ASSISTANT_CONTEXT_TOKENS": "2000"}):
            self.stream()
            saved = self.state()
            self.assertIn("薪资底线30k", saved["conversation_summary"])
            self.assertLess(memory.count_tokens(memory.history_context(saved)), 2000)
            self.stream(question="继续")
        self.assertIn("fast", self.tiers)
        self.assertIn("历史摘要与硬约束", str(self.model.inputs[-1]))

    def test_unknown_citations_and_entity_links_do_not_reach_chunks_or_done(self):
        self.model.answer = "建议 [S99] job_id=999 /jobs/999 电话13812345678"
        frames = self.stream()
        wire = str(frames)
        for forbidden in ("[S99]", "job_id=999", "/jobs/999", "13812345678"):
            self.assertNotIn(forbidden, wire)


class MemoryFailureAndLifecycleTests(unittest.IsolatedAsyncioTestCase):
    async def test_router_preprocessing_uses_remaining_deadline_for_recall_and_summary(self):
        graph = Mock()
        graph.aget_state = AsyncMock(return_value=SimpleNamespace(values={}, next=(), interrupts=()))
        async def stream(*_args, **_kwargs):
            yield "values", {"answer": "ok", "intent": "GENERAL_CHAT", "cards": [],
                             "need_clarification": False, "clarify_question": None}
        graph.astream = stream
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(
            candidate_graph=graph, java_assistant_client=None)), state=SimpleNamespace(request_id="deadline-test"),
            headers={})
        turn = CandidateInput(threadId="deadline", accountId=17, question="hi")
        options = generation.GenerationRequest(timeoutMs=1000, input=turn)
        @contextmanager
        def trace(*args): yield {}
        with patch.object(router, "monotonic", side_effect=[100.6, 100.7]), \
             patch.object(router, "assistant_trace", trace), \
             patch.object(router.memory, "recalled_context", new=AsyncMock(return_value=[])) as recall, \
             patch.object(router.memory, "compress_turns", new=AsyncMock(return_value={"history": [], "conversation_summary": ""})) as compress, \
             patch.object(router.memory, "schedule_memory_write"):
            frames = [item async for item in router.assistant_events(request, options, turn, router.CANDIDATE, 101.0)]
        self.assertTrue(frames)
        self.assertAlmostEqual(0.4, recall.await_args.kwargs["timeout_seconds"])
        self.assertLessEqual(compress.await_args.args[1].timeout_ms, 301)
        self.assertGreaterEqual(compress.await_args.args[1].timeout_ms, 299)

    async def test_store_consumer_error_closes_store_and_both_embedding_clients(self):
        import httpx
        sync, async_client = httpx.Client(), httpx.AsyncClient()
        store = Mock()
        store.__aenter__ = AsyncMock(return_value=store)
        store.__aexit__ = AsyncMock(return_value=False)
        class CheckConnection:
            async def __aenter__(self): return self
            async def __aexit__(self, *_args): return False
            async def execute(self, sql):
                return Mock(fetchone=AsyncMock(return_value={"v": 3 if "store_migrations" in sql else 2}))
        with patch.object(memory_store, "memory_enabled", return_value=True), \
             patch.object(memory_store, "database_configured", return_value=True), \
             patch("app.modules.providers.repository.default_embedding", return_value=Mock()), \
             patch.object(memory_store.httpx, "Client", return_value=sync), \
             patch.object(memory_store.httpx, "AsyncClient", return_value=async_client), \
             patch.object(memory_store, "OpenAIEmbeddings") as embeddings, \
             patch.object(memory_store, "async_connection", side_effect=lambda: _memory_connection(CheckConnection())), \
             patch.object(memory_store.AsyncPostgresStore, "from_conn_string", return_value=store) as factory:
            with self.assertRaisesRegex(RuntimeError, "consumer"):
                async with memory.open_memory_store() as opened:
                    self.assertIs(opened, store)
                    self.assertFalse(sync.is_closed)
                    self.assertFalse(async_client.is_closed)
                    raise RuntimeError("consumer")
            self.assertTrue(sync.is_closed)
            self.assertTrue(async_client.is_closed)
            store.__aexit__.assert_awaited_once()
            self.assertIs(sync, embeddings.call_args.kwargs["http_client"])
            self.assertIs(async_client, embeddings.call_args.kwargs["http_async_client"])
            self.assertEqual(5, factory.call_args.kwargs["pool_config"]["timeout"])
            self.assertEqual(5, factory.call_args.kwargs["pool_config"]["kwargs"]["connect_timeout"])

    async def test_recall_and_background_write_failure_degrade_without_sensitive_logs(self):
        store = Mock(asearch=AsyncMock(side_effect=RuntimeError("PII13812345678 key-secret")),
                     aput=AsyncMock(side_effect=RuntimeError("key-secret")))
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(memory_store=store, memory_tasks=set())))
        with patch.object(memory_store, "memory_enabled", return_value=True), \
             patch.object(generation, "structured_result", new=AsyncMock(return_value=memory.MemoryFacts(facts=["事实"]))), \
             self.assertLogs(memory_store.logger, level="WARNING") as logs:
            self.assertEqual([], await memory.recalled_context(request, "candidate", 17, "query"))
            task = memory.schedule_memory_write(request, TimedCall(timeoutMs=1000), "candidate", 17, "事实")
            await task
            await asyncio.sleep(0)
        self.assertEqual(set(), request.app.state.memory_tasks)
        self.assertNotIn("13812345678", str(logs.output))
        self.assertNotIn("key-secret", str(logs.output))

    async def test_tool_context_is_token_bounded_redacted_and_summarized(self):
        messages = [SystemMessage(content="必须遵守系统任务。"), HumanMessage(content="问题"),
                    AIMessage(content="", tool_calls=[{"name": "tool", "args": {"q": "电话13812345678"}, "id": "c"}]),
                    ToolMessage(content="工具结果 " * 2000, tool_call_id="c"), HumanMessage(content="继续")]
        with patch.dict("os.environ", {"AI_ASSISTANT_CONTEXT_TOKENS": "512"}), \
             patch.object(memory_context, "_summarize", new=AsyncMock(return_value="工具事实摘要")) as summarize:
            bounded = await memory.bounded_model_context(None, TimedCall(timeoutMs=1000), messages)
        self.assertLessEqual(memory.count_tokens(bounded), 512)
        self.assertEqual(messages[0].content, bounded[0].content)
        summarize.assert_awaited_once()
        self.assertNotIn("13812345678", str(summarize.await_args))
        self.assertFalse(any(isinstance(item, ToolMessage) for item in bounded))

    async def test_store_initialization_failure_closes_both_http_clients_before_yield(self):
        sync, async_client = Mock(), Mock()
        sync.__enter__ = Mock(return_value=sync)
        sync.__exit__ = Mock(return_value=False)
        async_client.__aenter__ = AsyncMock(return_value=async_client)
        async_client.__aexit__ = AsyncMock(return_value=False)
        with patch.object(memory_store, "memory_enabled", return_value=True), \
             patch.object(memory_store, "database_configured", return_value=True), \
             patch("app.modules.providers.repository.default_embedding", return_value=Mock()), \
             patch.object(memory_store.httpx, "Client", return_value=sync), \
             patch.object(memory_store.httpx, "AsyncClient", return_value=async_client), \
             patch.object(memory_store, "OpenAIEmbeddings", side_effect=RuntimeError("initialization")), \
             self.assertLogs(memory_store.logger, level="WARNING"):
            async with memory.open_memory_store() as opened:
                self.assertIsNone(opened)
                sync.__exit__.assert_called_once()
                async_client.__aexit__.assert_awaited_once()
        sync.__exit__.assert_called_once()
        async_client.__aexit__.assert_awaited_once()
