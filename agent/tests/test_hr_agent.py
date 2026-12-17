import json
import unittest
from unittest.mock import ANY, AsyncMock, patch

import httpx
from app.core.model_client import TimedCall
from app.modules.assistants.hr.state import HrRunContext
from fastapi import HTTPException
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage, AIMessageChunk
from langchain_core.runnables import RunnableLambda
from langgraph.checkpoint.memory import MemorySaver

from app.core import generation
from app.main import app
from app.modules.assistants.hr import conversation_flow, flow_support, nodes, search_flow
from app.modules.assistants.java_client import JavaAssistantClient
from app.modules.assistants.schemas import (
    CandidateMatch, CandidateMatches, CandidateSummary, GreetingDraft, HrContext, HrConversationRequest,
    HrConversationResult, HrRouteSlots, JobSummary,
)

BASE = "/internal/v1/ai/assistant"
REQUEST_ID = "hr-phase2-test"
MODEL_KEY = "secret-value-without-label-for-test"


class LocalModel(RunnableLambda):
    def __init__(self):
        super().__init__(self.route_answer)
        self.decision = {"intent": "GENERAL_CHAT"}
        self.matches = []
        self.greeting = "你好，我看了你的简历，想和你聊聊这个岗位。"
        self.parts = ["你好，", "有什么想聊的？"]
        self.route_inputs = []
        self.match_inputs = []
        self.greeting_inputs = []
        self.chat_inputs = []

    def route_answer(self, messages):
        system = messages[0].content
        if system.startswith(search_flow.MATCH_SYSTEM):
            self.match_inputs.append(messages)
            return AIMessage(content=json.dumps({"recommendations": self.matches}))
        if system.startswith(conversation_flow.GREETING_SYSTEM):
            self.greeting_inputs.append(messages)
            return AIMessage(content=json.dumps({"greeting": self.greeting}))
        self.route_inputs.append(messages)
        return AIMessage(content=json.dumps(self.decision))

    async def astream(self, messages, **_kwargs):
        self.chat_inputs.append(messages)
        for text in self.parts:
            yield AIMessageChunk(content=text)


class HrGraphTests(unittest.TestCase):
    def setUp(self):
        self.saver = MemorySaver()
        self.model = LocalModel()
        self.java = AsyncMock(spec=JavaAssistantClient)
        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9), self.job(21, "Go 后端")])
        self.java.search_hr_candidates.return_value = []
        self.java.get_hr_candidate.return_value = self.candidate(12)

        async def model_for_request(request, _options):
            request.state.model_api_key = MODEL_KEY
            return self.model

        self.enterContext(patch.object(generation, "chat_model", model_for_request))
        self.enterContext(patch.object(nodes, "chat_model", model_for_request))
        self.enterContext(patch.object(flow_support, "chat_model", model_for_request))
        self.enterContext(patch.object(app.state, "checkpoint_saver_override", self.saver, create=True))
        self.client = self.enterContext(TestClient(app))
        self.enterContext(patch.object(app.state, "java_assistant_client", self.java))

    def stream(self, thread_id="hr-5", *, question="你好", history=None, account_id=5):
        return self.frames("stream", {
            "timeoutMs": 60000,
            "input": {"threadId": thread_id, "accountId": account_id, "question": question, "history": history or []},
        })

    def resume(self, decision, **options):
        return self.frames("resume", {"threadId": "hr-5", "accountId": 5, "decision": decision, **options})

    def frames(self, endpoint, payload):
        response = self.client.post(BASE + "/hr/" + endpoint, headers={"X-Request-Id": REQUEST_ID}, json=payload)
        self.assertEqual(response.status_code, 200, response.text)
        self.assertTrue(response.headers["content-type"].startswith("text/event-stream"))
        self.assertEqual(response.headers["x-request-id"], REQUEST_ID)
        frames = []
        for frame in response.text.strip().split("\n\n"):
            event, data = frame.splitlines()
            frames.append((event.removeprefix("event: "), json.loads(data.removeprefix("data: "))))
        return frames

    def test_force_answer_threshold_is_fifteen_seconds(self):
        context = HrRunContext(request=None, options=TimedCall(timeoutMs=60000),
                               java_client=None, deadline_at=100.0)
        with patch.object(flow_support, "monotonic", return_value=84.999):
            self.assertFalse(nodes.near_deadline(context))
        with patch.object(flow_support, "monotonic", return_value=85.0):
            self.assertTrue(nodes.near_deadline(context))

    def test_streams_general_chat_with_published_jobs_and_checkpoints_turn(self):
        frames = self.stream()

        self.assertEqual([event for event, _ in frames], ["stage", "stage", "chunk", "chunk", "done"])
        self.assertEqual(frames[1][1], {"stage": "GENERAL_CHAT"})
        self.assertEqual([data["text"] for event, data in frames if event == "chunk"], self.model.parts)
        self.assertEqual(frames[-1][1]["intent"], "GENERAL_CHAT")
        self.java.get_hr_context.assert_awaited_once_with(5, request_id=REQUEST_ID, timeout=ANY)
        self.assertIn("Java 后端", self.model.chat_inputs[0][0].content)
        self.assertIn("Go 后端", self.model.chat_inputs[0][0].content)
        saved = self.client.portal.call(self.saver.aget_tuple, self.thread_config())
        self.assertEqual(saved.checkpoint["channel_values"]["history"][-1]["question"], "你好")

    def test_candidate_search_keeps_only_real_candidates_and_builds_cards(self):
        self.model.decision = {"intent": "CANDIDATE_SEARCH", "slots": {"query": "后端"}}
        self.java.search_hr_candidates.return_value = [self.candidate(12), self.candidate(13, name="小航")]
        self.model.matches = [
            {"candidate_id": 404, "reason": "虚构候选人", "matched_skills": ["Go"],
             "verify_questions": ["会 Go 吗？", "几年经验？"]},
            {"candidate_id": 13, "reason": "有订单系统经验", "matched_skills": ["Java", "Spring"],
             "verify_questions": ["主导过哪些模块？", "并发量级？", "为什么离职？"]},
            {"candidate_id": 12, "reason": "技能匹配", "matched_skills": ["Java"],
             "verify_questions": ["项目规模？", "团队协作方式？"]},
            {"candidate_id": 13, "reason": "重复候选人", "matched_skills": [],
             "verify_questions": ["重复？", "重复？"]},
        ]

        frames = self.stream(question="帮我找 Java 后端 的候选人")

        self.assertEqual(frames[1][1], {"stage": "CANDIDATE_SEARCH"})
        cards = frames[-1][1]["cards"]
        self.assertEqual([card["type"] for card in cards], ["CANDIDATE_RECOMMENDATION"] * 2)
        self.assertEqual([card["meta"]["candidateId"] for card in cards], [13, 12])
        self.assertEqual(cards[0]["url"], "/hr/resumes?candidate=13")
        self.assertEqual(cards[0]["actionLabel"], "查看简历")
        self.assertEqual(cards[0]["title"], "小航")
        self.assertEqual(cards[0]["subtitle"], "Java 开发 · 26 岁")
        self.assertEqual(cards[0]["meta"]["matchedSkills"], ["Java", "Spring"])
        self.assertEqual(cards[0]["meta"]["verifyQuestions"], ["主导过哪些模块？", "并发量级？", "为什么离职？"])
        self.assertFalse(cards[0]["meta"]["communicated"])
        self.assertIsNone(cards[0]["meta"]["existingConversationId"])
        self.assertNotIn("虚构候选人", str(frames))
        # 关联岗位来自本轮绑定的自有岗位，送给模型做匹配。
        self.assertIn("Java 后端", self.model.match_inputs[0][-1].content)
        self.java.search_hr_candidates.assert_awaited_once()
        self.assertEqual(self.java.search_hr_candidates.await_args.kwargs["job_id"], 9)
        snapshot = self.client.portal.call(app.state.hr_graph.aget_state, self.thread_config())
        self.assertEqual([item["id"] for item in snapshot.values["last_recommended_candidates"]], [13, 12])

    def test_empty_candidate_search_relaxes_only_one_filter_and_retries_once(self):
        self.model.decision = {"intent": "CANDIDATE_SEARCH", "slots": {
            "query": "后端", "job_id": 9, "skill_tags": ["Go"],
        }}
        self.model.matches = [
            {"candidate_id": 12, "reason": "有后端开发经验", "matched_skills": ["Go"],
             "verify_questions": ["Go 并发实践？", "线上排障经历？"]},
        ]
        self.java.search_hr_candidates.side_effect = [[], [self.candidate(12)]]

        frames = self.stream(question="帮我找 Java 后端 的候选人")

        self.assertEqual(self.java.search_hr_candidates.await_count, 2)
        first, second = [call.kwargs for call in self.java.search_hr_candidates.await_args_list]
        self.assertEqual((first["job_id"], first["skill_tags"], first["q"]), (9, ["Go"], "后端"))
        self.assertEqual((second["job_id"], second["skill_tags"], second["q"]), (None, ["Go"], "后端"))
        self.assertIn(("stage", {"stage": "RELAX_SEARCH"}), frames)
        self.assertIn("放宽一项", frames[-1][1]["answer"])
        # 岗位绑定已放宽，匹配阶段不能再用原岗位打分。
        self.assertIn("null", self.model.match_inputs[0][-1].content)
        snapshot = self.client.portal.call(app.state.hr_graph.aget_state, self.thread_config())
        self.assertIsNone(snapshot.values.get("search_job"))
        prompt = self.model.match_inputs[0][-1].content
        self.assertIn("Java 后端", prompt)  # 原问可以包含标题，岗位绑定仍由显式 search_job 控制。

        self.java.search_hr_candidates.reset_mock(side_effect=True)
        self.java.search_hr_candidates.side_effect = None
        self.java.search_hr_candidates.return_value = []
        self.model.decision = {"intent": "CANDIDATE_SEARCH", "slots": {"query": "后端"}}
        frames = self.stream(thread_id="hr-single-filter")

        self.java.search_hr_candidates.assert_awaited_once()
        self.assertIn("暂时没有找到", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])

    def test_search_without_any_match_still_reports_no_candidates(self):
        self.model.decision = {"intent": "CANDIDATE_SEARCH", "slots": {"query": "后端"}}
        self.java.search_hr_candidates.return_value = []

        frames = self.stream()

        self.assertIn("暂时没有找到", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        self.assertFalse(self.model.match_inputs)

    def test_empty_model_recommendations_does_not_force_unrelated_candidates(self):
        self.model.decision = {"intent": "CANDIDATE_SEARCH", "slots": {"job_id": 9}}
        self.java.search_hr_candidates.return_value = [self.candidate(12)]
        self.model.matches = []

        frames = self.stream()

        self.assertIn("暂时没有找到", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        snapshot = self.client.portal.call(app.state.hr_graph.aget_state, self.thread_config())
        self.assertEqual(snapshot.values["last_recommended_candidates"], [])

    def test_ordinal_reference_drafts_greeting_then_creates_with_edited_values(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")

        frames = self.stream(question="联系第一个候选人")

        event, pending = frames[-1]
        self.assertEqual(event, "interrupt")
        self.assertEqual(pending["actionType"], "START_CONVERSATION")
        self.assertEqual(pending["title"], "确认发起沟通")
        self.assertEqual(pending["summary"], "小航 · Java 后端")
        self.assertEqual(pending["payload"]["candidateId"], 13)
        self.assertEqual(pending["payload"]["jobId"], 9)
        self.assertEqual(pending["payload"]["greeting"], self.model.greeting)
        self.assertEqual(pending["payload"]["publishedJobs"], [
            {"id": 9, "title": "Java 后端", "city": "杭州"},
            {"id": 21, "title": "Go 后端", "city": "杭州"},
        ])
        self.java.get_hr_candidate.assert_awaited_once_with(5, 13, job_id=9, request_id=REQUEST_ID, timeout=ANY)
        self.assertIn("订单系统", self.model.greeting_inputs[0][-1].content)
        self.java.start_hr_conversation.assert_not_called()
        # 确认卡挂起时重复提问只会回放同一份载荷。
        self.assertEqual(self.stream(question="另外一个问题")[-1], ("interrupt", pending))

        self.java.start_hr_conversation.return_value = HrConversationResult(
            conversation_id=99, reused=False, status="ACTIVE", candidate_name="小航", job_title="Go 后端",
        )
        frames = self.resume("confirm", jobId=21, greeting="改过的招呼语")

        self.assertEqual(frames[0][1]["stage"], "CREATING_CONVERSATION")
        self.assertEqual(frames[-1][0], "done")
        sent = self.java.start_hr_conversation.await_args.args[0]
        self.assertEqual(sent, HrConversationRequest(hr_account_id=5, candidate_id=13, job_id=21,
                                                     greeting="改过的招呼语"))
        self.assertEqual(frames[-1][1]["cards"], [{
            "type": "CONVERSATION", "title": "Go 后端", "subtitle": "小航",
            "summary": "已向 小航 发起沟通，招呼语已发送。", "url": "/messages/99",
            "actionLabel": "前往沟通", "meta": {"conversationId": 99, "reused": False, "communicated": True},
        }])
        self.assertEqual(self.resume("confirm")[-1][1]["code"], 409)

    def test_concurrent_creation_reuses_the_original_conversation(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")
        self.java.start_hr_conversation.return_value = HrConversationResult(
            conversation_id=77, reused=True, status="ACTIVE", candidate_name="小航", job_title="Java 后端",
        )

        frames = self.resume("confirm")

        self.assertIn("已直接进入原会话", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"][0]["url"], "/messages/77")
        self.assertTrue(frames[-1][1]["cards"][0]["meta"]["reused"])

    def test_existing_conversation_returns_card_without_confirmation(self):
        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9)])
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"candidate_id": 12}}
        self.java.get_hr_candidate.return_value = self.candidate(
            12, communicated=True, existing=88,
        )

        frames = self.stream(question="联系候选人 12")

        self.assertNotIn("interrupt", [event for event, _ in frames])
        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(frames[-1][1]["cards"], [{
            "type": "CONVERSATION", "title": "Java 后端", "subtitle": "小帆",
            "summary": "小帆 已就「Java 后端」沟通过，已为你打开原会话，不需要重复发起。",
            "url": "/messages/88", "actionLabel": "前往沟通",
            "meta": {"conversationId": 88, "reused": True, "communicated": True},
        }])
        self.assertFalse(self.model.greeting_inputs)
        self.java.start_hr_conversation.assert_not_called()

    def test_cancel_does_not_call_java_creation(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")

        frames = self.resume("cancel")

        self.assertEqual(frames[-1][0], "done")
        self.assertIn("已取消", frames[-1][1]["answer"])
        self.assertEqual(frames[-1][1]["cards"], [])
        self.java.start_hr_conversation.assert_not_called()

    def test_failed_creation_can_be_retried_or_cancelled_and_chat_continues(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")
        self.java.start_hr_conversation.side_effect = [
            HTTPException(status_code=504),
            HrConversationResult(conversation_id=99, reused=False, status="ACTIVE",
                                 candidate_name="小航", job_title="Java 后端"),
        ]

        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("confirm")[-1][1]["code"], 504)
        frames = self.resume("confirm", greeting="重试时的招呼语")
        self.assertEqual(frames[-1][0], "done")
        first, second = [call.args[0] for call in self.java.start_hr_conversation.await_args_list]
        # OPT-04：重试携带的新招呼语必须写回草稿，不能静默丢弃。
        self.assertNotEqual(first, second)
        self.assertEqual(first.greeting, self.model.greeting)
        self.assertEqual(second.greeting, "重试时的招呼语")
        self.assertEqual((first.job_id, second.job_id), (9, 9))

        # 另一个线程里失败后选择取消，仍可继续对话。
        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9)])
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"candidate_id": 12}}
        self.java.get_hr_candidate.return_value = self.candidate(12)
        self.java.start_hr_conversation.side_effect = HTTPException(status_code=504)
        self.assertEqual(self.stream(thread_id="hr-cancel", question="联系候选人 12")[-1][0], "interrupt")
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.frames("resume", {
                "threadId": "hr-cancel", "accountId": 5, "decision": "confirm"})[-1][1]["code"], 504)
        frames = self.frames("resume", {"threadId": "hr-cancel", "accountId": 5, "decision": "cancel"})
        self.assertIn("已取消", frames[-1][1]["answer"])
        self.model.decision = {"intent": "GENERAL_CHAT"}
        self.assertEqual(self.stream(thread_id="hr-cancel", question="继续聊天")[-1][1]["intent"], "GENERAL_CHAT")

    def test_retry_with_explicit_nulls_keeps_the_saved_job_and_greeting(self):
        # Java PythonAiClient 会显式发送 jobId=null / greeting=null，不能被当成用户修改。
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")
        self.java.start_hr_conversation.side_effect = [
            HTTPException(status_code=504),
            HrConversationResult(conversation_id=99, reused=False, status="ACTIVE",
                                 candidate_name="小航", job_title="Java 后端"),
        ]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.frames("resume", {
                "threadId": "hr-5", "accountId": 5, "decision": "confirm", "jobId": None, "greeting": None,
            })[-1][1]["code"], 504)

        frames = self.frames("resume", {
            "threadId": "hr-5", "accountId": 5, "decision": "confirm", "jobId": None, "greeting": None,
        })

        self.assertEqual(frames[-1][0], "done")
        self.assertNotIn("error", [event for event, _ in frames])
        first, second = [call.args[0] for call in self.java.start_hr_conversation.await_args_list]
        # null 被忽略：岗位仍是 9，招呼语仍是生成时的版本。
        self.assertEqual((first.job_id, second.job_id), (9, 9))
        self.assertEqual(first.greeting, self.model.greeting)
        self.assertEqual(second.greeting, self.model.greeting)

    def test_creating_retry_with_illegal_job_is_rejected_before_calling_java(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")
        self.java.start_hr_conversation.side_effect = HTTPException(status_code=504)
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            self.assertEqual(self.resume("confirm")[-1][1]["code"], 504)
        self.java.start_hr_conversation.reset_mock(side_effect=True)

        # 创建失败后的重试分支同样要在续跑前校验岗位归属。
        event, payload = self.resume("confirm", jobId=999)[-1]

        self.assertEqual(event, "error")
        self.assertEqual(payload["code"], 400)
        self.assertIn("不在你在招的岗位列表", payload["message"])
        self.java.start_hr_conversation.assert_not_called()
        # 会话仍停留在可重试状态，改回合法岗位即可完成创建。
        snapshot = self.client.portal.call(app.state.hr_graph.aget_state, self.thread_config())
        self.assertEqual(snapshot.next, ("create_conversation",))
        self.java.start_hr_conversation.return_value = HrConversationResult(
            conversation_id=99, reused=False, status="ACTIVE", candidate_name="小航", job_title="Go 后端",
        )
        self.assertEqual(self.resume("confirm", jobId=21)[-1][0], "done")
        self.assertEqual(self.java.start_hr_conversation.await_args.args[0].job_id, 21)

    def test_edited_job_outside_published_jobs_is_rejected(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")

        event, payload = self.resume("confirm", jobId=999)[-1]

        # 非法岗位在续跑前就被拦下并给出明确说明，不会推进到创建节点形成 403 死锁。
        self.assertEqual(event, "error")
        self.assertEqual(payload["code"], 400)
        self.assertIn("不在你在招的岗位列表", payload["message"])
        self.java.start_hr_conversation.assert_not_called()
        # 失败后仍可用合法岗位继续确认，而不是被卡死。
        self.java.start_hr_conversation.return_value = HrConversationResult(
            conversation_id=99, reused=False, status="ACTIVE", candidate_name="小航", job_title="Go 后端",
        )
        frames = self.resume("confirm", jobId=21)
        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(self.java.start_hr_conversation.await_args.args[0].job_id, 21)

    def test_successful_creation_remembers_the_job_for_the_next_turn(self):
        self.recommend_two_candidates()
        self.model.decision = {"intent": "START_CONVERSATION"}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")
        self.assertEqual(self.stream(question="联系第一个候选人")[-1][0], "interrupt")
        self.java.start_hr_conversation.return_value = HrConversationResult(
            conversation_id=99, reused=False, status="ACTIVE", candidate_name="小航", job_title="Go 后端",
        )

        self.assertEqual(self.resume("confirm", jobId=21)[-1][0], "done")

        snapshot = self.client.portal.call(app.state.hr_graph.aget_state, self.thread_config())
        self.assertEqual(snapshot.values["active_job_id"], 21)

    def test_reused_conversation_is_not_rerouted_to_clarify(self):
        # OPT-03：上一轮遗留的澄清标记不能让复用会话的结果被 CLARIFY 覆盖。
        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9)])
        self.client.portal.call(app.state.hr_graph.aupdate_state, self.thread_config("hr-reuse"), {
            "account_id": 5, "need_clarification": True, "clarify_question": "你想用哪个岗位？",
            "conversation_draft": None,
        })
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"candidate_id": 101}}
        self.java.get_hr_candidate.return_value = self.candidate(101, communicated=True, existing=88)

        frames = self.stream(thread_id="hr-reuse", question="帮我用第2个岗位联系候选人101")

        self.assertNotIn(("stage", {"stage": "CLARIFY"}), frames)
        self.assertIn(("stage", {"stage": "CONVERSATION_REUSED"}), frames)
        self.assertEqual(frames[-1][0], "done")
        done = frames[-1][1]
        self.assertFalse(done["needClarification"])
        self.assertIsNone(done["clarifyQuestion"])
        self.assertIn("已就「Java 后端」沟通过", done["answer"])
        self.assertEqual(done["cards"][0]["url"], "/messages/88")
        snapshot = self.client.portal.call(app.state.hr_graph.aget_state, self.thread_config("hr-reuse"))
        self.assertFalse(snapshot.values["need_clarification"])
        self.assertIsNone(snapshot.values["clarify_question"])
        self.assertEqual(snapshot.values["active_job_id"], 9)

    def test_hr_job_and_candidate_ordinals_do_not_cross_match(self):
        # HR 侧只解析候选人序号，「第2个岗位」「第一个方向」都不能命中。
        self.assertIsNone(conversation_flow.ordinal_index("帮我用第2个岗位联系候选人101"))
        self.assertIsNone(conversation_flow.ordinal_index("第一个方向想练 Spring"))
        self.assertEqual(conversation_flow.ordinal_index("联系第2个候选人"), 2)
        self.assertEqual(conversation_flow.ordinal_index("第一个"), 1)

    def test_job_ordinal_does_not_override_model_candidate_id(self):
        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9), self.job(21, "Go 后端")])
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"job_id": 21, "candidate_id": 101}}
        self.java.get_hr_candidate.return_value = self.candidate(101, communicated=True, existing=88)

        frames = self.stream(question="帮我用第2个岗位联系候选人101")

        self.assertEqual(frames[-1][0], "done")
        self.java.get_hr_candidate.assert_awaited_once_with(5, 101, job_id=21, request_id=REQUEST_ID, timeout=ANY)

    def test_ordinal_reference_wins_over_a_model_supplied_candidate_id(self):
        self.recommend_two_candidates()
        # 模型把序号 1 误填成候选人 ID 时，仍然按推荐顺序解析。
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"candidate_id": 1}}
        self.java.get_hr_candidate.return_value = self.candidate(13, name="小航")

        frames = self.stream(question="联系第一个候选人")

        self.assertEqual(frames[-1][0], "interrupt")
        self.assertEqual(frames[-1][1]["payload"]["candidateId"], 13)
        self.java.get_hr_candidate.assert_awaited_once_with(5, 13, job_id=9, request_id=REQUEST_ID, timeout=ANY)

    def test_clarifies_when_no_published_job_or_candidate(self):
        self.java.get_hr_context.return_value = HrContext(published_jobs=[])
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"candidate_id": 12}}
        frames = self.stream(thread_id="hr-no-job")
        self.assertEqual(frames[1][1], {"stage": "CLARIFY"})
        self.assertIn("还没有已发布的岗位", frames[-1][1]["answer"])
        self.java.get_hr_candidate.assert_not_called()

        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9), self.job(21, "Go 后端")])
        self.model.decision = {"intent": "START_CONVERSATION", "slots": {"candidate_id": 12}}
        frames = self.stream(thread_id="hr-no-target-job")
        self.assertIn("哪个在招岗位", frames[-1][1]["answer"])

        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9)])
        self.model.decision = {"intent": "START_CONVERSATION"}
        frames = self.stream(thread_id="hr-no-candidate")
        self.assertIn("哪位候选人", frames[-1][1]["answer"])
        self.assertTrue(frames[-1][1]["needClarification"])

    def test_unresolvable_ordinal_is_clarified_instead_of_guessing(self):
        self.java.get_hr_context.return_value = HrContext(published_jobs=[self.job(9)])
        self.model.decision = {"intent": "START_CONVERSATION"}
        frames = self.stream(question="联系第三个候选人")

        self.assertIn("找不到这个推荐序号", frames[-1][1]["answer"])
        self.java.get_hr_candidate.assert_not_called()

    def test_clarify_short_circuits_the_selected_branch(self):
        self.model.decision = {
            "intent": "CANDIDATE_SEARCH", "need_clarification": True, "clarify_question": "想找什么方向的人？",
        }
        frames = self.stream()

        self.assertEqual(frames[1], ("stage", {"stage": "CLARIFY"}))
        self.assertEqual(frames[2], ("chunk", {"text": "想找什么方向的人？"}))
        self.assertTrue(frames[-1][1]["needClarification"])
        self.assertEqual(frames[-1][1]["clarifyQuestion"], "想找什么方向的人？")
        self.java.search_hr_candidates.assert_not_called()

    def test_unknown_intent_and_blank_slots_fall_back_to_general_chat(self):
        self.model.decision = {"intent": "UNRECOGNIZED"}
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream(thread_id="hr-unknown")
        self.assertEqual(frames[-1][1]["intent"], "GENERAL_CHAT")

        self.model.decision = {"intent": "CANDIDATE_SEARCH", "slots": {
            "query": "  ", "skill_tags": [], "job_id": None, "greeting_hint": "",
        }}
        frames = self.stream(thread_id="hr-blank")
        self.assertEqual(frames[-1][1]["intent"], "CANDIDATE_SEARCH")
        kwargs = self.java.search_hr_candidates.await_args.kwargs
        self.assertEqual((kwargs["q"], kwargs["skill_tags"], kwargs["job_id"]), (None, [], None))

    def test_cannot_continue_another_hr_thread(self):
        self.stream()
        self.java.reset_mock()
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream(account_id=79)

        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 403)
        self.java.get_hr_context.assert_not_called()

    def test_delete_removes_only_the_selected_thread(self):
        self.stream()
        self.stream(thread_id="hr-6")

        response = self.client.delete(BASE + "/threads/hr-5")

        self.assertEqual(response.status_code, 204)
        self.assertIsNone(self.client.portal.call(self.saver.aget_tuple, self.thread_config()))
        self.assertIsNotNone(self.client.portal.call(self.saver.aget_tuple, self.thread_config("hr-6")))
        self.assertEqual(self.client.delete(BASE + "/threads/hr-5").status_code, 204)

    def recommend_two_candidates(self):
        self.model.decision = {"intent": "CANDIDATE_SEARCH"}
        self.java.search_hr_candidates.return_value = [self.candidate(12), self.candidate(13, name="小航")]
        self.model.matches = [
            {"candidate_id": 13, "reason": "有订单系统经验", "matched_skills": ["Java"],
             "verify_questions": ["主导过哪些模块？", "并发量级？"]},
            {"candidate_id": 12, "reason": "技能匹配", "matched_skills": ["Java"],
             "verify_questions": ["项目规模？", "团队协作方式？"]},
        ]
        frames = self.stream(question="帮我找 Java 后端 的候选人")
        self.assertEqual([card["meta"]["candidateId"] for card in frames[-1][1]["cards"]], [13, 12])

    @staticmethod
    def thread_config(thread_id="hr-5"):
        return {"configurable": {"thread_id": thread_id}}

    @staticmethod
    def job(job_id, title="Java 后端"):
        return JobSummary(
            id=job_id, title=title, city="杭州", employment_type="FULL_TIME", salary_negotiable=True,
            skill_tags=["Java"], description="负责后端服务", experience_level="UNLIMITED",
            education_level="BACHELOR",
        )

    @staticmethod
    def candidate(candidate_id, *, name="小帆", communicated=False, existing=None):
        return CandidateSummary(
            candidate_account_id=candidate_id, display_name=name, gender="MALE", age=26,
            job_intentions=["Java 开发"], skill_tags=["Java", "Spring"],
            work_experiences=[{"company": "某科技", "position": "后端工程师", "description": "负责订单系统"}],
            project_experiences=[], education_experiences=[], communicated=communicated,
            communicated_job_ids=[9] if communicated else [], existing_conversation_id=existing,
            existing_conversation_status="ACTIVE" if existing else None,
        )


class HrSchemaToleranceTests(unittest.TestCase):
    def test_blank_and_null_model_output_is_cleaned_instead_of_rejected(self):
        slots = HrRouteSlots.model_validate({
            "query": "  ", "skill_tags": ["Go", " ", "", None, " Java "], "greeting_hint": "",
        })
        self.assertIsNone(slots.query)
        self.assertIsNone(slots.greeting_hint)
        self.assertEqual(slots.skill_tags, ["Go", "Java"])
        self.assertEqual(HrRouteSlots.model_validate({"skill_tags": None}).skill_tags, [])

        match = CandidateMatch.model_validate({
            "candidate_id": 13, "reason": "有订单系统经验",
            "matched_skills": ["Java", " ", None, "Spring"],
            "verify_questions": ["问题一", " ", "问题二", "问题三", "问题四"],
        })
        self.assertEqual(match.matched_skills, ["Java", "Spring"])
        self.assertEqual(match.verify_questions, ["问题一", "问题二", "问题三"])
        self.assertEqual(CandidateMatch.model_validate({
            "candidate_id": 13, "reason": "只有理由",
        }).verify_questions, [])
        self.assertEqual(CandidateMatches.model_validate({"recommendations": []}).recommendations, [])
        self.assertEqual(len(GreetingDraft.model_validate({"greeting": "招" * 500}).greeting), 500)
        with self.assertRaises(ValueError):
            GreetingDraft.model_validate({"greeting": "招" * 501})


class HrJavaAssistantClientTests(unittest.IsolatedAsyncioTestCase):
    async def test_hr_tools_route_arguments_and_request_id(self):
        requests = []
        job = {"id": 9, "title": "Java 后端", "city": "杭州", "employmentType": "FULL_TIME",
               "salaryNegotiable": True, "skillTags": ["Java"], "description": "负责后端服务",
               "experienceLevel": "UNLIMITED", "educationLevel": "BACHELOR"}
        candidate = {"candidateAccountId": 13, "displayName": "小航", "jobIntentions": ["Java 开发"],
                     "skillTags": ["Java"], "communicated": True, "communicatedJobIds": [9],
                     "existingConversationId": 88, "existingConversationStatus": "ACTIVE"}
        data = [
            [job],
            [candidate],
            candidate,
            {"conversationId": 99, "reused": False, "status": "ACTIVE",
             "candidateName": "小航", "jobTitle": "Java 后端"},
        ]

        def handle(request):
            requests.append(request)
            return httpx.Response(200, json={"code": 200, "data": data.pop(0)})

        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as http:
            java = JavaAssistantClient(http, "http://java-service:8080/")
            context = await java.get_hr_context(5, request_id=REQUEST_ID)
            found = await java.search_hr_candidates(
                5, q="后端", skill_tags=["Java", "Go"], job_id=9, exclude_communicated=True,
                limit=20, request_id=REQUEST_ID,
            )
            detail = await java.get_hr_candidate(5, 13, job_id=9, request_id=REQUEST_ID)
            created = await java.start_hr_conversation(
                HrConversationRequest(hr_account_id=5, candidate_id=13, job_id=9, greeting="你好"),
                request_id=REQUEST_ID,
            )

        self.assertEqual([item.id for item in context.published_jobs], [9])
        self.assertEqual(found[0].display_name, "小航")
        self.assertEqual(detail.existing_conversation_id, 88)
        self.assertEqual(created.conversation_id, 99)
        self.assertEqual([request.url.path for request in requests], [
            "/internal/v1/assistant-tools/hr/5/context",
            "/internal/v1/assistant-tools/hr/5/candidates",
            "/internal/v1/assistant-tools/hr/5/candidates/13",
            "/internal/v1/assistant-tools/hr/conversations",
        ])
        self.assertTrue(all(request.headers["x-request-id"] == REQUEST_ID for request in requests))
        self.assertEqual(sorted(requests[1].url.params.multi_items()), sorted([
            ("q", "后端"), ("jobId", "9"), ("excludeCommunicated", "true"), ("limit", "20"),
            ("skillTags", "Java"), ("skillTags", "Go"),
        ]))
        self.assertEqual(json.loads(requests[3].content), {
            "hrAccountId": 5, "candidateId": 13, "jobId": 9, "greeting": "你好",
        })
