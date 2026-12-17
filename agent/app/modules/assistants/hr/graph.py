from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.graph.state import CompiledStateGraph

from app.modules.assistants.hr import conversation_flow, flow_support, nodes, search_flow
from app.modules.assistants.hr.state import HrAgentState, HrRunContext
from app.modules.assistants.schemas import HrIntent

TERMINALS = {
    "CLARIFY": nodes.clarify_node,
    HrIntent.GENERAL_CHAT.value: nodes.general_chat_node,
    "candidate_match": search_flow.candidate_match_node,
    "create_conversation": conversation_flow.create_conversation_node,
    "cancel": conversation_flow.cancel_node,
    "force_answer": flow_support.force_answer_node,
}


def next_node(state: HrAgentState) -> str:
    if state.get("force_answer"):
        return "force_answer"
    # 命中推荐序号时指代已经明确，不再追问。
    if state["intent"] == HrIntent.START_CONVERSATION.value and conversation_flow.ordinal_index(state["question"]) is not None:
        return state["intent"]
    return "CLARIFY" if state["need_clarification"] else state["intent"]


def after_search(state: HrAgentState) -> str:
    if state.get("force_answer"):
        return "force_answer"
    filters = sum(bool(state["slots"].get(key)) for key in search_flow.CANDIDATE_FILTERS)
    return "relax_search" if not state["found_candidates"] and filters > 1 else "candidate_match"


def after_prepare(state: HrAgentState) -> str:
    if state["need_clarification"]:
        return "CLARIFY"
    # 已沟通过的候选人直接给出会话卡片，不再弹确认卡。
    return "confirm_conversation" if state["conversation_draft"] else "save_turn"


def build_hr_graph(checkpointer: BaseCheckpointSaver) -> CompiledStateGraph:
    graph = StateGraph(HrAgentState, context_schema=HrRunContext)
    graph.add_node("load_hr_context", nodes.load_hr_context_node)
    graph.add_node("intent_router", nodes.intent_router)
    graph.add_node("save_turn", nodes.save_turn_node)
    graph.add_edge(START, "load_hr_context")
    graph.add_edge("load_hr_context", "intent_router")
    for node_name, handler in TERMINALS.items():
        graph.add_node(node_name, handler)
        graph.add_edge(node_name, "save_turn")
    graph.add_node("CANDIDATE_SEARCH", search_flow.candidate_search_node)
    graph.add_node("relax_search", search_flow.relax_search_node)
    graph.add_node("START_CONVERSATION", conversation_flow.prepare_conversation_node)
    graph.add_node("confirm_conversation", conversation_flow.confirm_conversation_node)
    graph.add_conditional_edges("intent_router", next_node,
                                ["CLARIFY", "GENERAL_CHAT", "CANDIDATE_SEARCH", "START_CONVERSATION", "force_answer"])
    graph.add_conditional_edges("CANDIDATE_SEARCH", after_search, ["relax_search", "candidate_match", "force_answer"])
    graph.add_conditional_edges("relax_search", lambda state: "force_answer" if state.get("force_answer") else "candidate_match",
                                ["force_answer", "candidate_match"])
    graph.add_conditional_edges("START_CONVERSATION", after_prepare,
                                ["CLARIFY", "confirm_conversation", "save_turn"])
    graph.add_conditional_edges("confirm_conversation",
                                lambda state: "create_conversation" if state["conversation_draft"] else "cancel",
                                ["create_conversation", "cancel"])
    graph.add_edge("save_turn", END)
    return graph.compile(checkpointer=checkpointer)
