from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.graph.state import CompiledStateGraph
from langgraph.prebuilt import ToolNode

from app.modules.assistants.candidate import interview_flow, nodes, results
from app.modules.assistants.candidate.state import CandidateAgentState, CandidateRunContext
from app.modules.assistants.candidate.tools import TOOLS, handle_tool_error


def build_candidate_graph(checkpointer: BaseCheckpointSaver) -> CompiledStateGraph:
    graph = StateGraph(CandidateAgentState, context_schema=CandidateRunContext)
    graph.add_node("load_profile", nodes.load_profile_node)
    graph.add_node("agent_node", nodes.agent_node)
    graph.add_node("tool_node", ToolNode(TOOLS, messages_key="turn_messages", handle_tool_errors=handle_tool_error))
    graph.add_node("capture_tool_results", results.capture_tool_results_node)
    graph.add_node("force_answer_node", nodes.force_answer_node)
    graph.add_node("confirm_interview", interview_flow.confirm_interview_node)
    graph.add_node("create_interview", interview_flow.create_interview_node)
    graph.add_node("cancel", interview_flow.cancel_node)
    graph.add_node("finalize", nodes.finalize_node)

    graph.add_edge(START, "load_profile")
    graph.add_edge("load_profile", "agent_node")
    graph.add_conditional_edges("agent_node", nodes.after_agent, {
        "tool_node": "tool_node",
        "force_answer_node": "force_answer_node",
        "finalize": "finalize",
    })
    graph.add_edge("tool_node", "capture_tool_results")
    graph.add_conditional_edges("capture_tool_results", nodes.after_tools, {
        "confirm_interview": "confirm_interview",
        "agent_node": "agent_node",
        "force_answer_node": "force_answer_node",
    })
    graph.add_edge("force_answer_node", "finalize")
    graph.add_conditional_edges("confirm_interview", lambda state: (
        "create_interview" if state.get("interview_draft") else "cancel"
    ), {"create_interview": "create_interview", "cancel": "cancel"})
    graph.add_edge("create_interview", "finalize")
    graph.add_edge("cancel", "finalize")
    graph.add_edge("finalize", END)
    return graph.compile(checkpointer=checkpointer)
