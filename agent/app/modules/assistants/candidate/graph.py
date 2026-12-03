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
    Intent.JOB_SEARCH.value: nodes.job_search_node,
    Intent.MOCK_INTERVIEW.value: nodes.mock_interview_node,
}


def next_node(state: CandidateAgentState) -> str:
    return "CLARIFY" if state["need_clarification"] else state["intent"]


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
    graph.add_conditional_edges("intent_router", next_node, {name: name for name in TERMINALS})
    graph.add_edge("save_turn", END)
    return graph.compile(checkpointer=checkpointer)
