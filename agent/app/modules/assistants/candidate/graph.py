from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.graph.state import CompiledStateGraph

from app.modules.assistants.candidate import nodes
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.schemas import Intent

TERMINALS = {
    "CLARIFY": nodes.clarify_node,
    Intent.GENERAL_CHAT.value: nodes.general_chat_node,
    Intent.KNOWLEDGE_QA.value: nodes.knowledge_qa_node,
    "job_match": nodes.job_match_node,
    "create_interview": nodes.create_interview_node,
    "cancel": nodes.cancel_node,
}


def next_node(state: CandidateAgentState) -> str:
    if state["intent"] == Intent.MOCK_INTERVIEW and nodes.recommended_job(state)[0]:
        return Intent.MOCK_INTERVIEW.value
    return "CLARIFY" if state["need_clarification"] else state["intent"]


def after_search(state: CandidateAgentState) -> str:
    filters = sum(bool(state["slots"].get(key)) for key in nodes.JOB_FILTERS)
    return "relax_search" if not state["found_jobs"] and filters > 1 else "job_match"


def build_candidate_graph(checkpointer: BaseCheckpointSaver) -> CompiledStateGraph:
    graph = StateGraph(CandidateAgentState, context_schema=CandidateRunContext)
    graph.add_node("load_profile", nodes.load_profile_node)
    graph.add_node("intent_router", nodes.intent_router)
    graph.add_node("save_turn", nodes.save_turn_node)
    graph.add_edge(START, "load_profile")
    graph.add_edge("load_profile", "intent_router")
    for node_name, handler in TERMINALS.items():
        graph.add_node(node_name, handler)
        graph.add_edge(node_name, "save_turn")
    graph.add_node("JOB_SEARCH", nodes.job_search_node)
    graph.add_node("relax_search", nodes.relax_search_node)
    graph.add_node("MOCK_INTERVIEW", nodes.prepare_interview_node)
    graph.add_node("confirm_interview", nodes.confirm_interview_node)
    graph.add_conditional_edges("intent_router", next_node, ["CLARIFY", "GENERAL_CHAT", "KNOWLEDGE_QA", "JOB_SEARCH", "MOCK_INTERVIEW"])
    graph.add_conditional_edges("JOB_SEARCH", after_search, ["relax_search", "job_match"])
    graph.add_edge("relax_search", "job_match")
    graph.add_conditional_edges("MOCK_INTERVIEW", lambda state: "CLARIFY" if state["need_clarification"]
                                else "confirm_interview", ["CLARIFY", "confirm_interview"])
    graph.add_conditional_edges("confirm_interview", lambda state: "create_interview" if state["interview_draft"]
                                else "cancel", ["create_interview", "cancel"])
    graph.add_edge("save_turn", END)
    return graph.compile(checkpointer=checkpointer)
