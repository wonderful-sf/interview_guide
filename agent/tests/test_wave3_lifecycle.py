import asyncio
import logging
import unittest
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

from langgraph.checkpoint.memory import MemorySaver

from app import main
from app.common import error_logging
from app.core import tracing
from app.modules.interview import interviewer_router


class LifecycleTests(unittest.IsolatedAsyncioTestCase):
    async def test_shared_saver_and_memory_tasks_close_before_store(self):
        saver = MemorySaver()
        store = object()
        cancelled = asyncio.Event()
        @asynccontextmanager
        async def pools():
            yield
        @asynccontextmanager
        async def checkpoints(_override):
            yield saver
        @asynccontextmanager
        async def memories():
            yield store
            self.assertTrue(cancelled.is_set())
        async def background():
            try:
                await asyncio.Event().wait()
            finally:
                cancelled.set()
        with (patch.object(main, "open_pools", pools),
              patch.object(main, "open_checkpointer", checkpoints),
              patch.object(main, "open_memory_store", memories)):
            async with main.lifespan(main.app):
                for name in ("candidate_graph", "hr_graph", "interviewer_graph"):
                    self.assertIs(getattr(main.app.state, name).checkpointer, saver)
                self.assertIs(main.app.state.memory_store, store)
                main.app.state.memory_tasks.add(asyncio.create_task(background()))
                await asyncio.sleep(0)
        self.assertEqual(main.app.state.memory_tasks, set())
        self.assertIsNone(main.app.state.memory_store)

    async def test_interview_report_memory_is_private_redacted_and_idempotent(self):
        stored = {}
        async def get(owner, key):
            return stored.get((owner, key))
        async def put(owner, key, value):
            stored[owner, key] = value
        store = SimpleNamespace(aget=AsyncMock(side_effect=get), aput=AsyncMock(side_effect=put))
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(memory_store=store, memory_tasks=set())))
        report = {"weakTopics": ["Redis事务"], "reviewAdvice": ["请联系13800138000或test@example.com"]}
        with patch.dict("os.environ", {"AI_LONG_TERM_MEMORY_ENABLED": "true"}):
            for _ in range(2):
                interviewer_router._remember_report(request, "session-test", 7, report)
                await asyncio.gather(*request.app.state.memory_tasks)
        store.aput.assert_awaited_once()
        owner, key, value = store.aput.await_args.args
        self.assertEqual(owner, ("candidate", "7"))
        self.assertTrue(key.startswith("adaptive-session-test-"))
        self.assertIn("Redis事务", value["text"])
        self.assertNotIn("13800138000", value["text"])
        self.assertNotIn("test@example.com", value["text"])
        with patch.dict("os.environ", {"AI_LONG_TERM_MEMORY_ENABLED": "false"}):
            interviewer_router._remember_report(request, "disabled", 7, report)
        self.assertEqual(request.app.state.memory_tasks, set())


class TraceAndLogTests(unittest.TestCase):
    def test_enabled_tracing_installs_recursive_pii_mask(self):
        with (patch.dict("os.environ", {"LANGFUSE_ENABLED": "true", "LANGFUSE_PUBLIC_KEY": "test-pk",
                                         "LANGFUSE_SECRET_KEY": "test-sk"}),
              patch.object(tracing, "Langfuse") as client,
              patch.object(tracing, "_initialized", False),
              patch.object(tracing, "_client_used", False)):
            tracing.initialize_tracing()
            mask = client.call_args.kwargs["mask"]
            clean = mask(data={"input": ["13800138000", {"email": "person@example.com"}]})
            self.assertNotIn("13800138000", str(clean))
            self.assertNotIn("person@example.com", str(clean))
            tracing.initialize_tracing()
            client.assert_called_once()

    def test_logs_redact_pii_and_both_provider_keys(self):
        state = SimpleNamespace(model_api_key="primary-test-secret", model_api_keys=["backup-test-secret"])
        token = error_logging.request_state.set(state)
        try:
            try:
                raise ValueError("13800138000 primary-test-secret backup-test-secret api_key=another-secret")
            except ValueError:
                import sys
                record = logging.LogRecord("test", logging.ERROR, "", 1, "failed %s",
                    ("person@example.com backup-test-secret",), sys.exc_info())
            error_logging._CredentialFilter().filter(record)
            for secret in ("13800138000", "person@example.com", "primary-test-secret",
                           "backup-test-secret", "another-secret"):
                self.assertNotIn(secret, record.getMessage() + record.exc_text)
        finally:
            error_logging.request_state.reset(token)

    def test_logging_filter_preserves_structured_records_and_numeric_formatting(self):
        record = logging.LogRecord("test", logging.INFO, "", 1,
            {"message": "person@example.com", "api_key": "test-secret", "count": 3}, (), None)
        error_logging._CredentialFilter().filter(record)
        self.assertIsInstance(record.msg, dict)
        self.assertEqual(record.msg["count"], 3)
        self.assertEqual(record.msg["api_key"], "[redacted]")
        numeric = logging.LogRecord("test", logging.INFO, "", 1, "status=%d address=%s",
                                    (502, "person@example.com"), None)
        error_logging._CredentialFilter().filter(numeric)
        self.assertEqual(numeric.args, ())
        self.assertIn("status=502", numeric.getMessage())
        self.assertNotIn("person@example.com", numeric.getMessage())

    def test_logging_formats_before_masking_and_handles_bad_formats(self):
        record = logging.LogRecord("test", logging.INFO, "", 1,
                                   "api_key=%s status=%d", ("test-secret", 502), None)
        error_logging._CredentialFilter().filter(record)
        self.assertEqual(record.getMessage(), "api_key=[redacted] status=502")
        broken = logging.LogRecord("test", logging.INFO, "", 1, "value=%d",
                                   ("person@example.com secret",), None)
        error_logging._CredentialFilter().filter(broken)
        self.assertEqual(broken.getMessage(), "Log message formatting failed")

    def test_callback_error_status_is_sanitized_before_sdk(self):
        handler = tracing._SafeCallbackHandler.__new__(tracing._SafeCallbackHandler)
        error = ValueError("13800138000 person@example.com api_key=test-secret")
        for name in ("on_retriever_error", "on_chain_error", "on_tool_error", "on_llm_error"):
            with self.subTest(name=name), patch.object(tracing.CallbackHandler, name) as callback:
                getattr(handler, name)(error, run_id="test-run")
                clean = str(callback.call_args.args[0])
                for secret in ("13800138000", "person@example.com", "test-secret"):
                    self.assertNotIn(secret, clean)

    def test_graph_interrupt_remains_control_flow_without_payload(self):
        from langgraph.errors import GraphBubbleUp
        handler = tracing._SafeCallbackHandler.__new__(tracing._SafeCallbackHandler)
        with patch.object(tracing.CallbackHandler, "on_chain_error") as callback:
            handler.on_chain_error(GraphBubbleUp("person@example.com"), run_id="test-run")
        self.assertIsInstance(callback.call_args.args[0], GraphBubbleUp)
        self.assertEqual(str(callback.call_args.args[0]), "")

    def test_trace_cleanup_keeps_success_and_original_business_error(self):
        from contextlib import nullcontext
        client = MagicMock()
        observation = MagicMock()
        observation.__enter__.return_value = observation
        observation.__exit__.side_effect = RuntimeError("cleanup failed")
        client.start_as_current_observation.return_value = observation
        with (patch.dict("os.environ", {"LANGFUSE_ENABLED": "true", "LANGFUSE_PUBLIC_KEY": "pk",
                                        "LANGFUSE_SECRET_KEY": "sk"}),
              patch.object(tracing, "_initialized", True),
              patch.object(tracing, "get_client", return_value=client),
              patch.object(tracing, "propagate_attributes", side_effect=lambda **_: nullcontext()),
              patch.object(tracing, "_SafeCallbackHandler")):
            with tracing.assistant_trace("req", "thread", 7, "candidate"):
                pass
            error = ValueError("13800138000 api_key=test-secret")
            with self.assertRaises(ValueError) as raised:
                with tracing.assistant_trace("req", "thread", 7, "candidate"):
                    raise error
            self.assertIs(raised.exception, error)
        observation.__exit__.assert_called_with(observation.__enter__.return_value, None, None, None)
        clean = observation.update.call_args.kwargs["status_message"]
        self.assertNotIn("13800138000", clean)
        self.assertNotIn("test-secret", clean)
