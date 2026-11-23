import json
import os
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.main import app

FIXTURE = Path(__file__).resolve().parents[2] / "contracts/ai/examples/resume-analysis-response.json"
SCORE = json.loads(FIXTURE.read_text(encoding="utf-8"))
TOKEN = "test-service-token"
PROVIDER_KEY = "test-provider-key"


class ModelHandler(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.requests.append((self.path, self.headers.get("Authorization"), body))
        model = body["model"]
        if model == "slow":
            self.server.release.wait(5)
        if model == "unavailable":
            self.send_json(401, {"error": {"message": PROVIDER_KEY}})
            return
        invalid = {**SCORE, "overallScore": 101}
        if model == "missing-score":
            invalid = {key: value for key, value in SCORE.items() if key != "overallScore"}
        content = "OK" if len(body["messages"]) == 1 else json.dumps(
            invalid if model in ("invalid-score", "missing-score") else SCORE, ensure_ascii=False,
        )
        self.send_json(200, {
            "id": "test-completion", "created": 1, "model": model, "object": "chat.completion",
            "choices": [{"index": 0, "message": {"role": "assistant", "content": content}, "finish_reason": "stop"}],
        })

    def send_json(self, status, data):
        payload = json.dumps(data).encode()
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass

    def log_message(self, *_args):
        pass


class PhaseOneTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.provider = ThreadingHTTPServer(("127.0.0.1", 0), ModelHandler)
        cls.provider.requests = []
        cls.provider.release = threading.Event()
        cls.provider_thread = threading.Thread(target=cls.provider.serve_forever, daemon=True)
        cls.provider_thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.provider.release.set()
        cls.provider.shutdown()
        cls.provider_thread.join()
        cls.provider.server_close()

    def setUp(self):
        self.enterContext(patch.dict(os.environ, {"HIREU_AI_SERVICE_TOKEN": TOKEN}))
        self.client = self.enterContext(TestClient(app))
        self.provider.requests.clear()

    def post(self, path, model="connected", **values):
        return self.client.post(path, headers={
            "Authorization": f"Bearer {TOKEN}", "X-Request-Id": "phase-one-test",
        }, json={
            "modelConfig": {
                "baseUrl": f"http://127.0.0.1:{self.provider.server_port}/v1",
                "model": model, "apiKey": PROVIDER_KEY, "temperature": 0.2,
            },
            "timeoutMs": 2000,
            **values,
        })

    def score(self, model="connected", **values):
        return self.post("/internal/v1/ai/resume-analysis", model, resumeText="合成简历 {Java}",
                         attemptId="synthetic-attempt", **values)

    def test_requires_internal_token(self):
        self.assertEqual(self.client.get("/health").json(), {"status": "UP"})
        response = self.client.post("/internal/v1/providers/chat/test", json={})
        self.assertEqual(response.status_code, 401)
        self.assertFalse(self.provider.requests)

    def test_request_validation_does_not_echo_payload(self):
        for configuration in (PROVIDER_KEY, {"baseUrl": f"malformed-{PROVIDER_KEY}", "apiKey": PROVIDER_KEY}):
            response = self.post("/internal/v1/providers/chat/test", modelConfig=configuration)
            self.assertEqual(response.status_code, 422)
            self.assertEqual(response.json(), {"detail": "请求字段无效"})
            self.assertNotIn(PROVIDER_KEY, response.text)

    def test_model_probe_sends_given_model_and_key(self):
        path = "/internal/v1/providers/chat/test"
        result = self.post(path, "model-b")
        self.assertEqual(result.json(), {"success": True, "message": "文字模型连接成功", "model": "model-b"})
        provider_path, provider_auth, body = self.provider.requests[0]
        self.assertEqual(provider_path, "/v1/chat/completions")
        self.assertEqual(provider_auth, f"Bearer {PROVIDER_KEY}")
        self.assertEqual(body["model"], "model-b")
        self.assertEqual(body["max_tokens"], 16)
        rejected = self.post(path, "unavailable")
        self.assertFalse(rejected.json()["success"])
        self.assertNotIn(PROVIDER_KEY, rejected.text)

    def test_scores_shared_contract(self):
        result = self.score()
        self.assertEqual(result.json(), SCORE)
        self.assertEqual(result.headers["X-Request-Id"], "phase-one-test")
        _, _, body = self.provider.requests[0]
        self.assertIn("合成简历 {Java}", body["messages"][1]["content"])
        self.assertIn("overallScore", body["messages"][1]["content"])

    def test_rejects_missing_and_out_of_range_scores_without_echoing_them(self):
        for model in ("invalid-score", "missing-score"):
            result = self.score(model)
            self.assertEqual(result.status_code, 502)
            self.assertEqual(result.json(), {"detail": "模型返回的评分格式无效"})

    def test_score_times_out_with_one_model_call(self):
        result = self.score("slow", timeoutMs=350)
        self.assertEqual(result.status_code, 504)
        self.assertEqual(len(self.provider.requests), 1)
