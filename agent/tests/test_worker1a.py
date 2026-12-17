import unittest
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

from fastapi import HTTPException
import httpx
from langchain_core.exceptions import OutputParserException
from pydantic import BaseModel, Field, ValidationError

from app.core import database, generation, tracing
from app.core.model_client import TimedCall
from app import main
from app.modules.providers import repository
from app.modules.providers import store as provider_store


class Score(BaseModel):
    value: int = Field(ge=0, le=100)


class DatabasePoolTests(unittest.IsolatedAsyncioTestCase):
    async def test_sync_and_async_pool_accessors_share_lifecycle_and_close(self):
        sync = MagicMock()
        sync.connection.return_value.__enter__.return_value = "sync-connection"
        async_pool = MagicMock()
        async_pool.open = AsyncMock()
        async_pool.close = AsyncMock()
        async_connection = AsyncMock()
        async_pool.connection.return_value.__aenter__.return_value = "async-connection"
        with (
            patch.object(database, "database_configured", return_value=True),
            patch.object(database, "ConnectionPool", return_value=sync),
            patch.object(database, "AsyncConnectionPool", return_value=async_pool),
            patch.object(database, "connection_info", return_value="host=isolated.invalid"),
        ):
            async with database.open_pools():
                with database.connect() as conn:
                    self.assertEqual(conn, "sync-connection")
                async with database.async_connection() as conn:
                    self.assertEqual(conn, "async-connection")
                async with database.aconnect() as conn:
                    self.assertEqual(conn, "async-connection")
            sync.close.assert_called_once()
            async_pool.close.assert_awaited_once()
        with self.assertRaisesRegex(RuntimeError, "同步连接池尚未打开"):
            with database.connect():
                pass

    async def test_empty_database_environment_does_not_create_pools(self):
        with patch.object(database, "database_configured", return_value=False):
            async with database.open_pools():
                self.assertIsNone(database._sync_pool)
                self.assertIsNone(database._async_pool)


class GenerationTests(unittest.IsolatedAsyncioTestCase):
    async def invoke(self, model):
        request = SimpleNamespace(state=SimpleNamespace())
        with patch.object(generation, "chat_model", AsyncMock(return_value=model)):
            return await generation.structured_result(
                request, TimedCall(timeoutMs=1000), "system", "user", Score,
            )

    async def test_native_structured_output_is_preferred(self):
        expected = Score(value=83)
        runnable = MagicMock()
        runnable.ainvoke = AsyncMock(return_value=expected)
        model = MagicMock()
        model.with_structured_output.return_value = runnable
        result = await self.invoke(model)
        model.with_structured_output.assert_called_once_with(
            Score, method="json_schema", strict=False, include_raw=True,
        )
        self.assertEqual(result, expected)
        runnable.ainvoke.assert_awaited_once()

    async def test_validation_failure_gets_exactly_one_correction(self):
        runnable = MagicMock()
        runnable.ainvoke = AsyncMock(side_effect=[{"value": 120}, {"value": 80}])
        model = MagicMock()
        model.with_structured_output.return_value = runnable
        self.assertEqual(await self.invoke(model), Score(value=80))
        self.assertEqual(runnable.ainvoke.await_count, 2)

    async def test_second_validation_failure_is_parser_error_for_hr_fallback(self):
        runnable = MagicMock()
        runnable.ainvoke = AsyncMock(side_effect=[{"value": 120}, {"value": 140}])
        model = MagicMock()
        model.with_structured_output.return_value = runnable
        with self.assertRaises(HTTPException) as raised:
            await self.invoke(model)
        self.assertEqual(raised.exception.status_code, 502)
        self.assertIsInstance(raised.exception.__cause__, OutputParserException)
        self.assertIsInstance(raised.exception.__cause__.__cause__, ValidationError)
        self.assertEqual(runnable.ainvoke.await_count, 2)

    async def test_raw_wrapper_validation_error_corrects_using_parsed_result(self):
        runnable = MagicMock()
        runnable.ainvoke = AsyncMock(side_effect=[
            {"raw": "invalid", "parsed": None, "parsing_error": ValueError("invalid JSON")},
            {"raw": "{\"value\": 80}", "parsed": {"value": 80}, "parsing_error": None},
        ])
        model = MagicMock()
        model.with_structured_output.return_value = runnable
        self.assertEqual(await self.invoke(model), Score(value=80))
        self.assertEqual(runnable.ainvoke.await_count, 2)

    async def test_invalid_raw_wrapper_after_correction_exposes_parser_error(self):
        runnable = MagicMock()
        runnable.ainvoke = AsyncMock(side_effect=[
            {"raw": "invalid", "parsed": None, "parsing_error": ValueError("first parse failed")},
            {"raw": "still invalid", "parsed": None, "parsing_error": ValueError("second parse failed")},
        ])
        model = MagicMock()
        model.with_structured_output.return_value = runnable
        with self.assertRaises(HTTPException) as raised:
            await self.invoke(model)
        self.assertEqual(raised.exception.status_code, 502)
        self.assertIsInstance(raised.exception.__cause__, OutputParserException)
        self.assertEqual(runnable.ainvoke.await_count, 2)

    async def test_legacy_model_uses_text_parser_fallback(self):
        class LegacyModel:
            def __or__(self, parser):
                class Parsed:
                    async def ainvoke(self, _messages):
                        from langchain_core.messages import AIMessage
                        return parser.invoke(AIMessage(content='{"value": 73}'))
                return Parsed()

        self.assertEqual(await self.invoke(LegacyModel()), Score(value=73))

    async def test_value_error_maps_to_502(self):
        with self.assertRaises(HTTPException) as raised:
            async with generation.generation_timeout(TimedCall(timeoutMs=1000)):
                raise ValueError("bad response")
        self.assertEqual(raised.exception.status_code, 502)
        self.assertIsInstance(raised.exception.__cause__, ValueError)

    async def test_httpx_timeout_and_transport_errors_map_to_gateway_errors(self):
        for error, status in ((httpx.ReadTimeout("timeout"), 504), (httpx.ConnectError("offline"), 502)):
            with self.subTest(error=type(error).__name__):
                with self.assertRaises(HTTPException) as raised:
                    async with generation.generation_timeout(TimedCall(timeoutMs=1000)):
                        raise error
                self.assertEqual(raised.exception.status_code, status)


class TracingTests(unittest.TestCase):
    def test_empty_or_false_environment_is_noop(self):
        for value in (None, "", "false"):
            env = {"LANGFUSE_PUBLIC_KEY": "public", "LANGFUSE_SECRET_KEY": "secret"}
            if value is not None:
                env["LANGFUSE_ENABLED"] = value
            with patch.dict("os.environ", env, clear=True), patch.object(tracing, "get_client") as client:
                with tracing.assistant_trace("req-1", "thread-2", 7, "CANDIDATE") as config:
                    self.assertEqual(config["callbacks"], [])
                    self.assertEqual(config["configurable"]["thread_id"], "thread-2")
                    self.assertEqual(config["metadata"]["role"], "CANDIDATE")
                client.assert_not_called()

    def test_enabled_trace_uses_seed_and_propagates_typed_identity(self):
        client = MagicMock()
        observation = MagicMock()
        observation.__enter__.return_value = observation
        client.start_as_current_observation.return_value = observation
        attrs = MagicMock()
        attrs.__enter__.return_value = None
        handler = object()
        with (
            patch.dict("os.environ", {
                "LANGFUSE_ENABLED": "true", "LANGFUSE_PUBLIC_KEY": "pk",
                "LANGFUSE_SECRET_KEY": "sk",
            }, clear=True),
            patch.object(tracing, "get_client", return_value=client),
            patch.object(tracing, "_initialized", True),
            patch.object(tracing.Langfuse, "create_trace_id", return_value="trace-id") as create_id,
            patch.object(tracing, "propagate_attributes", return_value=attrs) as propagate,
            patch.object(tracing, "_SafeCallbackHandler", return_value=handler),
        ):
            with tracing.assistant_trace("request-9", "thread-4", 42, "HR") as config:
                self.assertEqual(config["callbacks"], [handler])
                self.assertEqual(config["configurable"]["thread_id"], "thread-4")
            create_id.assert_called_once_with(seed="request-9")
            client.start_as_current_observation.assert_called_once_with(
                as_type="span", name="assistant.request", trace_context={"trace_id": "trace-id"},
            )
            propagate.assert_called_once_with(
                session_id="thread-4", user_id="42", metadata={"role": "HR"},
            )

    def test_shutdown_failure_is_swallowed(self):
        tracing._client_used = True
        with patch.object(tracing, "get_client", side_effect=RuntimeError("shutdown")):
            tracing.shutdown_tracing()
        self.assertFalse(tracing._client_used)


class MainLifespanTests(unittest.IsolatedAsyncioTestCase):
    async def test_lifespan_opens_and_closes_resources_without_database(self):
        @asynccontextmanager
        async def no_pools():
            yield

        @asynccontextmanager
        async def no_checkpointer(_override):
            yield None

        with (
            patch.object(main, "open_pools", no_pools),
            patch.object(main, "open_checkpointer", no_checkpointer),
            patch.object(main, "shutdown_tracing") as shutdown,
        ):
            async with main.lifespan(main.app):
                self.assertIsNotNone(main.app.state.sync_http)
                self.assertIsNotNone(main.app.state.async_http)
                self.assertIsNone(main.app.state.checkpointer)
            shutdown.assert_called_once()


class ProviderCacheTests(unittest.TestCase):
    def setUp(self):
        provider_store._invalidate_cache()

    def tearDown(self):
        provider_store._invalidate_cache()

    def test_short_ttl_caches_then_expires(self):
        load = MagicMock(side_effect=["first", "second"])
        with patch.object(provider_store, "monotonic", side_effect=[0, 0, 0, 3, 3]):
            self.assertEqual(provider_store._cached("x", load), "first")
            self.assertEqual(provider_store._cached("x", load), "first")
            self.assertEqual(provider_store._cached("x", load), "second")
        self.assertEqual(load.call_count, 2)

    def test_settings_write_invalidates_cached_provider_values(self):
        provider_store._cached("write-test", lambda: "stale")
        fake_connection = MagicMock()
        fake_connection.__enter__.return_value = fake_connection
        with patch.object(provider_store, "connect", return_value=fake_connection):
            with provider_store.settings(write=True):
                pass
        self.assertNotIn("write-test", provider_store._cache)
