import json
import asyncio
from contextlib import contextmanager
from time import monotonic
from types import SimpleNamespace
import unittest
from functools import partial
from unittest.mock import ANY, AsyncMock, patch
from uuid import uuid4

import httpx
from fastapi import HTTPException
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage, AIMessageChunk, ToolMessage
from langgraph.checkpoint.memory import MemorySaver
from openai import APIStatusError, APITimeoutError

from app.core import generation
from app.core.model_client import TimedCall
from app.modules.assistants.candidate.state import CandidateRunContext
from app.modules.assistants.candidate import tools as candidate_tools
from app.modules.assistants import router as assistant_router
from app.main import app
from app.modules.assistants.candidate import nodes, streaming, results as candidate_results
from app.modules.assistants.candidate.tools import TOOLS
from app.modules.assistants.java_client import JavaAssistantClient
from app.modules.assistants.schemas import (
    JobDetail,
    JobSummary,
    MockInterviewResult,
    ProfileContext,
    ResumeAnalysisSummary,
)
from app.modules.knowledgebase.vector_schemas import VectorChunk, VectorChunks

BASE = "/internal/v1/ai/assistant"
REQUEST_ID = "candidate-stage3a-test"


class LocalBoundModel:
    def __init__(self, owner):
        self.owner = owner

    def bind_tools(self, tools):
        self.owner.bound_tool_schemas.append({
            tool.name: set(tool.tool_call_schema.model_fields) for tool in tools
        })
        return self

    async def astream(self, messages, **_kwargs):
        self.owner.model_inputs.append(messages)
        response = self.owner.responses.pop(0) if self.owner.responses else ["已根据现有信息整理。"]
        if isinstance(response, BaseException):
            raise response
        for item in response:
            if isinstance(item, BaseException):
                raise item
            if isinstance(item, dict) and "delay" in item:
                await asyncio.sleep(item["delay"])
                continue
            if isinstance(item, AIMessageChunk):
                yield item
            elif isinstance(item, dict) and "tool" in item:
                calls = []
                for index, call in enumerate(item["tool"]):
                    calls.append({
                        "name": call["name"],
                        "args": json.dumps(call.get("args", {}), ensure_ascii=False),
                        "id": uuid4().hex,
                        "index": index,
                    })
                yield AIMessageChunk(content="", tool_call_chunks=calls)
            else:
                yield AIMessageChunk(content=str(item))


class LocalModel:
    def __init__(self):
        self.responses = []
        self.model_inputs = []
        self.bound_tool_schemas = []

    def bind_tools(self, tools):
        return LocalBoundModel(self).bind_tools(tools)

    async def astream(self, messages, **kwargs):
        async for chunk in LocalBoundModel(self).astream(messages, **kwargs):
            yield chunk


class CandidateAgentTests(unittest.TestCase):
    def setUp(self):
        self.saver = MemorySaver()
        self.model = LocalModel()
        self.java = AsyncMock(spec=JavaAssistantClient)
        self.java.get_profile_context.return_value = ProfileContext()
        self.java.get_resume_analyses.return_value = []
        self.java.get_interview_reviews.return_value = []
        self.java.search_jobs.return_value = []
        self.model_api_key = "sk-candidate-model-secret"
        self.search_vectors = self.enterContext(patch.object(nodes, "chat_model", new_callable=AsyncMock))
        self.enterContext(patch.object(generation, "chat_model", new_callable=AsyncMock))

        async def provide_model(request, _options):
            request.state.model_api_key = self.model_api_key
            return self.model

        self.search_vectors.side_effect = provide_model
        generation.chat_model.side_effect = provide_model
        self.vector_search = self.enterContext(patch(
            "app.modules.assistants.candidate.tools.rag_graph.retrieve_verified_sources", new_callable=AsyncMock,
        ))
        self.enterContext(patch.object(app.state, "checkpoint_saver_override", self.saver, create=True))
        self.client = self.enterContext(TestClient(app))
        self.enterContext(patch.object(app.state, "java_assistant_client", self.java))

    def stream(self, thread_id="candidate-17", *, question="你好", history=None, account_id=17):
        return self.frames("stream", {
            "timeoutMs": 60000,
            "input": {"threadId": thread_id, "accountId": account_id,
                      "question": question, "history": history or []},
        })

    def resume(self, decision, **options):
        return self.frames("resume", {
            "threadId": "candidate-17", "accountId": 17, "decision": decision, **options,
        })

    def frames(self, endpoint, payload):
        response = self.client.post(
            BASE + "/candidate/" + endpoint,
            headers={"X-Request-Id": REQUEST_ID}, json=payload,
        )
        self.assertEqual(response.status_code, 200, response.text)
        self.assertTrue(response.headers["content-type"].startswith("text/event-stream"))
        self.assertEqual(response.headers["x-request-id"], REQUEST_ID)
        frames = []
        for frame in response.text.strip().split("\n\n"):
            event, data = frame.splitlines()
            frames.append((event.removeprefix("event: "), json.loads(data.removeprefix("data: "))))
        return frames

    @staticmethod
    def calls(*calls):
        return [{"tool": [{"name": name, "args": args} for name, args in calls]}]

    @staticmethod
    def thread_config(thread_id="candidate-17"):
        return {"configurable": {"thread_id": thread_id}}

    @staticmethod
    def job(job_id, title="Java 后端工程师"):
        return JobSummary(
            id=job_id, title=title, city="杭州", employment_type="FULL_TIME",
            salary_negotiable=True, skill_tags=["Java", "Spring"],
            description="负责 Java 服务设计、开发和稳定性建设。",
            experience_level="UNLIMITED", education_level="BACHELOR",
        )

    def test_force_answer_threshold_is_exactly_fifteen_seconds(self):
        context = CandidateRunContext(request=None, options=TimedCall(timeoutMs=60000),
                                      java_client=None, deadline_at=100.0)
        with patch.object(streaming, "monotonic", return_value=84.999):
            self.assertFalse(streaming._near_deadline(context))
        with patch.object(streaming, "monotonic", return_value=85.0):
            self.assertTrue(streaming._near_deadline(context))

    def test_force_answer_threshold_blocks_tool_calls_even_with_old_answer(self):
        state = {
            "answer": "上一轮的回答",
            "force_answer": True,
            "turn_messages": [AIMessage(content="", tool_calls=[{
                "name": "search_jobs", "args": {"query": "Java"}, "id": "call-1", "type": "tool_call",
            }])],
        }
        self.assertEqual(nodes.after_agent(state), "force_answer_node")

    def test_tool_error_contract_is_flat_and_auth_errors_keep_identity(self):
        for status, error_name in ((404, "not_found"), (409, "conflict"),
                                   (502, "dependency_unavailable"), (504, "dependency_timeout")):
            error = HTTPException(status_code=status, detail="private detail")
            self.assertEqual(json.loads(candidate_tools.handle_tool_error(error)), {
                "ok": False, "status": status, "error": error_name,
            })
        for status in (401, 403):
            error = HTTPException(status_code=status, detail="private detail")
            with self.assertRaises(HTTPException) as raised:
                candidate_tools.handle_tool_error(error)
            self.assertIs(raised.exception, error)

    def test_invalid_tool_arguments_are_returned_to_the_model_for_correction(self):
        self.model.responses = [
            self.calls(("search_jobs", {"employment_type": "INVALID"})),
            self.calls(("search_jobs", {"employment_type": "FULL_TIME"})), ["已修正筛选条件。"],
        ]
        frames = self.stream()
        self.assertEqual(frames[-1][0], "done")
        error = json.loads(self.model.model_inputs[1][-1].content)
        self.assertEqual(error["error"]["type"], "invalid_arguments")
        self.java.search_jobs.assert_awaited_once()
        self.assertEqual(self.java.search_jobs.await_args.kwargs["employment_type"], "FULL_TIME")

    def test_tool_dependency_failures_have_flat_observations_and_finish_without_cards(self):
        for status in (404, 409, 502, 504):
            with self.subTest(status=status):
                self.java.get_resume_analyses.side_effect = HTTPException(status_code=status)
                self.model.responses = [self.calls(("get_resume_analysis_report", {})), ["暂时无法读取报告。"]]
                frames = self.stream(thread_id=f"dependency-{status}")
                result = json.loads(self.model.model_inputs[-1][-1].content)
                self.assertEqual(set(result), {"ok", "status", "error"})
                self.assertIs(result["ok"], False)
                self.assertEqual(result["status"], status)
                self.assertIsInstance(result["error"], str)
                self.assertEqual(frames[-1][0], "done")
                self.assertEqual(frames[-1][1]["cards"], [])

    def test_tool_authentication_and_authorization_failures_stop_the_turn(self):
        for status in (401, 403):
            with self.subTest(status=status):
                self.java.get_resume_analyses.side_effect = HTTPException(status_code=status)
                self.model.responses = [self.calls(("get_resume_analysis_report", {})), ["不应该生成。"]]
                with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
                    frames = self.stream(thread_id=f"auth-{status}")
                self.assertEqual(frames[-1][0], "error")
                self.assertEqual(frames[-1][1]["code"], status)
                self.assertNotIn("done", [event for event, _ in frames])

    def test_transient_failure_before_first_chunk_is_not_retried_by_agent(self):
        self.model.responses = [httpx.ReadError("transient"), ["已恢复。"]]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream()
        self.assertEqual(len(self.model.model_inputs), 1)
        self.assertEqual(frames[-1][0], "error")

    def test_transport_failure_after_first_internal_chunk_discards_text_without_retry(self):
        self.model.responses = [["不能输出的半截文本", httpx.ReadError("stream disconnected")], ["不会重试。"]]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream()
        self.assertEqual(len(self.model.model_inputs), 1)
        self.assertFalse(any(event in {"chunk", "done"} for event, _ in frames))
        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 502)

    def test_deadline_cancels_a_partial_response_and_releases_the_thread(self):
        self.model.responses = [["不能输出的半截文本", {"delay": 0.2}]]
        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.frames("stream", {"timeoutMs": 50, "input": {
                "threadId": "candidate-17", "accountId": 17, "question": "你好",
            }})
        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 504)
        self.assertFalse(any(event in {"chunk", "done"} for event, _ in frames))
        self.model.responses = [["完整回复。"]]
        self.assertEqual(self.stream()[-1][1]["answer"], "完整回复。")

    def test_trace_context_config_is_forwarded_for_initial_and_resume_turns(self):
        trace_calls = []
        @contextmanager
        def trace(*args):
            trace_calls.append(args)
            yield {"configurable": {"thread_id": args[1]}, "metadata": {"trace_test": True}, "callbacks": []}
        with patch.object(assistant_router, "assistant_trace", trace):
            self.model.responses = [["你好。"]]
            self.assertEqual(self.stream()[-1][0], "done")
        self.assertEqual(trace_calls, [(REQUEST_ID, "candidate-17", 17, "CANDIDATE")])

    def test_plain_chat_streams_without_calling_any_tool(self):
        self.model.responses = [["你好，", "可以先说说你目前的求职目标。"]]

        frames = self.stream()

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(frames[-1][1]["intent"], "GENERAL_CHAT")
        self.assertEqual([data["text"] for event, data in frames if event == "chunk"],
                         ["你好，", "可以先说说你目前的求职目标。"])
        self.assertEqual(len(self.model.bound_tool_schemas), 1)
        self.assertTrue(all("account_id" not in schema for schema in self.model.bound_tool_schemas[0].values()))
        self.java.search_jobs.assert_not_awaited()
        self.java.get_resume_analyses.assert_not_awaited()

    def test_transition_text_is_discarded_when_the_model_calls_a_tool(self):
        self.java.search_jobs.return_value = [self.job(72)]
        self.model.responses = [
            ["我先核对一下，", {"tool": [{"name": "search_jobs", "args": {"query": "Java"}}]}],
            ["找到了一个真实岗位。"],
        ]

        frames = self.stream(question="找 Java 岗位")

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual([data["text"] for event, data in frames if event == "chunk"], ["找到了一个真实岗位。"])
        self.assertEqual(frames[-1][1]["cards"][0]["meta"]["missingSkills"], [])
        self.assertIsInstance(frames[-1][1]["cards"][0]["meta"]["missingSkills"], list)

    def test_profile_tool_returns_a_bounded_career_summary_from_the_trusted_account(self):
        self.java.get_profile_context.return_value = ProfileContext(
            online_resume={
                "jobIntentions": ["Java 后端"],
                "skillTags": ["Java", "Spring"],
                "workExperiences": [{
                    "company": "示例科技", "position": "后端工程师", "description": "负责订单服务。" * 300,
                    "phoneNumber": "13800000000",
                }],
                "projectExperiences": [], "educationExperiences": [],
            },
            latest_uploaded_resume={"id": 8, "filename": "candidate.pdf"},
            preset_skills=[{"id": "java-backend", "name": "Java 后端", "description": "Java 服务开发"}],
            completed_kb_ids=[2],
        )
        self.model.responses = [
            self.calls(("get_candidate_profile", {})),
            ["你的在线简历突出 Java 后端经验。"],
        ]

        frames = self.stream(question="总结一下我的求职资料")
        result_message = self.model.model_inputs[1][-1]
        profile_result = json.loads(result_message.content)

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(profile_result["latestUploadedResume"]["filename"], "candidate.pdf")
        self.assertTrue(profile_result["hasKnowledgeBase"])
        self.assertLessEqual(len(profile_result["onlineResume"]["workExperiences"][0]["description"]), 420)
        self.assertNotIn("phoneNumber", result_message.content)
        self.java.get_profile_context.assert_awaited_with(17, request_id=REQUEST_ID, timeout=ANY)
        saved = self.client.portal.call(app.state.candidate_graph.aget_state, self.thread_config())
        self.assertTrue(saved.values["has_online_resume"])
        self.assertNotIn("online_resume", saved.values)

    def test_job_detail_resolves_only_a_valid_previous_recommendation_index(self):
        job = self.job(62)
        self.java.search_jobs.return_value = [job]
        self.java.get_job.return_value = JobDetail(**job.model_dump(), hr_nickname="真实 HR")
        self.model.responses = [
            self.calls(("search_jobs", {"query": "Java"})), ["找到岗位。"],
            self.calls(("get_job_detail", {"recommended_index": 1})), ["岗位详情来自真实在招岗位。"],
        ]
        self.assertEqual(self.stream(question="找 Java 岗位")[-1][0], "done")

        frames = self.stream(question="查看第一个岗位的 JD")

        self.assertEqual(frames[-1][0], "done")
        self.java.get_job.assert_awaited_once_with(62, request_id=REQUEST_ID, timeout=ANY)
        self.assertIn('"hrNickname": "真实 HR"', self.model.model_inputs[-1][-1].content)

    def test_unknown_job_index_returns_clarification_without_java_access(self):
        self.model.responses = [
            self.calls(("get_job_detail", {"recommended_index": 1})),
            ["我没有可用的岗位序号，请告诉我岗位名称。"],
        ]

        frames = self.stream(question="查看第一个岗位的 JD")

        self.assertEqual(frames[-1][0], "done")
        self.assertTrue(frames[-1][1]["needClarification"])
        self.assertIn("序号", frames[-1][1]["clarifyQuestion"])
        self.java.get_job.assert_not_awaited()

    def test_composite_turn_calls_resume_kb_and_jobs_and_builds_only_real_cards(self):
        self.java.get_profile_context.return_value = ProfileContext(completed_kb_ids=[4])
        self.java.get_resume_analyses.return_value = [ResumeAnalysisSummary(
            resume_id=8, filename="cv.pdf", overall_score=78, suggestions=["补充项目结果"],
        )]
        self.java.search_jobs.return_value = [self.job(91)]
        self.vector_search.return_value = {"verified_sources": [
            VectorChunk(id=uuid4(), text="Spring 事务传播规则的知识库摘录。", metadata={
                "source_kb_id": 4, "source_name": "Java 资料", "source_filename": "spring.md",
            }),
        ], "status": "verified", "query": "Spring 事务传播", "retry_count": 0}
        self.model.responses = [
            self.calls(
                ("get_resume_analysis_report", {"limit": 3}),
                ("search_knowledge_base", {"query": "Spring 事务传播"}),
                ("search_jobs", {"query": "Java 后端", "city": "杭州"}),
            ),
            ["简历的项目结果可以再量化。知识库命中了事务传播资料，同时找到一个杭州岗位。"],
        ]

        frames = self.stream(question="结合简历和知识库，找杭州 Java 岗位并分析短板")
        done = frames[-1][1]

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(done["intent"], "JOB_SEARCH")
        self.assertEqual([card["type"] for card in done["cards"]], ["JOB_RECOMMENDATION", "KNOWLEDGE_SOURCES"])
        self.assertEqual(done["cards"][0]["meta"]["jobId"], 91)
        self.assertIsInstance(done["cards"][0]["meta"]["missingSkills"], list)
        self.assertEqual(done["cards"][0]["url"], "/jobs/91")
        self.assertEqual(done["cards"][1]["meta"]["sources"][0]["ref"], "S1")
        self.assertEqual(done["cards"][1]["meta"]["sources"][0]["chunkId"],
                         str(self.vector_search.return_value["verified_sources"][0].id))
        self.assertNotIn("虚构", str(done["cards"]))
        self.java.get_resume_analyses.assert_awaited_once_with(17, limit=3, request_id=REQUEST_ID, timeout=ANY)
        self.java.search_jobs.assert_awaited_once_with(
            q="Java 后端", city="杭州", employment_type=None, skill_tag=None,
            limit=10, candidate_account_id=17, exclude_communicated=False,
            request_id=REQUEST_ID, timeout=ANY,
        )
        saved = self.client.portal.call(app.state.candidate_graph.aget_state, self.thread_config())
        self.assertEqual(saved.values["history"][-1]["question"], "结合简历和知识库，找杭州 Java 岗位并分析短板")
        self.assertEqual(saved.values["turn_messages"], [])
        self.assertEqual(saved.values["used_tools"], [])
        self.assertEqual(saved.values["last_recommended_jobs"], [{"id": 91, "title": "Java 后端工程师"}])

    def test_parallel_knowledge_searches_rewrite_model_messages_and_source_cards(self):
        self.java.get_profile_context.return_value = ProfileContext(completed_kb_ids=[4])
        chunks = [VectorChunk(id=uuid4(), text=f"Verified evidence {index}", metadata={
            "source_kb_id": 4, "source_name": f"Source {index}",
        }) for index in range(2)]

        async def retrieve(_request, query, **_kwargs):
            index = {"Spring": 0, "Redis": 1}[query.query]
            return {"verified_sources": [chunks[index]], "status": "verified",
                    "query": query.query, "retry_count": 0}

        self.vector_search.side_effect = retrieve
        self.model.responses = [
            self.calls(("search_knowledge_base", {"query": "Spring"}),
                       ("search_knowledge_base", {"query": "Redis"})),
            ["Spring [S1], Redis [S2]."],
        ]

        frames = self.stream(question="比较 Spring 和 Redis，并引用知识库")

        self.assertEqual(frames[-1][0], "done")
        done = frames[-1][1]
        self.assertEqual(done["answer"], "Spring [S1], Redis [S2].")
        messages = [message for message in self.model.model_inputs[-1] if isinstance(message, ToolMessage)]
        self.assertEqual(len(messages), 2)
        results = [json.loads(message.content) for message in messages]
        for index, result in enumerate(results):
            self.assertEqual(result["sources"][0]["ref"], f"S{index + 1}")
            self.assertTrue(result["evidence"][0].startswith(f"[S{index + 1}]"))
        self.assertEqual([(source["chunkId"], source["ref"])
                          for source in done["cards"][0]["meta"]["sources"]],
                         [(str(chunk.id), f"S{index + 1}") for index, chunk in enumerate(chunks)])

    def test_zero_job_hits_can_trigger_one_model_selected_filter_relaxation(self):
        self.java.search_jobs.side_effect = [[], [self.job(31)]]
        self.model.responses = [
            self.calls(("search_jobs", {"query": "Java", "city": "杭州", "skill_tag": "Spring"})),
            self.calls(("search_jobs", {"query": "Java", "skill_tag": "Spring"})),
            ["放宽城市后找到一个岗位。"],
        ]

        frames = self.stream(question="找杭州 Java Spring 岗位")

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual([call.kwargs["city"] for call in self.java.search_jobs.await_args_list], ["杭州", None])
        self.assertEqual(frames[-1][1]["cards"][0]["meta"]["jobId"], 31)
        self.assertEqual(self.java.search_jobs.await_count, 2)

    def test_previous_recommendation_index_enters_interrupt_and_confirm_retry_is_idempotent(self):
        first_job = self.job(41)
        self.java.search_jobs.return_value = [first_job]
        self.java.get_job.return_value = JobDetail(**first_job.model_dump(), hr_nickname="HireU HR")
        self.java.get_profile_context.return_value = ProfileContext(
            latest_uploaded_resume={"id": 6, "filename": "latest.pdf"},
        )
        self.model.responses = [
            self.calls(("search_jobs", {"query": "Java"})),
            ["找到一个岗位。"],
        ]
        self.assertEqual(self.stream(question="找 Java 岗位")[-1][0], "done")

        self.model.responses = [self.calls(("prepare_mock_interview", {"recommended_index": 1}))]
        frames = self.stream(question="针对第 1 个岗位模拟面试")
        self.assertEqual(frames[-1][0], "interrupt")
        pending = frames[-1][1]
        self.assertEqual(pending["actionType"], "MOCK_INTERVIEW")
        self.assertEqual(pending["payload"]["targetJobId"], 41)
        self.assertEqual(pending["payload"]["resumeSource"], "FILE")
        self.java.create_mock_interview.assert_not_awaited()

        self.java.create_mock_interview.side_effect = [
            HTTPException(status_code=504),
            MockInterviewResult(session_id="s-41", skill_name="Java 后端", difficulty="mid",
                                total_questions=6, resume_label="latest.pdf"),
        ]
        first = self.resume("confirm", difficulty="senior", questionCount=9)
        self.assertEqual(first[-1][0], "error")
        retry = self.resume("confirm", difficulty=None, questionCount=None)
        self.assertEqual(retry[-1][0], "done")
        first_request, retry_request = [call.args[0] for call in self.java.create_mock_interview.await_args_list]
        self.assertEqual((first_request.difficulty, first_request.question_count), ("senior", 9))
        self.assertEqual((retry_request.difficulty, retry_request.question_count), ("senior", 9))
        self.assertEqual(first_request.request_id, retry_request.request_id)
        self.assertEqual(retry_request.resume_selection.file_id, 6)
        self.assertEqual(retry[-1][1]["cards"][0]["url"], "/interview/session/s-41")
        self.assertEqual(retry[-1][1]["cards"][0]["type"], "MOCK_INTERVIEW")

    def test_cancel_after_prepare_never_calls_java_write_endpoint(self):
        self.java.get_profile_context.return_value = ProfileContext(
            preset_skills=[{"id": "system-design", "name": "系统设计", "description": "架构"}],
        )
        self.model.responses = [self.calls(("prepare_mock_interview", {"skill_id": "system-design"}))]
        self.assertEqual(self.stream(question="帮我模拟系统设计面试")[-1][0], "interrupt")

        frames = self.resume("cancel")

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(frames[-1][1]["answer"], "已取消创建模拟面试。")
        self.assertEqual(frames[-1][1]["cards"], [])
        self.java.create_mock_interview.assert_not_awaited()

    def test_cancel_after_create_failure_routes_to_cancel_without_retrying_write(self):
        self.java.get_profile_context.return_value = ProfileContext(
            preset_skills=[{"id": "system-design", "name": "系统设计", "description": "架构"}],
        )
        self.model.responses = [self.calls(("prepare_mock_interview", {"skill_id": "system-design"}))]
        self.assertEqual(self.stream(thread_id="candidate-cancel-after-failure",
                                     question="帮我模拟系统设计面试")[-1][0], "interrupt")
        self.java.create_mock_interview.side_effect = HTTPException(status_code=504)

        failed = self.frames("resume", {
            "threadId": "candidate-cancel-after-failure", "accountId": 17, "decision": "confirm",
        })
        self.assertEqual(failed[-1][0], "error")
        self.assertEqual(self.java.create_mock_interview.await_count, 1)

        cancelled = self.frames("resume", {
            "threadId": "candidate-cancel-after-failure", "accountId": 17, "decision": "cancel",
        })

        self.assertEqual(cancelled[-1][0], "done")
        self.assertEqual(cancelled[-1][1]["answer"], "已取消创建模拟面试。")
        self.assertEqual(self.java.create_mock_interview.await_count, 1)

    def test_tool_error_followed_by_success_does_not_leave_stale_clarification(self):
        self.java.search_jobs.return_value = [self.job(73)]
        self.model.responses = [
            self.calls(("get_job_detail", {"recommended_index": 1})),
            self.calls(("search_jobs", {"query": "Java"})),
            ["检索成功，找到一个 Java 岗位。"],
        ]

        frames = self.stream(question="查看首个岗位并找 Java 岗位")

        self.assertEqual(frames[-1][0], "done")
        self.assertFalse(frames[-1][1]["needClarification"])
        self.assertIsNone(frames[-1][1]["clarifyQuestion"])

    def test_viewed_job_and_report_resume_ids_survive_graph_state_while_fake_ids_are_filtered(self):
        self.java.get_job.return_value = JobDetail(**self.job(42).model_dump(), hr_nickname="HR")
        self.java.get_resume_analyses.return_value = [ResumeAnalysisSummary(
            resume_id=88, filename="cv.pdf", overall_score=84, suggestions=["补充指标"],
        )]
        self.model.responses = [
            self.calls(("get_job_detail", {"job_id": 42}), ("get_resume_analysis_report", {"limit": 1})),
            ["参考 resume_id=88、岗位 job_id=42（/jobs/42），忽略伪造 job_id=999 与 resume_id=999。"],
        ]

        frames = self.stream(question="看看岗位 42 和我的简历报告")
        done = frames[-1][1]

        self.assertEqual(frames[-1][0], "done")
        self.assertIn("resume_id=88", done["answer"])
        self.assertIn("job_id=42", done["answer"])
        self.assertIn("/jobs/42", done["answer"])
        self.assertNotIn("999", done["answer"])
        saved = self.client.portal.call(app.state.candidate_graph.aget_state, self.thread_config())
        self.assertEqual(saved.values["viewed_job_ids"], [])
        self.assertEqual(saved.values["report_resume_ids"], [])

    def test_partial_tool_dependency_failure_preserves_model_degraded_answer(self):
        self.java.get_resume_analyses.return_value = [ResumeAnalysisSummary(
            resume_id=88, filename="cv.pdf", overall_score=78, suggestions=["补充项目量化成果"],
        )]
        self.java.search_jobs.side_effect = HTTPException(status_code=504)
        self.model.responses = [
            self.calls(("get_resume_analysis_report", {"limit": 1}), ("search_jobs", {"city": "杭州"})),
            ["你的简历得分 78 分，建议补充项目量化成果；杭州岗位搜索暂时超时，可稍后重试。"],
        ]

        frames = self.stream(question="看看简历短板并搜一下杭州岗位")
        done = frames[-1][1]

        self.assertEqual(frames[-1][0], "done")
        self.assertFalse(done["needClarification"])
        self.assertIn("78 分", done["answer"])
        self.assertIn("暂时超时", done["answer"])

    def test_model_stream_timeouts_map_to_sse_504(self):
        errors = [
            TimeoutError("generation timed out"),
            APITimeoutError(request=httpx.Request("POST", "https://model.example/v1/chat/completions")),
        ]
        for index, error in enumerate(errors):
            with self.subTest(error_type=type(error).__name__):
                self.model.responses = [error, error]
                with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
                    frames = self.stream(thread_id=f"candidate-timeout-{index}")
                self.assertEqual(frames[-1][0], "error")
                self.assertEqual(frames[-1][1]["code"], 504)

    def test_upstream_model_status_errors_map_to_sse_502(self):
        request = httpx.Request("POST", "https://model.example/v1/chat/completions")
        self.model.responses = [APIStatusError(
            "provider unavailable", response=httpx.Response(503, request=request), body={"error": "unavailable"},
        )] * 2

        with self.assertLogs("uvicorn.error.hireu", level="ERROR"):
            frames = self.stream(thread_id="candidate-upstream-error")

        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 502)

    def test_stream_exception_redacts_model_key_from_logs_and_checkpoint(self):
        self.model.responses = [RuntimeError(f"upstream rejected {self.model_api_key}")]

        with self.assertLogs("uvicorn.error.hireu", level="ERROR") as logs:
            frames = self.stream(thread_id="candidate-redacted-error")

        trace = "\n".join(logs.output)
        saved = self.client.portal.call(
            app.state.candidate_graph.aget_state, self.thread_config("candidate-redacted-error"),
        )
        self.assertEqual(frames[-1][0], "error")
        self.assertIn("[redacted]", trace)
        self.assertNotIn(self.model_api_key, trace)
        self.assertNotIn(self.model_api_key, repr(saved.values))

    def test_delete_assistant_thread_removes_its_checkpoint(self):
        self.assertEqual(self.stream(thread_id="candidate-delete-thread")[-1][0], "done")

        response = self.client.delete(BASE + "/threads/candidate-delete-thread")

        self.assertEqual(response.status_code, 204)
        self.assertIsNone(self.client.portal.call(
            self.saver.aget_tuple, self.thread_config("candidate-delete-thread"),
        ))

    def test_repeated_same_tool_arguments_force_answer_without_looping(self):
        self.java.search_jobs.return_value = [self.job(55)]
        self.model.responses = [
            self.calls(("search_jobs", {"query": "Java"})),
            self.calls(("search_jobs", {"query": "Java"})),
            ["我已经完成这次岗位搜索，可以查看真实搜索结果。"],
        ]

        frames = self.stream(question="找 Java 岗位")

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(self.java.search_jobs.await_count, 1)
        self.assertEqual(frames[-1][1]["cards"][0]["meta"]["jobId"], 55)

    def test_tool_step_limit_forces_a_tool_free_answer(self):
        self.java.get_job.return_value = JobDetail(**self.job(57).model_dump(), hr_nickname="HR")
        self.model.responses = [
            self.calls(("get_resume_analysis_report", {"limit": 1})),
            self.calls(("get_resume_analysis_report", {"limit": 2})),
            self.calls(("get_interview_history_review", {"limit": 1})),
            self.calls(("get_interview_history_review", {"limit": 2})),
            self.calls(("search_jobs", {"query": "Java"})),
            self.calls(("get_job_detail", {"job_id": 57})),
            ["已达到本轮工具查询上限，我根据已读取的资料作了总结。"],
        ]

        frames = self.stream(question="综合查看我的资料和 Java 岗位")

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(self.java.get_resume_analyses.await_count, 2)
        self.assertEqual(self.java.get_interview_reviews.await_count, 2)
        self.java.get_job.assert_not_awaited()
        self.assertIn("FINAL_ANSWER", [data.get("stage") for event, data in frames if event == "stage"])

    def test_tool_schema_hides_account_and_runtime_parameters(self):
        self.assertEqual(len(TOOLS), 7)
        for candidate_tool in TOOLS:
            fields = set(candidate_tool.tool_call_schema.model_fields)
            self.assertNotIn("account_id", fields)
            self.assertNotIn("runtime", fields)

    def test_checkpoint_is_scoped_to_account(self):
        self.model.responses = [["这是原账号的会话。"]]
        self.assertEqual(self.stream()[-1][0], "done")
        frames = self.stream(account_id=79)

        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 403)
        self.java.get_profile_context.assert_awaited_once()

    def test_legacy_checkpoint_without_new_channels_can_continue(self):
        config = self.thread_config("candidate-legacy")
        graph = app.state.candidate_graph
        self.client.portal.call(partial(graph.aupdate_state, config, {
            "account_id": 17,
            "question": "上一轮问题",
            "history": [{"question": "过去的问题", "answer": "过去的回答"}],
            "last_recommended_jobs": [{"id": 77, "title": "旧岗位"}],
        }, as_node="finalize"))
        before = self.client.portal.call(graph.aget_state, config)
        self.assertNotIn("tool_steps", before.values)
        self.model.responses = [["兼容旧会话成功。"]]

        frames = self.stream(thread_id="candidate-legacy", question="继续聊")

        self.assertEqual(frames[-1][0], "done")
        self.assertEqual(frames[-1][1]["answer"], "兼容旧会话成功。")
        self.assertEqual(self.model.model_inputs[0][-3].content, "过去的问题")

    def test_invalid_tool_call_retries_once_and_recovers_without_polluting_messages(self):
        self.java.search_jobs.return_value = [self.job(501, "Python 后端开发")]
        bad_chunk = AIMessageChunk(content="", tool_call_chunks=[{
            "name": "search_jobs",
            "args": '{"query": Python, "city": "上海"}',
            "id": "call-bad-1",
            "index": 0,
        }])
        self.model.responses = [
            [bad_chunk],
            [{"tool": [{"name": "search_jobs", "args": {"query": "Python", "city": "上海"}}]}],
            ["已为你找到上海的 Python 后端开发岗位。"],
        ]

        frames = self.stream(thread_id="candidate-invalid-retry", question="搜索上海Python工作")

        self.assertEqual(frames[-1][0], "done")
        self.assertIn("Python", frames[-1][1]["answer"])
        self.assertEqual([card["meta"]["jobId"] for card in frames[-1][1]["cards"]], [501])
        self.assertEqual(len(self.model.model_inputs), 3)
        retry_messages = self.model.model_inputs[1]
        self.assertFalse(any(isinstance(msg, AIMessage) and getattr(msg, "invalid_tool_calls", None)
                             for msg in retry_messages))
        self.assertIn("search_jobs", retry_messages[-1].content)
        final_messages = self.model.model_inputs[2]
        self.assertFalse(any("上次工具调用格式无效" in str(msg.content) for msg in final_messages))
        saved = self.client.portal.call(app.state.candidate_graph.aget_state,
                                        self.thread_config("candidate-invalid-retry")).values
        self.assertNotIn("上次工具调用格式无效", json.dumps(saved.get("history", []), ensure_ascii=False))

    def test_invalid_tool_call_raises_502_when_retry_also_fails(self):
        bad_chunk = AIMessageChunk(content="", tool_call_chunks=[{
            "name": "search_jobs",
            "args": '{"query": Python}',
            "id": "call-bad-2",
            "index": 0,
        }])
        self.model.responses = [[bad_chunk], [bad_chunk]]

        frames = self.stream(thread_id="candidate-invalid-twice", question="搜索上海Python工作")

        self.assertEqual(frames[-1][0], "error")
        self.assertEqual(frames[-1][1]["code"], 502)
        self.assertEqual(len(self.model.model_inputs), 2)

    def test_invalid_tool_call_skips_retry_when_remaining_budget_too_low(self):
        bad_chunk = AIMessageChunk(content="", tool_call_chunks=[{
            "name": "search_jobs",
            "args": '{"query": Python}',
            "id": "call-bad-3",
            "index": 0,
        }])
        self.model.responses = [[bad_chunk], ["不应触发的重试"]]
        request = SimpleNamespace(state=SimpleNamespace(request_id=REQUEST_ID), app=app)
        context = CandidateRunContext(request, TimedCall(timeoutMs=2500), self.java, monotonic() + 2.0)

        async def run():
            return await streaming._stream_model(
                self.model, [AIMessage(content="x")], lambda _event: None, context, bind_tools=True,
            )

        with self.assertRaises(HTTPException) as caught:
            asyncio.run(run())
        self.assertEqual(caught.exception.status_code, 502)
        self.assertEqual(len(self.model.model_inputs), 1)


class CandidateCitationCaptureTests(unittest.TestCase):
    @staticmethod
    def capture(results, *, kb_sources=None):
        tool_calls = [
            {"name": "search_knowledge_base", "args": {"query": f"query-{index}"},
             "id": f"call-{index}", "type": "tool_call"}
            for index in range(len(results))
        ]
        assistant = AIMessage(content="", tool_calls=tool_calls)
        tool_messages = [
            ToolMessage(content=json.dumps(result, ensure_ascii=False), tool_call_id=f"call-{index}")
            for index, result in enumerate(results)
        ]
        runtime = SimpleNamespace(context=SimpleNamespace(deadline_at=monotonic() + 120))
        update = candidate_results.capture_tool_results_node({
            "turn_messages": [assistant, *tool_messages],
            "kb_sources": kb_sources or [],
            "tool_observations": [],
        }, runtime)
        messages = update["turn_messages"].value
        rewritten = {message.tool_call_id: json.loads(message.content) for message in messages
                     if isinstance(message, ToolMessage)}
        observations = [json.loads(item["result"]) for item in update["tool_observations"]]
        return update, rewritten, observations

    @staticmethod
    def result(sources, evidence):
        return {"sources": sources, "evidence": evidence, "status": "verified", "query": "test"}

    def test_parallel_results_with_local_s1_get_distinct_shared_refs(self):
        update, rewritten, observations = self.capture([
            self.result([{"chunkId": "chunk-a", "ref": "S1"}], ["[S1] evidence A"]),
            self.result([{"chunkId": "chunk-b", "ref": "S1"}], ["[S1] evidence B"]),
        ])

        self.assertEqual([source["ref"] for source in update["kb_sources"]], ["S1", "S2"])
        self.assertEqual([rewritten[f"call-{index}"]["sources"][0]["ref"] for index in range(2)],
                         ["S1", "S2"])
        self.assertEqual([rewritten[f"call-{index}"]["evidence"][0] for index in range(2)],
                         ["[S1] evidence A", "[S2] evidence B"])
        self.assertEqual([item["evidence"][0] for item in observations], ["[S1] evidence A", "[S2] evidence B"])

    def test_duplicate_chunk_in_one_tool_message_is_deduplicated(self):
        update, rewritten, observations = self.capture([self.result([
            {"chunkId": "same-chunk", "ref": "S1"},
            {"chunkId": "same-chunk", "ref": "S2"},
        ], ["[S1] first evidence", "[S2] duplicate evidence"])])

        self.assertEqual(len(update["kb_sources"]), 1)
        result = rewritten["call-0"]
        self.assertEqual([(source["chunkId"], source["ref"]) for source in result["sources"]],
                         [("same-chunk", "S1")])
        self.assertEqual(result["evidence"], ["[S1] first evidence", "[S1] duplicate evidence"])
        self.assertEqual(observations[0]["sources"], result["sources"])
        self.assertEqual(observations[0]["evidence"], result["evidence"])

    def test_parallel_results_for_same_chunk_share_one_source_and_number(self):
        update, rewritten, observations = self.capture([
            self.result([{"chunkId": "same-chunk", "ref": "S1"}], ["[S1] first evidence"]),
            self.result([{"chunkId": "same-chunk", "ref": "S1"}], ["[S1] second evidence"]),
        ])

        self.assertEqual(update["kb_sources"], [{"chunkId": "same-chunk", "ref": "S1"}])
        for index in range(2):
            result = rewritten[f"call-{index}"]
            self.assertEqual(result["sources"], update["kb_sources"])
            self.assertEqual(observations[index]["sources"], result["sources"])
            self.assertTrue(result["evidence"][0].startswith("[S1]"))

    def test_existing_source_number_is_preserved_when_new_batch_reuses_it(self):
        existing = [
            {"chunkId": "first-existing", "ref": "S1"},
            {"chunkId": "second-existing", "ref": "S2"},
        ]
        update, rewritten, observations = self.capture([self.result([
            {"chunkId": "second-existing", "ref": "S1"},
            {"chunkId": "new-chunk", "ref": "S2"},
        ], ["[S1] existing evidence with [S2]", "[S2] new evidence with [S1]"])], kb_sources=existing)

        self.assertEqual(update["kb_sources"][:2], existing)
        self.assertEqual(update["kb_sources"][2]["ref"], "S3")
        self.assertEqual([source["ref"] for source in rewritten["call-0"]["sources"]], ["S2", "S3"])
        self.assertEqual(rewritten["call-0"]["evidence"],
                         ["[S2] existing evidence with [S3]", "[S3] new evidence with [S2]"])
        self.assertEqual(observations[0]["evidence"], rewritten["call-0"]["evidence"])

    def test_source_limit_drops_excluded_sources_and_their_evidence(self):
        existing = [
            {"chunkId": f"existing-{index}", "ref": f"S{index}"}
            for index in range(1, 12)
        ]
        update, rewritten, observations = self.capture([self.result([
            {"chunkId": "included-12", "ref": "S12"},
            {"chunkId": "excluded-13", "ref": "S13"},
        ], ["[S12] retained evidence", "[S13] evidence for excluded source"])], kb_sources=existing)

        self.assertEqual(len(update["kb_sources"]), 12)
        result = rewritten["call-0"]
        self.assertEqual([source["chunkId"] for source in result["sources"]], ["included-12"])
        self.assertEqual(result["sources"][0]["ref"], "S12")
        self.assertEqual(result["evidence"], ["[S12] retained evidence"])
        self.assertNotIn("S13", json.dumps(result, ensure_ascii=False))
        self.assertEqual(observations[0]["evidence"], result["evidence"])
        self.assertNotIn("excluded-13", json.dumps(observations[0], ensure_ascii=False))

    def test_full_source_limit_removes_evidence_even_if_old_ref_is_globally_valid(self):
        existing = [
            {"chunkId": f"existing-{index}", "ref": f"S{index}"}
            for index in range(1, 13)
        ]
        update, rewritten, observations = self.capture([self.result(
            [{"chunkId": "excluded-chunk", "ref": "S1"}],
            ["[S1] excluded evidence", "unattributed evidence", {"text": "unattributed object"}],
        )], kb_sources=existing)

        self.assertEqual(update["kb_sources"], existing)
        self.assertEqual(rewritten["call-0"]["sources"], [])
        self.assertEqual(rewritten["call-0"]["evidence"], [])
        self.assertEqual(observations[0]["sources"], [])
        self.assertEqual(observations[0]["evidence"], [])

    def test_evidence_cannot_refer_to_an_excluded_local_source_via_an_existing_number(self):
        existing = [
            {"chunkId": f"existing-{index}", "ref": f"S{index}"}
            for index in range(1, 13)
        ]
        _, rewritten, observations = self.capture([self.result([
            {"chunkId": "excluded-chunk", "ref": "S1"},
            {"chunkId": "existing-12", "ref": "S2"},
        ], ["[S1] excluded evidence", "[S2] retained evidence",
            "[S2] mentions excluded source [S1]"])], kb_sources=existing)

        self.assertEqual(rewritten["call-0"]["sources"], [existing[-1]])
        self.assertEqual(rewritten["call-0"]["evidence"], ["[S12] retained evidence"])
        self.assertEqual(observations[0]["evidence"], ["[S12] retained evidence"])


class CandidateJavaClientTests(unittest.IsolatedAsyncioTestCase):
    async def test_new_read_endpoints_use_account_path_limit_and_request_id(self):
        requests = []
        payloads = [
            [{"resumeId": 8, "filename": "cv.pdf", "overallScore": 79}],
            [{"sessionId": "review-1", "skillName": "Java", "lowScoreQuestions": []}],
        ]

        def respond(request):
            requests.append(request)
            return httpx.Response(200, json={"code": 200, "data": payloads.pop(0)})

        async with httpx.AsyncClient(transport=httpx.MockTransport(respond)) as http:
            client = JavaAssistantClient(http, "http://java-service:8080")
            resumes = await client.get_resume_analyses(17, limit=99, request_id=REQUEST_ID)
            reviews = await client.get_interview_reviews(17, limit=0, request_id=REQUEST_ID)

        self.assertEqual(resumes[0].resume_id, 8)
        self.assertEqual(reviews[0].session_id, "review-1")
        self.assertEqual([request.url.path for request in requests], [
            "/internal/v1/assistant-tools/candidates/17/resume-analyses",
            "/internal/v1/assistant-tools/candidates/17/interview-reviews",
        ])
        self.assertEqual([request.url.params["limit"] for request in requests], ["5", "1"])
        self.assertTrue(all(request.headers["x-request-id"] == REQUEST_ID for request in requests))


if __name__ == "__main__":
    unittest.main()
