import os
import unittest
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from app.common.security import verify_internal_token
from app.main import app
from app.modules.assistants.java_client import JavaAssistantClient

TOKEN = "local-internal-token-for-tests"
HEADER = "X-Internal-Token"
ASSISTANT = "/internal/v1/ai/assistant/candidate/stream"


class InternalTokenRouteTests(unittest.TestCase):
    """HIREU_INTERNAL_TOKEN 为空时保持本地无鉴权；配置后 /internal/v1/** 缺失或错误一律 403。"""

    def payload(self, thread_id: str) -> dict:
        return {"timeoutMs": 2000, "input": {"threadId": thread_id, "accountId": 1, "question": "你好"}}

    def test_health_stays_public_while_internal_routes_require_the_token(self):
        with patch.dict(os.environ, {"HIREU_INTERNAL_TOKEN": TOKEN}):
            with TestClient(app) as client:
                self.assertEqual(client.get("/health").status_code, 200)
                self.assertEqual(client.post(ASSISTANT, json=self.payload("token-missing")).status_code, 403)
                wrong = client.post(ASSISTANT, headers={HEADER: "wrong-token"}, json=self.payload("token-wrong"))
                self.assertEqual(wrong.status_code, 403)
                for path, method, payload in [
                    ("/internal/v1/ai/interviewer/create", "post", {"sessionId": "auth-test", "accountId": 1}),
                    ("/internal/v1/ai/interviewer/turn", "post", {}),
                    ("/internal/v1/ai/interviewer/detail", "post", {"sessionId": "auth-test", "accountId": 1}),
                    ("/internal/v1/ai/interviewer/delete", "delete", {"sessionId": "auth-test", "accountId": 1}),
                    ("/internal/v1/ai/memories/candidate/1", "get", None),
                    ("/internal/v1/ai/memories/candidate/1/key", "delete", None),
                ]:
                    kwargs = {"json": payload} if payload is not None else {}
                    self.assertEqual(client.request(method, path, **kwargs).status_code, 403, path)

    def test_matching_token_passes_the_dependency(self):
        with patch.dict(os.environ, {"HIREU_INTERNAL_TOKEN": TOKEN}):
            with TestClient(app) as client:
                response = client.post(ASSISTANT, headers={HEADER: TOKEN}, json=self.payload("token-ok"))
        # 鉴权通过后继续走业务：未配置 Checkpointer 时返回既有 503，而不是 403。
        self.assertEqual(response.status_code, 503)

    def test_blank_token_keeps_local_runs_unauthenticated(self):
        with patch.dict(os.environ, {"HIREU_INTERNAL_TOKEN": ""}):
            with TestClient(app) as client:
                response = client.post(ASSISTANT, json=self.payload("token-blank"))
        self.assertEqual(response.status_code, 503)

    def test_verify_dependency_is_usable_standalone(self):
        from starlette.requests import Request as StarletteRequest

        scope = {"type": "http", "headers": [(b"x-internal-token", TOKEN.encode())], "method": "POST", "path": "/"}
        with patch.dict(os.environ, {"HIREU_INTERNAL_TOKEN": TOKEN}):
            self.assertIsNone(verify_internal_token(StarletteRequest(scope)))
            scope["headers"] = [(b"x-internal-token", b"nope")]
            with self.assertRaises(Exception) as error:
                verify_internal_token(StarletteRequest(scope))
            self.assertEqual(getattr(error.exception, "status_code", None), 403)


class JavaClientTokenTests(unittest.IsolatedAsyncioTestCase):
    async def test_java_client_forwards_the_token_only_when_configured(self):
        seen = []

        def handle(request: httpx.Request) -> httpx.Response:
            seen.append(request.headers.get(HEADER))
            return httpx.Response(200, json={"code": 200, "data": []})

        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as http:
            java = JavaAssistantClient(http, "http://java-service:8080")
            with patch.dict(os.environ, {"HIREU_INTERNAL_TOKEN": ""}):
                await java.get_hr_context(5, request_id="token-test")
            with patch.dict(os.environ, {"HIREU_INTERNAL_TOKEN": TOKEN}):
                await java.get_hr_context(5, request_id="token-test")

        self.assertEqual(seen, [None, TOKEN])
