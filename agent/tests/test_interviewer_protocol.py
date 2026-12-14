import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from langgraph.checkpoint.memory import MemorySaver

from app.modules.interview import interviewer_router as router
from app.modules.interview.interviewer_graph import build_interviewer_graph
from test_interviewer_agent import Model, Outline, ReportSummary, review


class InterviewerProtocolTests(unittest.IsolatedAsyncioTestCase):
    async def test_create_resume_duplicate_and_owner_have_explicit_checkpoint_envelopes(self):
        graph = build_interviewer_graph(MemorySaver())
        request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(interviewer_graph=graph)))
        model = Model([Outline(topics=["Java", "MySQL", "Redis"]), review()], ["How does a transaction work?"])
        async def frames(payload, creating=False):
            with patch.object(router, "chat_model", new=AsyncMock(return_value=model)):
                return [(part.split("\n", 1)[0][7:], json.loads(part.split("data: ", 1)[1]))
                        async for part in router._run(request, payload, creating)]
        first = await frames(router.CreateInterview(sessionId="protocol-test", accountId=7, timeoutMs=5000), True)
        self.assertEqual("done", first[-1][0])
        state = first[-1][1]
        self.assertEqual("protocol-test", state["sessionId"])
        self.assertTrue(state["waitingForAnswer"])
        self.assertEqual(0, state["turn"])
        first_question = next(data for name, data in first if name == "question")
        self.assertEqual("Java", first_question["topic"])
        self.assertEqual(0, first_question["turn"])
        turn = router.TurnRequest(sessionId="protocol-test", accountId=7, timeoutMs=5000,
                                  expectedTurn=0, turnId="protocol-turn-1", answer="A concrete answer")
        result = await frames(turn)
        self.assertEqual("done", result[-1][0])
        self.assertEqual(1, result[-1][1]["turn"])
        next_question = next(data for name, data in result if name == "question")
        self.assertEqual("Java", next_question["topic"])
        self.assertEqual(1, next_question["turn"])
        self.assertEqual("protocol-turn-1", result[-1][1]["lastTurnId"])
        duplicate = await frames(turn)
        self.assertEqual(result[-1], duplicate[-1])
        wrong_owner = await frames(turn.model_copy(update={"accountId": 8}))
        self.assertEqual("error", wrong_owner[-1][0])
        self.assertEqual(404, wrong_owner[-1][1]["status"])
        self.assertFalse(any(name == "done" for name, _ in wrong_owner))
