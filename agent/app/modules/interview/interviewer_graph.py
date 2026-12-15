from pathlib import Path
from asyncio import get_running_loop
from typing import Literal, TypedDict

from langchain_core.messages import HumanMessage, SystemMessage
from langgraph.graph import END, START, StateGraph
from langgraph.types import interrupt
from langgraph.config import get_stream_writer
from pydantic import BaseModel, Field

from app.core.generation import DATA_INSTRUCTION, structured_result
from app.core.model_client import TimedCall

PROMPTS = {name: (Path(__file__).with_name("prompts") / f"interviewer-{name}.st").read_text(encoding="utf-8")
           for name in ("outline", "question", "evaluate", "report")}


class Outline(BaseModel):
    topics: list[str] = Field(min_length=3, max_length=5)


class TurnReview(BaseModel):
    score: int = Field(ge=0, le=100)
    depth: Literal["shallow", "solid"]
    feedback: str
    hint: str = ""
    followup: str = ""
    strengths: list[str] = Field(default_factory=list)
    gaps: list[str] = Field(default_factory=list)
    recommendation: str = ""


class ReportSummary(BaseModel):
    overallFeedback: str
    strengths: list[str]
    improvements: list[str]
    weakTopics: list[str]
    reviewAdvice: list[str]


class InterviewState(TypedDict, total=False):
    session_id: str
    account_id: int
    resume_text: str
    job_description: str
    topics: list[str]
    topic_index: int
    focus: str
    followup_count: int
    question_kind: str
    question: str
    answer: str
    history: list[dict]
    feedback: dict
    status: str
    report: dict
    finish: bool
    last_turn_id: str
    adaptive_turn: int
    pending_turn_id: str


def _remaining_options(config) -> TimedCall:
    deadline = config.get("configurable", {}).get("deadline_at")
    remaining = 60.0 if deadline is None else max(0.001, deadline - get_running_loop().time())
    return TimedCall(timeoutMs=max(1, int(remaining * 1000)))


def _messages(name, state, extra=""):
    system = PROMPTS[name]
    return [SystemMessage(content=system + "\n" + DATA_INSTRUCTION), HumanMessage(content=(
        f"岗位：{state.get('job_description', '')}\n简历：{state.get('resume_text', '')[:12000]}\n"
        f"当前考点：{state.get('focus', '')}\n历史：{state.get('history', [])}\n{extra}"
    ))]


def build_interviewer_graph(checkpointer):
    async def plan_outline(state, config):
        model = config["configurable"]["model"]
        result = await structured_result(None, _remaining_options(config),
            PROMPTS["outline"], _messages("outline", state)[1].content, Outline,
            model_override=model)
        return {"topics": result.topics, "topic_index": 0, "focus": result.topics[0],
                "followup_count": 0, "history": [], "status": "WAITING", "question_kind": "main"}

    async def ask_question(state, config):
        text = ""
        writer = get_stream_writer()
        async for chunk in config["configurable"]["model"].astream(_messages("question", state)):
            if chunk.text:
                text += chunk.text
                writer({"type": "chunk", "text": chunk.text})
        if not text.strip():
            raise ValueError("面试问题为空")
        return {"question": text.strip(), "question_kind": "main", "focus": state.get("focus", ""),
                "adaptive_turn": state.get("adaptive_turn", 0)}

    def await_answer(state):
        response = interrupt({"type": "question", "question": state["question"],
                              "topic": state["focus"], "topicIndex": state["topic_index"]})
        if isinstance(response, dict) and response.get("finish"):
            return {"finish": True, "last_turn_id": response["turnId"]}
        return {"answer": response["answer"], "pending_turn_id": response["turnId"], "finish": False}

    async def evaluate_turn(state, config):
        model = config["configurable"]["model"]
        result = await structured_result(None, _remaining_options(config),
            PROMPTS["evaluate"], _messages("evaluate", state,
            f"本轮问题：{state['question']}\n候选人回答：{state['answer']}")[1].content, TurnReview, model_override=model)
        review = result.model_dump()
        history = [*state.get("history", []), {"topic": state["focus"], "question": state["question"],
                    "answer": state["answer"], "kind": state.get("question_kind", "main"), **review}]
        return {"feedback": review, "history": history, "last_turn_id": state["pending_turn_id"],
                "adaptive_turn": len(history)}

    def give_hint(state):
        return {"question": state["feedback"]["hint"] or "请补充具体实现、设计取舍和边界条件。",
                "followup_count": state.get("followup_count", 0) + 1, "question_kind": "hint",
                "focus": state.get("focus", ""), "adaptive_turn": state.get("adaptive_turn", 0)}

    def deep_followup(state):
        return {"question": state["feedback"]["followup"],
                "followup_count": state.get("followup_count", 0) + 1, "question_kind": "followup",
                "focus": state.get("focus", ""), "adaptive_turn": state.get("adaptive_turn", 0)}

    def advance(state):
        index = state.get("topic_index", 0) + 1
        return {"topic_index": index, "focus": state["topics"][index], "followup_count": 0}

    async def generate_report(state, config):
        summary = await structured_result(None, _remaining_options(config),
            PROMPTS["report"], _messages("report", state)[1].content, ReportSummary,
            model_override=config["configurable"]["model"])
        history = state.get("history", [])
        categories = []
        for topic in state.get("topics", []):
            turns = [turn for turn in history if turn["topic"] == topic]
            categories.append({"category": topic, "score": round(sum(t["score"] for t in turns) / len(turns)) if turns else 0,
                               "questionCount": len(turns)})
        report = {**summary.model_dump(), "sessionId": state["session_id"], "totalQuestions": len(history),
                  "overallScore": round(sum(c["score"] for c in categories) / len(categories)) if categories else 0,
                  "categoryScores": categories,
                  "questionDetails": [{"questionIndex": i, "question": t["question"], "category": t["topic"],
                                       "userAnswer": t["answer"], "score": t["score"], "feedback": t["feedback"]}
                                      for i, t in enumerate(history)],
                  "referenceAnswers": [{"questionIndex": i, "question": t["question"],
                                        "referenceAnswer": t.get("recommendation", ""), "keyPoints": t.get("gaps", [])}
                                       for i, t in enumerate(history)]}
        return {"report": report, "status": "COMPLETED"}

    def route(state):
        review = state["feedback"]
        count = state.get("followup_count", 0)
        if review["depth"] == "shallow" and count == 0:
            return "give_hint"
        if review["depth"] == "solid" and review.get("followup") and count < 2:
            return "deep_followup"
        return "advance" if state.get("topic_index", 0) + 1 < len(state.get("topics", [])) else "generate_report"

    graph = StateGraph(InterviewState)
    for name, node in [("plan_outline", plan_outline), ("ask_question", ask_question), ("await_answer", await_answer),
                       ("evaluate_turn", evaluate_turn), ("give_hint", give_hint), ("deep_followup", deep_followup),
                       ("advance", advance), ("generate_report", generate_report)]:
        graph.add_node(name, node)
    graph.add_edge(START, "plan_outline")
    graph.add_edge("plan_outline", "ask_question")
    graph.add_edge("ask_question", "await_answer")
    graph.add_conditional_edges("await_answer", lambda s: "generate_report" if s.get("finish") else "evaluate_turn")
    graph.add_conditional_edges("evaluate_turn", route)
    graph.add_edge("give_hint", "await_answer")
    graph.add_edge("deep_followup", "await_answer")
    graph.add_edge("advance", "ask_question")
    graph.add_edge("generate_report", END)
    return graph.compile(checkpointer=checkpointer)


def adaptive_config(session_id):
    return {"configurable": {"thread_id": f"adaptive-interview-{session_id}"}, "recursion_limit": 100}

