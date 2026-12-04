import json
import os
import unittest
from asyncio import SelectorEventLoop
from unittest.mock import AsyncMock, patch
from uuid import uuid4

import httpx
from fastapi import HTTPException, Request
from fastapi.testclient import TestClient
from langchain_core.exceptions import OutputParserException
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
from app.modules.assistants.router import stream_assistant_turn
from app.modules.assistants.schemas import (
    CandidateInput, JobDetail, JobMatch, JobMatches, JobSummary, MockInterviewRequest, MockInterviewResult,
    ProfileContext,
)
from app.modules.knowledgebase.vector_schemas import VectorChunk, VectorChunks

BASE = "/internal/v1/ai/assistant"
REQUEST_ID = "candidate-phase2-test"
MODEL_KEY = "secret-value-without-label-for-test"


class LocalModel(RunnableLambda):
    def __init__(self):
        super().__init__(self.route_answer)
        self.decision = {"intent": "GENERAL_CHAT"}
        self.matches = []
        self.match_inputs = []
        self.parts = ["你好，", "有什么想聊的？"]
        self.fail_stream = False
        self.route_inputs = []
        self.chat_inputs = []

    def route_answer(self, messages):
        if messages[0].content.startswith(nodes.JOB_MATCH_SYSTEM):
            self.match_inputs.append(messages)
            return AIMessage(content=json.dumps({"recommendations": self.matches}))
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
        self.java.search_jobs.return_value = []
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
        return self.frames("stream", {
            "timeoutMs": 2000,
            "input": {"threadId": thread_id, "accountId": account_id, "question": question, "history": history or []},
        })

    def resume(self, decision, **options):
        return self.frames("resume", {"threadId": "candidate-17", "accountId": 17, "decision": decision, **options})

    def frames(self, endpoint, payload):
        response = self.client.post(
            BASE + "/candidate/" + endpoint, headers={"X-Request-Id": REQUEST_ID}, json=payload,
        )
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

    def test_empty_job_search_relaxes_only_one_filter_and_retries_once(self):
        self.model.decision = {"intent": "JOB_SEARCH", "slots": {
            "query": "Java", "city": "杭州", "employment_type": "INTERNSHIP", "skill_tag": "Spring",
        }}
        frames = self.stream()

        self.assertEqual(self.java.search_jobs.await_count, 2)
        first, second = [call.kwargs for call in self.java.search_jobs.await_args_list]
        self.assertEqual(first["skill_tag"], "Spring")
        self.assertEqual(second, {**first, "skill_tag": None})
        self.assertIn(("stage", {"stage": "RELAX_SEARCH"}), frames)
        self.assertIn("关键词", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        self.assertFalse(self.model.match_inputs)
        self.java.get_job.assert_not_called()
        self.java.search_jobs.reset_mock()
        self.model.decision = {"intent": "JOB_SEARCH", "slots": {"city": "杭州"}}
        self.stream(thread_id="single-filter")
        self.java.search_jobs.assert_awaited_once()

    def test_matches_only_real_jobs_then_resolves_first_recommendation_and_confirms(self):
        self.model.decision = {"intent": "JOB_SEARCH"}
        self.java.search_jobs.return_value = [self.job(7), self.job(9)]
        self.model.matches = [
            {"job_id": 404, "reason": "虚构岗位"},
            {"job_id": 9, "reason": "符合搜索方向", "missing_skills": ["Redis"]},
            {"job_id": 7, "reason": "所在地匹配"},
            {"job_id": 9, "reason": "重复岗位"},
        ]
        frames = self.stream()
        self.assertEqual([card["meta"]["jobId"] for card in frames[-1][1]["cards"]], [9, 7])
        self.assertEqual(frames[-1][1]["cards"][0]["url"], "/jobs/9")
        self.assertEqual(frames[-1][1]["cards"][0]["actionLabel"], "查看岗位")
        self.assertEqual(frames[-1][1]["cards"][0]["subtitle"], "杭州 · 薪资面议")
        self.assertEqual(frames[-1][1]["cards"][0]["meta"]["missingSkills"], [])
        self.assertIn("完善在线简历", frames[-1][1]["answer"])
        self.assertNotIn("虚构岗位", str(frames))
        self.assertIn("BACHELOR", self.model.match_inputs[0][-1].content)
        self.assertIn("需要 Java", self.model.match_inputs[0][-1].content)
        self.java.get_job.assert_not_called()
        self.java.get_profile_context.return_value = ProfileContext(
            latest_uploaded_resume={"id": 3, "filename": "latest.pdf"},
            online_resume={"jobIntentions": ["Java"], "skillTags": ["Java"],
                           "workExperiences": [], "projectExperiences": [], "educationExperiences": []},
        )
        self.model.decision = {"intent": "MOCK_INTERVIEW", "slots": {"target_job_id": 7}}
        self.java.get_job.return_value = JobDetail(**self.job(9).model_dump(), hr_nickname="HR")
        frames = self.stream(question="针对第一个岗位做模拟面试")
        event, pending = frames[-1]
        self.assertEqual(event, "interrupt")
        self.assertEqual(pending["actionType"], "MOCK_INTERVIEW")
        self.assertEqual(pending["payload"]["targetJobId"], 9)
        self.assertEqual(pending["payload"]["resumeSource"], "FILE")
        self.assertEqual(pending["payload"]["resumeLabel"], "latest.pdf")
        self.assertEqual(pending["payload"]["questionCount"], 6)
        self.java.get_job.assert_awaited_once_with(9, request_id=REQUEST_ID, timeout=2)
        self.java.create_mock_interview.assert_not_called()
        self.assertEqual(self.stream(question="另外一个问题")[-1], ("interrupt", pending))
        snapshot = self.client.portal.call(app.state.candidate_graph.aget_state, self.thread_config())
        self.assertEqual(snapshot.interrupts[0].value, pending)
        self.java.create_mock_interview.return_value = MockInterviewResult(
            session_id="new-interview", skill_name="Java", difficulty="senior", total_questions=8,
            resume_label="latest.pdf",
        )

        frames = self.resume("confirm", difficulty="senior", questionCount=8)
        self.assertEqual(frames[0][1]["stage"], "CREATING_INTERVIEW")
        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(frames[-1][1]["cards"][0]["actionLabel"], "进入模拟面试")
        self.assertEqual(frames[-1][1]["cards"][0]["url"], "/interview/session/new-interview")
        sent = self.java.create_mock_interview.await_args.args[0]
        self.assertEqual((sent.target_job_id, sent.difficulty, sent.question_count), (9, "senior", 8))
        self.assertEqual(sent.resume_selection.file_id, 3)
        self.assertEqual(self.resume("confirm")[-1][1]["code"], 409)
        self.java.create_mock_interview.assert_awaited_once()

    def test_relaxed_match_uses_online_resume_and_returns_missing_skills(self):
        self.model.decision = {"intent": "JOB_SEARCH", "slots": {"city": "杭州", "skill_tag": "Spring"}}
        self.java.search_jobs.side_effect = [[], [self.job(9)]]
        self.java.get_profile_context.return_value = ProfileContext(
            online_resume={"jobIntentions": ["Java"], "skillTags": ["Redis"],
                           "workExperiences": [], "projectExperiences": [], "educationExperiences": []},
        )
        self.model.matches = [{"job_id": 9, "reason": "符合求职意向", "missing_skills": ["Java"]}]
        frames = self.stream()

        self.assertIn("放宽一项", frames[-1][1]["answer"])
        self.assertIn("Redis", self.model.match_inputs[0][-1].content)
        self.assertEqual(frames[-1][1]["cards"][0]["meta"], {
            "jobId": 9, "missingSkills": ["Java"], "communicated": False,
        })
        self.assertEqual(self.java.search_jobs.await_count, 2)

    def test_cancels_pending_interview_without_java_creation(self):
        self.model.decision = {"intent": "MOCK_INTERVIEW", "slots": {"jd_text": "Java 后端开发"}}
        self.assertEqual(self.stream()[-1][0], "interrupt")
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("cancel", accountId=28)[-1][1]["code"], 403)
        frames = self.resume("cancel")
        self.assertEqual(frames[-1][0], "done")
        self.assertIn("已取消", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        self.java.create_mock_interview.assert_not_called()

    def test_failed_confirm_reuses_the_saved_request_and_approved_parameters(self):
        self.model.decision = {"intent": "MOCK_INTERVIEW", "slots": {"jd_text": "Java 后端开发"}}
        self.stream()
        self.java.create_mock_interview.side_effect = [
            HTTPException(status_code=504),
            MockInterviewResult(session_id="retry", skill_name="Java", difficulty="mid", total_questions=7),
        ]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("confirm", questionCount=7)[-1][1]["code"], 504)
        frames = self.resume("confirm", difficulty="senior", questionCount=12)
        self.assertEqual(frames[-1][0], "done")
        first, second = [call.args[0] for call in self.java.create_mock_interview.await_args_list]
        # OPT-04：重试时带到确认卡的新修改必须写回草稿，不能静默沿用旧参数。
        self.assertNotEqual(first, second)
        self.assertEqual((first.difficulty, first.question_count), ("mid", 7))
        self.assertEqual((second.difficulty, second.question_count), ("senior", 12))
        # requestId 仍是首次确认时保存的幂等键，重试不会创建第二份面试。
        self.assertEqual(first.request_id, second.request_id)
        self.assertEqual(first.resume_selection, second.resume_selection)

    def test_failed_confirm_retry_without_edits_keeps_the_saved_parameters(self):
        self.model.decision = {"intent": "MOCK_INTERVIEW", "slots": {"jd_text": "Java 后端开发"}}
        self.assertEqual(self.stream()[-1][0], "interrupt")
        self.java.create_mock_interview.side_effect = [
            HTTPException(status_code=504),
            MockInterviewResult(session_id="retry", skill_name="Java", difficulty="mid", total_questions=6),
        ]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("confirm")[-1][1]["code"], 504)

        frames = self.resume("confirm")

        self.assertEqual(frames[-1][0], "done")
        first, second = [call.args[0] for call in self.java.create_mock_interview.await_args_list]
        self.assertEqual(first, second)

    def test_failed_confirm_retry_with_explicit_nulls_does_not_overwrite_the_draft(self):
        # Java PythonAiClient 会把未修改的可选字段显式发成 null；这些 null 不能覆写已保存草稿，
        # 否则 Pydantic 校验失败会让重试变成 500 而不是成功续跑。
        self.model.decision = {"intent": "MOCK_INTERVIEW", "slots": {"jd_text": "Java 后端开发"}}
        self.assertEqual(self.stream()[-1][0], "interrupt")
        self.java.create_mock_interview.side_effect = [
            HTTPException(status_code=504),
            MockInterviewResult(session_id="retry", skill_name="Java", difficulty="mid", total_questions=6),
        ]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("confirm", questionCount=7)[-1][1]["code"], 504)

        payload = {"threadId": "candidate-17", "accountId": 17, "decision": "confirm",
                   "difficulty": None, "questionCount": None}
        response = self.client.post(BASE + "/candidate/resume",
                                    headers={"X-Request-Id": REQUEST_ID}, json=payload)
        self.assertEqual(response.status_code, 200, response.text)
        frames = [
            (lines[0].removeprefix("event: "), json.loads(lines[1].removeprefix("data: ")))
            for lines in (frame.splitlines() for frame in response.text.strip().split("\n\n"))
        ]
        self.assertEqual(frames[-1][0], "done")
        self.assertNotIn("error", [event for event, _ in frames])
        first, second = [call.args[0] for call in self.java.create_mock_interview.await_args_list]
        # 显式 null 被忽略，草稿仍保留上次确认的 7 题与 mid 难度。
        self.assertEqual((first.difficulty, first.question_count), ("mid", 7))
        self.assertEqual((second.difficulty, second.question_count), ("mid", 7))
        self.assertEqual(first.request_id, second.request_id)

    def test_job_search_passes_account_and_excludes_communicated_jobs(self):
        self.model.decision = {"intent": "JOB_SEARCH", "slots": {"query": "Java", "exclude_communicated": True}}
        self.java.search_jobs.return_value = [self.job(9, communicated=True, conversation_id=77)]
        self.model.matches = [{"job_id": 9, "reason": "符合搜索条件"}]

        frames = self.stream()

        self.java.search_jobs.assert_awaited_once_with(
            q="Java", city=None, employment_type=None, skill_tag=None, limit=10,
            candidate_account_id=17, exclude_communicated=True, request_id=REQUEST_ID, timeout=2,
        )
        self.assertEqual(frames[-1][1]["cards"][0]["meta"], {
            "jobId": 9, "missingSkills": [], "communicated": True, "conversationId": 77,
        })

    def test_empty_model_recommendations_does_not_force_unrelated_jobs(self):
        self.model.decision = {"intent": "JOB_SEARCH", "slots": {"query": "Java"}}
        self.java.search_jobs.return_value = [self.job(7), self.job(9)]
        self.model.matches = []

        frames = self.stream()

        # OPT-07：模型显式给出空推荐时尊重空列表语义，与 HR 助手一致。
        self.assertIn("暂时没有找到匹配度", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        snapshot = self.client.portal.call(app.state.candidate_graph.aget_state, self.thread_config())
        self.assertEqual(snapshot.values["last_recommended_jobs"], [])

    def test_unparsable_job_match_degrades_without_internal_server_error(self):
        self.model.decision = {"intent": "JOB_SEARCH", "slots": {"query": "Java"}}
        self.java.search_jobs.return_value = [self.job(7)]
        real = nodes.structured_result

        async def failing(request, options, system, user, result_type):
            if result_type is JobMatches:
                self.raise_parser_failure()
            return await real(request, options, system, user, result_type)

        with patch.object(nodes, "structured_result", failing):
            with self.assertLogs("uvicorn.error.hireu", level="WARNING"):
                frames = self.stream()

        # 解析失败降级为真实搜索结果，不把整轮打成 502。
        self.assertEqual(frames[-1][0], "done")
        self.assertNotIn("error", [event for event, _ in frames])
        self.assertEqual([card["meta"]["jobId"] for card in frames[-1][1]["cards"]], [7])

    @staticmethod
    def raise_parser_failure() -> None:
        """模拟模型返回不合规 JSON：structured_result 抛出带 OutputParserException 原因的 502。"""
        try:
            raise OutputParserException("synthetic parse failure")
        except OutputParserException as cause:
            raise HTTPException(status_code=502, detail="模型结果无效") from cause

    def test_job_ordinal_does_not_hijack_direction_references(self):
        # OPT-05：「第一个方向」是面试方向，不是推荐岗位序号。
        self.assertEqual(nodes.JOB_ORDINAL.search("第一个方向想练 Spring"), None)
        self.assertEqual(nodes.JOB_ORDINAL.search("第一份简历也帮我看看"), None)
        self.assertIsNotNone(nodes.JOB_ORDINAL.search("第二个岗位"))
        self.assertEqual(nodes.JOB_ORDINAL.search("第二个岗位").group(1), "二")
        self.assertEqual(nodes.JOB_ORDINAL.search("第 3 个").group(1), "3")

    @staticmethod
    def job(job_id, *, communicated=False, conversation_id=None):
        return JobSummary(
            id=job_id, title=f"Java 岗位 {job_id}", city="杭州", employment_type="INTERNSHIP",
            salary_negotiable=True, skill_tags=["Java"], description="需要 Java",
            experience_level="UNLIMITED", education_level="BACHELOR",
            communicated=communicated, conversation_id=conversation_id,
        )

    def test_blank_model_slots_and_out_of_range_question_count_keep_interview_intent(self):
        self.model.decision = {"intent": "MOCK_INTERVIEW", "clarify_question": "  ", "slots": {
            "query": "", "city": "  ", "skill_tag": "", "skill_id": " ", "jd_text": "Java 后端开发",
            "question_count": 30,
        }}
        event, pending = self.stream()[-1]
        self.assertEqual(event, "interrupt")
        self.assertEqual(pending["payload"]["questionCount"], 12)
        self.model.decision["slots"]["question_count"] = 1
        event, pending = self.stream(thread_id="low-question-count")[-1]
        self.assertEqual(event, "interrupt")
        self.assertEqual(pending["payload"]["questionCount"], 3)

    def test_failed_creation_can_be_cancelled_and_chat_can_continue(self):
        self.model.decision = {"intent": "MOCK_INTERVIEW", "slots": {"jd_text": "Java 后端开发"}}
        self.assertEqual(self.stream()[-1][0], "interrupt")
        self.java.create_mock_interview.side_effect = HTTPException(status_code=504)
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("confirm")[-1][1]["code"], 504)

        event, done = self.resume("cancel")[-1]
        self.assertEqual(event, "done")
        self.assertIn("已取消", done["answer"])
        self.assertEqual(done["cards"], [])
        self.java.create_mock_interview.assert_awaited_once()
        self.model.decision = {"intent": "GENERAL_CHAT"}
        self.assertEqual(self.stream(question="继续聊天")[-1][1]["intent"], "GENERAL_CHAT")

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
        self.model.decision = {"intent": "KNOWLEDGE_QA", "slots": {"query": "数据库事务 ACID"}}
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
            "type": "KNOWLEDGE_SOURCES", "title": "知识库来源", "summary": "本次检索引用了 1 个片段。",
            "url": "/knowledgebase/chat", "actionLabel": "前往知识库问答", "meta": {"sources": [{
                "ref": "S1", "chunkId": str(chunk_id), "kbId": 11, "name": "数据库笔记",
                "filename": "db.md", "excerpt": "事务保证原子性。",
            }]},
        }])
        self.search.assert_awaited_once()
        query = self.search.await_args.args[1]
        self.assertEqual(query.kbIds, [11, 12])
        self.assertEqual(query.query, "数据库事务 ACID")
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


class JobMatchToleranceTests(unittest.TestCase):
    def test_blank_and_null_model_output_is_cleaned_instead_of_rejected(self):
        match = JobMatch.model_validate({
            "job_id": 9, "reason": "  岗位注重后端工程化与稳定性建设，符合你的在线简历方向  ",
            "missing_skills": ["Redis", " ", "", None, "Kafka"],
        })
        self.assertEqual(match.missing_skills, ["Redis", "Kafka"])
        self.assertEqual(JobMatch.model_validate({"job_id": 9, "reason": "匹配"}).missing_skills, [])
        self.assertEqual(JobMatch.model_validate({"job_id": 9, "reason": "匹配", "missing_skills": None})
                         .missing_skills, [])
        # reason 放宽到 300 字符，超出上限仍拒绝。
        self.assertEqual(len(JobMatch.model_validate({"job_id": 9, "reason": "长" * 300}).reason), 300)
        with self.assertRaises(ValueError):
            JobMatch.model_validate({"job_id": 9, "reason": "长" * 301})
        with self.assertRaises(ValueError):
            JobMatch.model_validate({"job_id": 9, "reason": "   "})
        # 超长技能列表截断而不是整轮失败。
        self.assertEqual(
            JobMatch.model_validate({"job_id": 9, "reason": "匹配", "missing_skills": [f"s{i}" for i in range(20)]})
            .missing_skills,
            [f"s{i}" for i in range(8)],
        )
        self.assertEqual(JobMatches.model_validate({"recommendations": []}).recommendations, [])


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
            self.assertEqual(client.post(BASE + "/hr/stream", json={
                "timeoutMs": 2000, "input": {"threadId": "hr-1", "accountId": 1, "question": "你好"},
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
            stream = stream_assistant_turn(request, options)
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
               "salaryNegotiable": True, "skillTags": ["Java"], "description": "Java 开发",
               "experienceLevel": "UNLIMITED", "educationLevel": "BACHELOR"}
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
            "excludeCommunicated": "false",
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
