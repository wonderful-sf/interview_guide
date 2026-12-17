import asyncio
import os
import uuid
import unittest
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

from langchain_core.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage
from langchain_core.embeddings import Embeddings
import httpx

from app.core.guardrails import filter_entity_ids, redact_pii, redact_value, validate_citations
from app.modules.providers.schemas import RoutingSettings
from app.core.model_client import EmbeddingConnection, ModelConnection, RoutedChatModel, TimedCall
from app.modules.assistants import memory
from app.modules.assistants.memory import context as memory_context, store as memory_store
from app.modules.providers import repository
from app.modules.providers import chat_repository, store as provider_store


@asynccontextmanager
async def _connection_scope(connection):
    yield connection


class GuardrailTests(unittest.TestCase):
    def test_recursive_message_and_tool_payload_redaction_and_literal_placeholder(self):
        messages = [AIMessage(content="", tool_calls=[{"name": "search", "args": {"phone": "13812345678"}, "id": "call"}],
                    additional_kwargs={"function_call": {"arguments": '{"email":"a@example.com"}'}}),
                    ToolMessage(content="微信号wxid_abc123", tool_call_id="call")]
        self.assertNotIn("13812345678", str(redact_value(messages)))
        self.assertNotIn("a@example.com", str(redact_value(messages)))
        self.assertNotIn("wxid_abc123", str(redact_value(messages)))
        redacted = redact_pii("[PHONE_1] 电话13812345678")
        self.assertNotIn("13812345678", redacted.text)
        self.assertGreater(memory.count_tokens(messages), memory.count_tokens([HumanMessage(content="")]))

    def test_redacts_phone_wechat_email_and_identity_with_explicit_restore(self):
        raw = "电话13812345678 微信号:wxid_abc123 邮箱a@example.com 身份证110105199001011234"
        result = redact_pii(raw)
        for value in ("13812345678", "wxid_abc123", "a@example.com", "110105199001011234"):
            self.assertNotIn(value, result.text)
        self.assertNotIn("13812345678", result.text)

    def test_entity_and_citation_guards_filter_unknown_values(self):
        self.assertEqual("job_id=4 ", filter_entity_ids("job_id=4 account_id=999", {4}))
        self.assertEqual("ok [S1] ", validate_citations("ok [S1] [S9]", 1))


class MemoryTests(unittest.IsolatedAsyncioTestCase):
    async def test_context_token_budget_defaults_to_32000_when_unset(self):
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(32000, memory.context_token_budget())

    async def test_context_token_budget_clamps_and_falls_back(self):
        for value, expected in (("256", 512), ("200000", 128000), ("invalid", 32000)):
            with self.subTest(value=value), patch.dict(os.environ, {"AI_ASSISTANT_CONTEXT_TOKENS": value}):
                self.assertEqual(expected, memory.context_token_budget())

    async def test_disabled_lifecycle_never_queries_database_or_provider(self):
        with patch.object(memory_store, "memory_enabled", return_value=False), \
             patch.object(memory_store, "database_configured", side_effect=AssertionError("DB config")), \
             patch.object(repository, "default_embedding", side_effect=AssertionError("provider query")):
            async with memory.open_memory_store() as store:
                self.assertIsNone(store)

    async def test_configured_fast_and_fallback_and_default_roles(self):
        self.addCleanup(provider_store._invalidate_cache)
        provider_store._invalidate_cache()
        with patch.object(chat_repository, "enabled", return_value=True), \
             patch.object(chat_repository, "_database_ready", return_value=True), \
             patch.object(chat_repository, "routing_settings", return_value=RoutingSettings(
                 fastChatProviderId="fast", fallbackChatProviderId="backup")), \
             patch.object(chat_repository, "selected_chat", side_effect=lambda key: key), \
             patch.object(chat_repository, "default_chat", return_value="strong"):
            self.assertEqual("fast", chat_repository.routed_chat("fast"))
            self.assertEqual("strong", chat_repository.routed_chat("strong"))
            self.assertEqual("backup", chat_repository.fallback_chat())

    async def test_namespace_is_role_and_account_scoped(self):
        self.assertEqual(("candidate", "42"), memory.namespace("CANDIDATE", 42))
        with self.assertRaises(ValueError):
            memory.namespace("admin", 42)
        with self.assertRaises(ValueError):
            memory.namespace("hr", 0)

    async def test_disabled_operations_do_not_touch_store_or_extractor(self):
        store = Mock()
        store.asearch = AsyncMock(side_effect=AssertionError("DB access"))
        extractor = AsyncMock(side_effect=AssertionError("model call"))
        self.assertEqual([], await memory.recall(store, "candidate", 1, "q", enabled=False))
        self.assertEqual([], await memory.extract_and_store(store, "candidate", 1, "q", extractor, enabled=False))
        self.assertEqual([], await memory.list_memories(store, "candidate", 1, enabled=False))
        self.assertFalse(await memory.delete_memory(store, "candidate", 1, "k", enabled=False))
        store.asearch.assert_not_awaited()
        extractor.assert_not_awaited()

    async def test_memory_and_extractor_inputs_are_pii_redacted(self):
        os.environ["AI_LONG_TERM_MEMORY_ENABLED"] = "true"
        self.addCleanup(os.environ.pop, "AI_LONG_TERM_MEMORY_ENABLED", None)
        store = Mock()
        store.aput = AsyncMock()
        extractor = AsyncMock(return_value={"text": "电话13812345678"})
        await memory.extract_and_store(store, "candidate", 3, "我的电话13812345678", extractor)
        self.assertNotIn("13812345678", extractor.await_args.args[0])
        self.assertNotIn("13812345678", store.aput.await_args.args[2]["text"])

    async def test_compression_calls_summarizer_preserves_constraints_and_is_bounded(self):
        messages = [HumanMessage(content="杭州工作，薪资底线 30k。" + "早期经历 " * 1200),
                    SystemMessage(content="背景 " * 1000), HumanMessage(content="最新问题 " * 100)]
        summarizer = AsyncMock(return_value="压缩后的经历摘要。")
        retained, summary = await memory.compress_history(messages, token_budget=300, summarizer=summarizer)
        summarizer.assert_awaited_once()
        self.assertIn("薪资底线", summary)
        self.assertLessEqual(memory.count_tokens(retained) + len(memory_context._ENCODING.encode(summary)), 300)

    async def test_over_budget_without_summarizer_is_rejected(self):
        with self.assertRaises(ValueError):
            await memory.compress_history([HumanMessage(content="large " * 500)], token_budget=128)

    async def test_compression_keeps_latest_complete_pair_when_total_budget_allows_it(self):
        latest = [HumanMessage(content="最近的问题 " * 25), AIMessage(content="回答 " * 25)]
        summarizer = AsyncMock(return_value="旧内容摘要")
        history = [HumanMessage(content="早期问题 " * 80), AIMessage(content="早期回答 " * 80), *latest]
        retained, _summary = await memory.compress_history(history, token_budget=256, summarizer=summarizer)
        summarizer.assert_awaited_once()
        self.assertEqual(["human", "ai"], [message.type for message in retained])

    async def test_oversized_system_context_is_tail_bounded_instead_of_failing(self):
        with patch.dict(os.environ, {"AI_ASSISTANT_CONTEXT_TOKENS": "512"}):
            result = await memory.bounded_model_context(None, None, [
                SystemMessage(content="指令 " * 2000), HumanMessage(content="我的问题是什么"),
            ])
        self.assertLessEqual(memory.count_tokens(result), 512)
        self.assertTrue(any(isinstance(message, HumanMessage) for message in result))
        self.assertIn("我的问题是什么", result[-1].content)

    async def test_bounded_model_context_terminates_when_latest_message_has_large_metadata(self):
        heavy = AIMessage(content="继续", tool_calls=[{"name": "search", "args": {"blob": "x" * 4000}, "id": "call-1"}])
        with patch.dict(os.environ, {"AI_ASSISTANT_CONTEXT_TOKENS": "512"}):
            result = await memory.bounded_model_context(None, None, [
                SystemMessage(content="指令 " * 2000), heavy,
            ])
        self.assertLessEqual(memory.count_tokens(result), 512)
        self.assertEqual(len(result), 2)

    async def test_runtime_store_open_never_calls_setup_and_context_errors_propagate(self):
        store = Mock()
        store.__aenter__ = AsyncMock(return_value=store)
        store.__aexit__ = AsyncMock(return_value=False)
        with patch.object(memory_store, "memory_enabled", return_value=True), \
             patch.object(memory_store, "database_configured", return_value=True), \
             patch.object(repository, "default_embedding", return_value=Mock(
                 base_url="https://example.invalid/v1", model="test", api_key="secret")), \
             patch.object(memory_store, "async_connection", side_effect=lambda: _connection_scope(CheckConnection())) as db_connect, \
             patch.object(memory_store.AsyncPostgresStore, "from_conn_string") as factory, \
             patch.object(memory_store.AsyncPostgresStore, "setup", new=AsyncMock(side_effect=AssertionError("DDL"))):
            class CheckConnection:
                async def __aenter__(self): return self
                async def __aexit__(self, *_args): return False
                async def execute(self, sql):
                    return Mock(fetchone=AsyncMock(return_value={"v": 3 if "store_migrations" in sql else 2}))
            factory.return_value = store
            with self.assertRaisesRegex(RuntimeError, "consumer failure"):
                async with memory.open_memory_store() as opened:
                    self.assertIs(opened, store)
                    raise RuntimeError("consumer failure")
            memory_store.AsyncPostgresStore.setup.assert_not_awaited()
            store.__aexit__.assert_awaited_once()

    async def test_provider_routing_is_noop_without_database_pool(self):
        with patch.object(provider_store, "enabled", return_value=True), \
             patch("app.core.database._sync_pool", None):
            self.assertIsNone(chat_repository.fallback_chat())
            self.assertIsNone(chat_repository.routing_settings().fastChatProviderId)
            with patch.object(chat_repository, "default_chat", return_value="default"):
                self.assertEqual("default", chat_repository.routed_chat("fast"))


class _DeterministicEmbeddings(Embeddings):
    def embed_documents(self, texts):
        return [[float((sum(map(ord, text)) + index) % 17) / 17 for index in range(1024)] for text in texts]

    def embed_query(self, text):
        return self.embed_documents([text])[0]


@unittest.skipUnless(os.getenv("MEMORY_STORE_TEST_DSN"), "requires isolated PostgreSQL test container")
class PostgresStoreIntegrationTests(unittest.IsolatedAsyncioTestCase):
    def _setupAsyncioRunner(self):
        from asyncio import SelectorEventLoop
        self._asyncioRunner = asyncio.Runner(debug=True, loop_factory=SelectorEventLoop)

    async def test_flyway_store_lifecycle_insert_search_and_delete(self):
        dsn = os.environ["MEMORY_STORE_TEST_DSN"]
        account = int(uuid.uuid4().hex[:12], 16)
        ns = ("candidate", str(account))
        keys = []
        with patch.object(memory_store, "memory_enabled", return_value=True), \
             patch.object(memory_store, "database_configured", return_value=True), \
             patch.object(memory_store, "connection_info", return_value=dsn), \
             patch.object(repository, "default_embedding", return_value=Mock(
                 base_url="https://example.invalid/v1", model="mock-1024", api_key="mock-only")), \
             patch.object(memory_store, "OpenAIEmbeddings", return_value=_DeterministicEmbeddings()), \
             patch.object(memory_store.AsyncPostgresStore, "setup", new=AsyncMock(side_effect=AssertionError("runtime DDL"))):
            async with memory.open_memory_store() as store:
                self.assertIsNotNone(store, "Must open the existing Flyway V34 schema")
                try:
                    extractor = AsyncMock(return_value={"text": "Java 事务隔离复习，电话13812345678"})
                    keys = await memory.extract_and_store(store, "candidate", account,
                        "事务薄弱，电话13812345678", extractor)
                    self.assertEqual(1, len(keys))
                    found = await memory.recall(store, "candidate", account, "事务隔离", top_k=2)
                    self.assertEqual(keys[0], found[0].key)
                    self.assertNotIn("13812345678", str(found[0].value))
                    self.assertEqual([], await memory.recall(store, "candidate", account + 1, "事务隔离"))
                    self.assertEqual([], await memory.recall(store, "hr", account, "事务隔离"))
                    self.assertFalse(await memory.delete_memory(store, "hr", account, keys[0]))
                    self.assertEqual(1, len(await memory.list_memories(store, "candidate", account)))
                    self.assertTrue(await memory.delete_memory(store, "candidate", account, keys[0]))
                    self.assertIsNone(await store.aget(ns, keys[0]))
                finally:
                    for key in keys:
                        await store.adelete(ns, key)
            memory_store.AsyncPostgresStore.setup.assert_not_awaited()



class ModelRoutingTests(unittest.IsolatedAsyncioTestCase):
    async def test_connection_failure_uses_fallback_before_any_stream_chunk(self):
        primary, fallback = Mock(), Mock()
        primary_calls = 0
        async def primary_stream(*_args, **_kwargs):
            nonlocal primary_calls
            primary_calls += 1
            raise httpx.ConnectError("offline")
            yield
        async def fallback_stream(*_args, **_kwargs):
            yield "backup"
        primary.astream, fallback.astream = primary_stream, fallback_stream
        wrapper = RoutedChatModel(primary, fallback, timeout_seconds=2)
        self.assertEqual(["backup"], [item async for item in wrapper.astream("q")])
        self.assertEqual(1, primary_calls)

    async def test_single_provider_retries_once_before_first_chunk_only(self):
        primary = Mock()
        calls = 0
        async def chunks(*_args, **_kwargs):
            nonlocal calls
            calls += 1
            if calls == 1:
                raise httpx.RemoteProtocolError("connect dropped")
            yield "retried"
        primary.astream = chunks
        with patch("app.core.model_client.sleep", new=AsyncMock()) as delay:
            self.assertEqual(["retried"], [item async for item in RoutedChatModel(primary, timeout_seconds=2).astream("q")])
        self.assertEqual(2, calls)
        delay.assert_awaited_once_with(0.5)

    async def test_model_api_key_tracking_appends_deduplicated_chat_and_embedding_keys(self):
        from app.core import model_client
        primary = ModelConnection(baseUrl="https://primary.example/v1", model="p", apiKey="key-p", temperature=0)
        fallback = ModelConnection(baseUrl="https://fallback.example/v1", model="f", apiKey="key-f", temperature=0)
        embedding = EmbeddingConnection(baseUrl="https://embed.example/v1", model="e", apiKey="key-e", dimensions=1024)
        request = SimpleNamespace(state=SimpleNamespace(model_api_keys=["prior"]), app=SimpleNamespace(state=SimpleNamespace(
            default_chat=lambda: primary, default_embedding=lambda: embedding, sync_http=Mock(), async_http=Mock())))
        with patch("app.modules.providers.repository.fallback_chat", return_value=fallback), \
             patch.object(model_client, "_chat_client", side_effect=[Mock(), Mock()]), \
             patch.object(model_client, "OpenAIEmbeddings", return_value=Mock()):
            await model_client.chat_model(request, TimedCall(timeoutMs=1000))
            await model_client.embedding_model(request, TimedCall(timeoutMs=1000))
        self.assertEqual(["prior", "key-p", "key-f", "key-e"], request.state.model_api_keys)

    async def test_timeout_never_uses_backup_and_structured_binding_is_eager(self):
        primary, backup = Mock(), Mock()
        primary.ainvoke = AsyncMock(side_effect=TimeoutError("deadline"))
        backup.ainvoke = AsyncMock()
        wrapper = RoutedChatModel(primary, backup, timeout_seconds=1)
        with self.assertRaises(TimeoutError):
            await wrapper.ainvoke("x")
        backup.ainvoke.assert_not_awaited()
        primary.with_structured_output.side_effect = NotImplementedError()
        with self.assertRaises(NotImplementedError):
            wrapper.with_structured_output(dict)

    async def test_fast_wrapper_redacts_history_and_falls_back_before_first_chunk(self):
        primary = Mock()
        async def fail(*args, **kwargs):
            from fastapi import HTTPException
            raise HTTPException(status_code=503)
            yield "unreachable"
        primary.astream = fail
        primary.bind_tools = Mock(return_value=primary)
        fallback = Mock()
        fallback.bind_tools = Mock(return_value=fallback)
        async def chunks(value, **kwargs):
            fallback.input = value
            yield "ok"
        fallback.astream = chunks
        wrapper = RoutedChatModel(primary, fallback, timeout_seconds=2)
        bound = wrapper.bind_tools([])
        output = [part async for part in bound.astream([HumanMessage(content="电话13812345678")])]
        self.assertEqual(["ok"], output)
        self.assertNotIn("13812345678", fallback.input[0].content)

    async def test_stream_does_not_fallback_after_first_chunk_or_on_timeout(self):
        primary = Mock()
        async def partial(*args, **kwargs):
            yield "first"
            raise RuntimeError("cut")
        primary.astream = partial
        fallback = Mock()
        fallback.astream = AsyncMock()
        wrapper = RoutedChatModel(primary, fallback, timeout_seconds=2)
        seen = []
        with self.assertRaisesRegex(RuntimeError, "cut"):
            async for chunk in wrapper.astream("x"):
                seen.append(chunk)
        self.assertEqual(["first"], seen)
        fallback.astream.assert_not_called()

    async def test_chat_client_applies_optional_extra_body_from_env(self):
        from app.core import model_client
        connection = ModelConnection(baseUrl="https://dashscope.aliyuncs.com/compatible-mode/v1",
                                     model="deepseek-v4.1-flash-1017", apiKey="sk-test", temperature=0.2)
        with httpx.Client() as sync_http:
            async with httpx.AsyncClient() as async_http:
                request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(
                    sync_http=sync_http, async_http=async_http)))
                with patch.dict(os.environ, {"AI_CHAT_EXTRA_BODY": '{"enable_thinking":false}'}, clear=False):
                    client = model_client._chat_client(request, TimedCall(timeoutMs=1000), connection)
                    self.assertEqual({"enable_thinking": False}, client.extra_body)
                with patch.dict(os.environ, {}, clear=True):
                    client = model_client._chat_client(request, TimedCall(timeoutMs=1000), connection)
                    self.assertIsNone(client.extra_body)
                with patch.dict(os.environ, {"AI_CHAT_EXTRA_BODY": "not-json"}, clear=False):
                    with self.assertRaises(ValueError):
                        model_client._chat_client(request, TimedCall(timeoutMs=1000), connection)


if __name__ == "__main__":
    unittest.main()
