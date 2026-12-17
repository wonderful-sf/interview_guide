"""负责模拟面试的人工确认、创建与取消流程。"""
from __future__ import annotations
from langgraph.runtime import Runtime
from langgraph.types import interrupt
from app.core.model_client import chat_model
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext, remaining_seconds
from app.modules.assistants.schemas import MockInterviewRequest
def confirm_interview_node(state: CandidateAgentState) -> CandidateAgentState:
    draft = state["interview_draft"]
    choice = interrupt({
        "actionType": "MOCK_INTERVIEW",
        "title": "确认创建模拟面试",
        "summary": f"{draft['direction']} · {draft['questionCount']} 题 · {draft['resumeLabel'] or '无简历'}",
        "payload": {key: value for key, value in draft.items()
                    if key not in {"requestId", "resumeSelection", "useResume"}},
    })
    if choice["decision"] == "cancel":
        return {"interview_draft": None}
    merged = {**draft}
    if choice.get("difficulty") is not None:
        merged["difficulty"] = choice["difficulty"]
    if choice.get("questionCount") is not None:
        merged["questionCount"] = choice["questionCount"]
    return {"interview_draft": merged}


async def create_interview_node(
    state: CandidateAgentState, runtime: Runtime[CandidateRunContext],
) -> CandidateAgentState:
    draft = state["interview_draft"]
    runtime.stream_writer({
        "event": "stage", "stage": "CREATING_INTERVIEW", "message": "正在生成面试题目并创建会话…",
    })
    request = MockInterviewRequest(
        account_id=state["account_id"], skill_id=draft.get("skillId"),
        target_job_id=draft.get("targetJobId"), jd_text=draft.get("jdText"),
        difficulty=draft["difficulty"], question_count=draft["questionCount"],
        use_resume=draft.get("useResume", True), request_id=draft["requestId"],
        resume_selection=draft.get("resumeSelection"),
    )
    created = await runtime.context.java_client.create_mock_interview(
        request, request_id=runtime.context.request.state.request_id,
        timeout=remaining_seconds(runtime.context),
    )
    answer = f"模拟面试已创建，共 {created.total_questions} 题。"
    runtime.stream_writer({"event": "chunk", "text": answer})
    return {
        "answer": answer,
        "created_interview": {**created.model_dump(by_alias=True), "resumeSource": draft["resumeSource"]},
        "interview_draft": None,
    }


async def cancel_node(
    _state: CandidateAgentState, runtime: Runtime[CandidateRunContext],
) -> CandidateAgentState:
    runtime.stream_writer({"event": "stage", "stage": "CANCELLED"})
    runtime.stream_writer({"event": "chunk", "text": "已取消创建模拟面试。"})
    return {"answer": "已取消创建模拟面试。", "interview_draft": None, "created_interview": None}
