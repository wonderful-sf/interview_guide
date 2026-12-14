import unittest
from collections import deque

from langchain_core.messages import AIMessage, AIMessageChunk
from langgraph.checkpoint.memory import MemorySaver
from langgraph.types import Command

from app.modules.interview.interviewer_graph import build_interviewer_graph, adaptive_config
from app.modules.interview.interviewer_graph import Outline, ReportSummary, TurnReview


class Runnable:
    def __init__(self, model, schema): self.model, self.schema = model, schema
    async def ainvoke(self, _messages):
        value = self.model.structured.popleft()
        assert isinstance(value, self.schema)
        return value


class Model:
    def __init__(self, structured, questions=None):
        self.structured = deque(structured)
        self.questions = deque(questions or [])
    def with_structured_output(self, schema): return Runnable(self, schema)
    async def ainvoke(self, _messages): return AIMessage(content=self.questions.popleft())
    async def astream(self, _messages):
        value = self.questions.popleft()
        yield AIMessageChunk(content=value)


def review(depth="solid", followup="继续说明故障边界", hint="给出具体案例"):
    return TurnReview(score=82, depth=depth, feedback="回答具体", hint=hint, followup=followup,
                      strengths=["条理清晰"], gaps=["缺少边界"], recommendation="补充线上案例")


class InterviewerGraphTests(unittest.IsolatedAsyncioTestCase):
    def model(self, reviews, question_count=20):
        structured = [Outline(topics=["架构", "并发", "排障"]), *reviews,
                      ReportSummary(overallFeedback="整体良好", strengths=["有条理"],
                                    improvements=["补充边界"], weakTopics=["排障"], reviewAdvice=["复习并发"])]
        return Model(structured, [f"请说明考点{index}" for index in range(question_count)])

    async def test_plans_three_to_five_topics_and_interrupts_for_refresh(self):
        saver = MemorySaver()
        graph = build_interviewer_graph(saver)
        config = adaptive_config("session-a")
        config["configurable"]["model"] = self.model([])
        async for _ in graph.astream({"session_id": "session-a", "account_id": 4,
                "resume_text": "Java经历", "job_description": "后端工程师"}, config, stream_mode="updates"):
            pass
        snapshot = await graph.aget_state(config)
        self.assertEqual(snapshot.values["topics"], ["架构", "并发", "排障"])
        self.assertTrue(any(task.interrupts for task in snapshot.tasks))
        # 同一 thread_id 可以跨图实例读取已保存的中断状态。
        restored = await build_interviewer_graph(saver).aget_state(config)
        self.assertEqual(restored.values["question"], snapshot.values["question"])

    async def test_shallow_answer_gets_one_hint_then_advances(self):
        graph = build_interviewer_graph(MemorySaver()); config = adaptive_config("hint-case")
        config["configurable"]["model"] = self.model([review("shallow"), review("shallow")])
        async for _ in graph.astream({"session_id":"hint-case", "account_id":7, "resume_text":"", "job_description":"岗位"}, config, stream_mode="updates"):
            pass
        async for _ in graph.astream(Command(resume={"answer":"浅显回答", "turnId":"turn-hint-0001", "finish":False}), config, stream_mode="updates"):
            pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["question_kind"], "hint")
        self.assertEqual(state["followup_count"], 1)
        async for _ in graph.astream(Command(resume={"answer":"仍然较浅", "turnId":"turn-hint-0002", "finish":False}), config, stream_mode="updates"):
            pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["topic_index"], 1)
        self.assertEqual(state["followup_count"], 0)

    async def test_followups_capped_at_two_and_report_uses_recorded_turns(self):
        graph = build_interviewer_graph(MemorySaver()); config = adaptive_config("follow-case")
        config["configurable"]["model"] = self.model([review(), review()])
        async for _ in graph.astream({"session_id":"follow-case", "account_id":8, "resume_text":"", "job_description":"岗位"}, config, stream_mode="updates"):
            pass
        for index in range(2):
            async for _ in graph.astream(Command(resume={"answer":f"回答{index}", "turnId":f"turn-follow-{index:02d}", "finish":False}), config, stream_mode="updates"):
                pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["followup_count"], 2)
        self.assertEqual(state["adaptive_turn"], 2)
        self.assertEqual(state["last_turn_id"], "turn-follow-01")
        # End early through native interrupt; generation reuses the same graph/checkpoint.
        async for _ in graph.astream(Command(resume={"finish":True, "turnId":"turn-finish-0001"}), config, stream_mode="updates"):
            pass
        state = (await graph.aget_state(config)).values
        self.assertEqual(state["status"], "COMPLETED")
        self.assertEqual(state["report"]["totalQuestions"], 2)
        self.assertEqual(state["report"]["categoryScores"][2]["score"], 0)


if __name__ == "__main__":
    unittest.main()

