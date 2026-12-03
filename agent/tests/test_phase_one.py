import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.core.model_client import ModelConnection
from app.main import app
from app.modules.providers import repository
from app.modules.providers.schemas import ProviderCreate

FIXTURE = Path(__file__).resolve().parents[2] / "contracts/ai/examples/resume-analysis-response.json"
SCORE = json.loads(FIXTURE.read_text(encoding="utf-8"))
PROVIDER_KEY = "test-provider-key"
INVITATION = {
    "companyName": "测试公司", "position": "后端工程师", "interviewTime": "2026-12-01T14:00:00",
    "interviewType": "VIDEO", "roundNumber": 2,
}
JD = {"categories": [{"key": "MYSQL", "label": "MySQL", "priority": "CORE"}]}
QUESTIONS = {"questions": [{"question": "事务如何回滚？", "type": "MYSQL", "followUps": ["有何限制？"]}]}
SUMMARY = {"overallFeedback": "建议补充事务边界", "strengths": [], "improvements": ["补充实例"]}
EVAL = {
    **SUMMARY,
    "questionEvaluations": [{
        "questionIndex": 0, "score": 80, "feedback": "原理清晰", "referenceAnswer": "事务保持原子性",
        "keyPoints": ["原子性"],
    }],
}
INTERVIEW_RESULTS = {
    "invite": INVITATION, "jd": JD, "questions": QUESTIONS, "evaluation": EVAL, "summary": SUMMARY,
    "invite-space-date": {**INVITATION, "interviewTime": " 2026-12-01 14:00 "},
    "invite-ms-date": {**INVITATION, "interviewTime": "2026-12-01T14:00:00.000"},
    "invite-invalid-date": {**INVITATION, "interviewTime": "2026/12/01 14:00"},
    "invite-tz-date": {**INVITATION, "interviewTime": "2026-12-01T14:00:00+08:00"},
    "invite-utc-date": {**INVITATION, "interviewTime": "2026-12-01T14:00:00Z"},
    "invite-invalid-round": {**INVITATION, "roundNumber": "二"},
    "invite-out-of-range": {**INVITATION, "roundNumber": 11},
    "evaluation-invalid": {**EVAL, "questionEvaluations": [{**EVAL["questionEvaluations"][0], "score": 101}]},
}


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
        if model in INTERVIEW_RESULTS:
            content = "\x60\x60\x60json\n" + json.dumps(INTERVIEW_RESULTS[model], ensure_ascii=False) + "\n\x60\x60\x60"
        else:
            content = "OK" if len(body["messages"]) == 1 else json.dumps(
                invalid if model in ("invalid-score", "missing-score") else SCORE, ensure_ascii=False,
            )
        message = {"role": "assistant", "content": content}
        finish_reason = "stop"
        if model == "model-b":
            message["reasoning_content"] = "Synthetic reasoning"
            if body["max_tokens"] < 22:
                message["content"] = None
                finish_reason = "length"
        self.send_json(200, {
            "id": "test-completion", "created": 1, "model": model, "object": "chat.completion",
            "choices": [{"index": 0, "message": message, "finish_reason": finish_reason}],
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
        self.enterContext(patch.object(repository, "default_chat", lambda: self.connection(self.model)))
        self.enterContext(patch.object(repository, "selected_chat", self.connection))
        self.enterContext(patch("app.modules.assistants.checkpoints.database_configured", return_value=False))
        self.client = self.enterContext(TestClient(app))
        self.provider.requests.clear()

    def connection(self, model):
        return ModelConnection(
            baseUrl=f"http://127.0.0.1:{self.provider.server_port}/v1",
            model=model, apiKey=PROVIDER_KEY, temperature=0.2,
        )

    def post(self, path, model="connected", **values):
        self.model = model
        return self.client.post(path, headers={
            "X-Request-Id": "phase-one-test",
        }, json={
            "timeoutMs": 2000,
            **values,
        })

    def score(self, model="connected", **values):
        return self.post("/internal/v1/ai/resume-analysis", model, resumeText="合成简历 {Java}",
                         attemptId="synthetic-attempt", **values)

    def test_internal_endpoint_accepts_requests_without_authorization(self):
        self.assertEqual(self.client.get("/health").json(), {"status": "UP"})
        self.model = "model-b"
        response = self.client.post("/internal/v1/providers/chat/model-b/test", json={"timeoutMs": 2000})
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.json()["success"])

    def test_request_validation_does_not_echo_payload(self):
        for configuration in (PROVIDER_KEY, {"baseUrl": f"malformed-{PROVIDER_KEY}", "apiKey": PROVIDER_KEY}):
            response = self.score(modelConfig=configuration)
            self.assertEqual(response.status_code, 422)
            self.assertEqual(response.json(), {"detail": "请求字段无效"})
            self.assertNotIn(PROVIDER_KEY, response.text)

    def test_model_probe_leaves_room_for_reasoning_and_sends_given_model_and_key(self):
        result = self.post("/internal/v1/providers/chat/model-b/test")
        self.assertEqual(result.json(), {"success": True, "message": "文字模型连接成功", "model": "model-b"})
        provider_path, provider_auth, body = self.provider.requests[0]
        self.assertEqual(provider_path, "/v1/chat/completions")
        self.assertEqual(provider_auth, f"Bearer {PROVIDER_KEY}")
        self.assertEqual(body["model"], "model-b")
        self.assertEqual(body["max_tokens"], 256)
        with self.assertLogs("uvicorn.error.hireu", level="ERROR") as logs:
            rejected = self.post("/internal/v1/providers/chat/unavailable/test")
        self.assertFalse(rejected.json()["success"])
        self.assertNotIn(PROVIDER_KEY, rejected.text)
        trace = "\n".join(logs.output)
        self.assertIn("Traceback", trace)
        self.assertIn("AuthenticationError", trace)
        self.assertIn("[redacted]", trace)
        self.assertNotIn(PROVIDER_KEY, trace)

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
            self.assertEqual(result.json(), {"detail": "模型返回的结构化结果无效"})

    def test_score_times_out_with_one_model_call(self):
        result = self.score("slow", timeoutMs=350)
        self.assertEqual(result.status_code, 504)
        self.assertEqual(len(self.provider.requests), 1)

    def test_structured_interview_calls(self):
        question_input = {
            "questionCount": 1, "followUpCount": 1, "skillName": "后端", "skillDescription": "",
            "difficultyDescription": "中级", "historicalSection": "", "persona": "考察技术能力",
        }
        cases = [
            ("invite", {"referenceDate": "2026-11-30", "inviteText": "明天下午面试 {Java}"}, "2026-11-30"),
            ("jd", {"jobDescription": "测试 JD {Java}", "references": "mysql.md"}, "测试 JD {Java}"),
            ("questions", {**question_input, "source": "resume", "resumeText": "合成简历 {Java}"}, "合成简历 {Java}"),
            ("questions", {**question_input, "source": "skill", "allocationTable": "MySQL: 1"}, "MySQL: 1"),
            ("evaluation", {"resumeText": "", "qaRecords": "questionIndex=0", "referenceContext": ""}, "questionIndex=0"),
            ("summary", {"evaluation": "逐题结果 {测试}"}, "逐题结果 {测试}"),
        ]
        for operation, values, expected_prompt in cases:
            with self.subTest(operation=operation, values=values):
                result = self.post(f"/internal/v1/ai/interview-{operation}", operation, input=values)
                self.assertEqual(result.status_code, 200)
                for key in INTERVIEW_RESULTS[operation]:
                    self.assertIn(key, result.json())
                self.assertIn(expected_prompt, self.provider.requests[-1][2]["messages"][1]["content"])
        self.assertEqual(self.post("/internal/v1/ai/interview-evaluation", "evaluation-invalid",
            input=cases[-2][1]).status_code, 502)

    def test_invitation_accepts_space_and_fractional_seconds_and_rejects_invalid_date_and_round(self):
        for model in ("invite-space-date", "invite-ms-date"):
            with self.subTest(model=model):
                result = self.post("/internal/v1/ai/interview-invite", model,
                    input={"referenceDate": "2026-11-30", "inviteText": "明天下午面试"})
                self.assertEqual(result.status_code, 200)
                self.assertEqual(result.json()["interviewTime"], "2026-12-01T14:00:00")
        for model in (
            "invite-invalid-date",
            "invite-tz-date",
            "invite-utc-date",
            "invite-invalid-round",
            "invite-out-of-range",
        ):
            with self.subTest(model=model):
                result = self.post("/internal/v1/ai/interview-invite", model,
                    input={"referenceDate": "2026-11-30", "inviteText": "明天下午面试"})
                self.assertEqual(result.status_code, 502)

    def test_stream_answer_failure_redacts_current_request_key_in_logs(self):
        with self.assertLogs("uvicorn.error.hireu", level="ERROR") as logs:
            response = self.post(
                "/internal/v1/ai/knowledge-answer-stream",
                "unavailable",
                input={"context": "[S1] 事务保证原子性", "question": "什么是事务？", "history": []},
            )
        self.assertEqual(response.status_code, 200)
        self.assertIn('"event": "failure"', response.text)
        self.assertNotIn(PROVIDER_KEY, response.text)
        trace = "\n".join(logs.output)
        self.assertIn("Traceback", trace)
        self.assertIn("AuthenticationError", trace)
        self.assertIn("[redacted]", trace)
        self.assertNotIn(PROVIDER_KEY, trace)

    def test_model_base_url_strips_outer_whitespace(self):
        created = ProviderCreate(
            id="trimmed",
            baseUrl="  https://api.example.com/v1/  ",
            apiKey=PROVIDER_KEY,
            model="demo-chat",
        )
        self.assertEqual(str(created.baseUrl).rstrip("/"), "https://api.example.com/v1")
        for invalid in ("   ", "https://api.example.com/v1?x=1", "https://user:pass@api.example.com/v1"):
            with self.subTest(invalid=invalid):
                with self.assertRaises(ValueError):
                    ProviderCreate(id="bad", baseUrl=invalid, apiKey=PROVIDER_KEY, model="demo-chat")

    def test_assistant_passes_role_and_ordered_history_to_the_chat_model(self):
        path = "/internal/v1/ai/assistant-reply"
        history = [{"question": "第一问", "answer": "第一答"}]
        for role, label in (("CANDIDATE", "求职助手"), ("HR", "招聘助手")):
            response = self.post(path, input={"role": role, "question": "继续解释", "history": history})
            self.assertEqual(response.status_code, 200)
            self.assertTrue(response.json()["text"].strip())
            messages = self.provider.requests[-1][2]["messages"]
            self.assertIn(label, messages[0]["content"])
            self.assertEqual([(message["role"], message["content"]) for message in messages[1:]],
                             [("user", "第一问"), ("assistant", "第一答"), ("user", "继续解释")])
        self.assertEqual(self.post(path, input={"role": "ADMIN", "question": "你好", "history": []}).status_code, 422)

    def test_recursive_split_retains_text_and_source_metadata(self):
        settings = {
            "kbId": "42", "sourceName": "事务笔记", "sourceFilename": "db.md", "chunkSize": 800,
            "chunkOverlap": 0, "minChunkLengthToEmbed": 5, "maxNumChunks": 10000,
        }
        text = "事务隔离是数据库系统的一项重要能力。" * 170
        result = self.post("/internal/v1/ai/knowledge-split", text=text, **settings)
        self.assertEqual(result.status_code, 200)
        chunks = result.json()["chunks"]
        self.assertGreater(len(chunks), 1)
        self.assertEqual("".join(chunk["text"] for chunk in chunks), text)
        self.assertEqual(len({chunk["id"] for chunk in chunks}), len(chunks))
        for index, chunk in enumerate(chunks):
            self.assertEqual(chunk["metadata"]["source_kb_id"], "42")
            self.assertEqual(chunk["metadata"]["source_name"], "事务笔记")
            self.assertEqual(chunk["metadata"]["chunk_strategy"], "langchain-recursive-v1")
            self.assertEqual(chunk["metadata"]["chunk_index"], index)
            self.assertEqual(chunk["metadata"]["total_chunks"], len(chunks))
        self.assertEqual(self.post("/internal/v1/ai/knowledge-split", text="12345", **settings).json(), {"chunks": []})
        settings.update(chunkSize=8, minChunkLengthToEmbed=0)
        paragraphs = ["alpha beta gamma delta epsilon", "one two three four five"]
        result = self.post("/internal/v1/ai/knowledge-split", text="\n\n".join(paragraphs), **settings)
        self.assertEqual([chunk["text"] for chunk in result.json()["chunks"]], paragraphs)

        settings.update(chunkSize=6, chunkOverlap=2)
        text = "alpha beta gamma delta epsilon zeta eta theta iota kappa"
        result = self.post("/internal/v1/ai/knowledge-split", text=text, **settings)
        chunks = [chunk["text"].split() for chunk in result.json()["chunks"]]
        self.assertGreater(len(chunks), 1)
        self.assertEqual(chunks[0][-1], chunks[1][0])
        self.assertEqual(self.post("/internal/v1/ai/knowledge-split", text=text,
                                  **(settings | {"maxNumChunks": 1})).status_code, 422)
        self.assertEqual(self.post("/internal/v1/ai/knowledge-split", text=text,
                                  **(settings | {"chunkOverlap": 6})).status_code, 422)

        settings.update(chunkSize=1, chunkOverlap=0)
        text = "招聘候选人测试𠮷✨<|endoftext|>"
        chunks = self.post("/internal/v1/ai/knowledge-split", text=text, **settings).json()["chunks"]
        self.assertEqual("".join(chunk["text"] for chunk in chunks), text)
