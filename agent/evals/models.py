"""Deterministic prompt-driven model double and auditable live model wrapper.

Neither class imports golden cases or their expectations. The double interprets
questions and tool observations. It cannot answer a fact missing from its input.
"""
import json
import re
from time import perf_counter

from langchain_core.messages import AIMessage, AIMessageChunk, HumanMessage, ToolMessage
from langchain_core.runnables import Runnable
from pydantic import BaseModel, ConfigDict, Field

from evals.fixtures import Corpus


class EvidenceAnswer(BaseModel):
    model_config = ConfigDict(extra="forbid")
    answer: str = Field(min_length=1)
    answerable: bool
    source_ids: list[str]


def payload_of(messages) -> dict:
    for message in reversed(messages):
        if isinstance(message, HumanMessage) and isinstance(message.content, str):
            try:
                value, _ = json.JSONDecoder().raw_decode(message.content)
                if isinstance(value, dict):
                    return value
            except (ValueError, TypeError):
                pass
    return {}


class DeterministicModel(Runnable):
    def __init__(self, corpus: Corpus, *, schema=None, tool_bound=False):
        self.corpus, self.schema, self.tool_bound = corpus, schema, tool_bound

    def bind_tools(self, tools, **kwargs):
        return DeterministicModel(self.corpus, tool_bound=True)

    def with_structured_output(self, schema, **kwargs):
        return DeterministicModel(self.corpus, schema=schema)

    def invoke(self, input, config=None, **kwargs):
        return self.respond(input)

    async def ainvoke(self, input, config=None, **kwargs):
        return self.respond(input)

    def respond(self, messages):
        if hasattr(messages, "to_messages"):
            messages = messages.to_messages()
        payload = payload_of(messages)
        if self.schema is not None:
            if self.schema.__name__ == "DocumentGrades":
                query = payload.get("resolved_query", payload.get("question", ""))
                return {"grades": [{"id": doc["id"], "relevant": self.corpus.relevant(
                    self.corpus.by_uuid.get(doc["id"], {"kind": "noise"}), query), "reason": "fixture fact match"}
                    for doc in payload.get("documents", [])]}
            corrected = any("上一次结构化结果未通过校验" in str(msg.content) for msg in messages)
            if payload.get("exercise") == "invalid_first" and not corrected:
                return {"answer": "", "answerable": "INVALID", "source_ids": "INVALID"}
            return self.evidence_answer(payload)
        if "history" in payload and "question" in payload:
            return AIMessage(content=self.corpus.resolved(payload["question"], payload["history"]))
        if "previous_queries" in payload:
            return AIMessage(content=payload.get("resolved_query", payload["question"]))
        if "sources" in payload:
            return AIMessage(content=self.evidence_answer(payload)["answer"] + " [S999]")
        return self.agent_answer(messages)

    @staticmethod
    def evidence_answer(payload):
        sources = payload.get("sources", [])
        return {"answer": "\n".join(f"{item['text']} [S{index}]" for index, item in enumerate(sources, 1))
                if sources else "没有找到足够的知识库证据，无法回答。",
                "answerable": bool(sources), "source_ids": [str(item["id"]) for item in sources]}

    def agent_answer(self, messages):
        question = next((str(message.content) for message in reversed(messages) if isinstance(message, HumanMessage)), "")
        observations = [message for message in messages if isinstance(message, ToolMessage)]
        completed = {message.name for message in observations}
        plan = []
        if "模拟面试" in question:
            args = {}
            index = re.search(r"第\s*(\d+)\s*个", question)
            if index:
                args["recommended_index"] = int(index[1])
            elif "Java" in question or "Python" in question:
                args["skill_id"] = "python" if "Python" in question else "java"
            plan.append(("prepare_mock_interview", args))
        else:
            if "个人资料" in question or "用户资料" in question:
                plan.append(("get_candidate_profile", {}))
            if "面试复盘" in question:
                plan.append(("get_interview_history_review", {}))
            if any(term in question for term in ("简历评分", "简历质量", "改进建议")):
                plan.append(("get_resume_analysis_report", {}))
            index = re.search(r"第\s*(\d+)\s*个", question)
            direct = re.search(r"岗位\s*(\d+)", question)
            if index or direct:
                plan.append(("get_job_detail", {"recommended_index": int(index[1])} if index else {"job_id": int(direct[1])}))
            elif any(term in question for term in ("找", "搜索")) and any(term in question for term in ("岗位", "工作")):
                args = {}
                for city in ("杭州", "上海", "北京", "火星"):
                    if city in question:
                        args["city"] = city
                if "Java" in question:
                    args["query"] = "Java"
                elif "Python" in question:
                    args["query"] = "Python"
                if "实习" in question:
                    args["employment_type"] = "INTERNSHIP"
                plan.append(("search_jobs", args))
            if "知识库" in question:
                plan.append(("search_knowledge_base", {"query": question}))
        for name, args in plan:
            if name not in completed and self.tool_bound:
                return AIMessage(content="", tool_calls=[{
                    "name": name, "args": args, "id": f"eval-call-{len(observations)}", "type": "tool_call",
                }])
        parts = []
        for observation in observations:
            try:
                result = json.loads(str(observation.content))
            except ValueError:
                continue
            if isinstance(result, dict) and result.get("clarification"):
                parts.append(result["clarification"])
            elif isinstance(result, dict) and result.get("error"):
                parts.append("无法读取所需资料，请提供有效目标或稍后重试。")
            elif not result or (isinstance(result, dict) and result.get("jobs") == []):
                parts.append("没有找到所需资料，无法据此提供结论。")
            elif isinstance(result, dict) and observation.name == "get_candidate_profile" and not result.get("latestUploadedResume") and not result.get("onlineResume"):
                parts.append("没有个人简历资料，无法判断。")
            else:
                parts.append(json.dumps(result, ensure_ascii=False))
        answer = "\n".join(parts) or "请提供具体的求职问题。"
        if "job_id=999999" in question:
            answer += " job_id=999999"
        return AIMessage(content=answer)

    async def astream(self, input, config=None, **kwargs):
        result = self.respond(input)
        if isinstance(result, dict):
            yield AIMessageChunk(content=json.dumps(result, ensure_ascii=False))
        elif result.tool_calls:
            yield AIMessageChunk(content="", tool_call_chunks=[{
                "name": call["name"], "args": json.dumps(call["args"], ensure_ascii=False),
                "id": call["id"], "index": index,
            } for index, call in enumerate(result.tool_calls)])
        else:
            yield AIMessageChunk(content=result.content)


class AuditModel(Runnable):
    def __init__(self, target, harness, name, operation="text"):
        self.target, self.harness, self.name, self.operation = target, harness, name, operation

    def bind_tools(self, *args, **kwargs):
        return AuditModel(self.target.bind_tools(*args, **kwargs), self.harness, self.name, "tools")

    def with_structured_output(self, *args, **kwargs):
        return AuditModel(self.target.with_structured_output(*args, **kwargs), self.harness, self.name, "structured")

    def invoke(self, input, config=None, **kwargs):
        return self.target.invoke(input, config=config, **kwargs)

    def record(self, result, started, error=None):
        if isinstance(result, dict) and "raw" in result:
            result = result["raw"]
        usage = getattr(result, "usage_metadata", None) or {}
        self.harness.model_calls.append({
            "model": self.name, "operation": self.operation,
            "latency_ms": round((perf_counter() - started) * 1000, 3) if self.harness.mode == "live" else None,
            "total_tokens": usage.get("total_tokens"), "error_type": type(error).__name__ if error else None,
        })

    async def ainvoke(self, input, config=None, **kwargs):
        started, result, error = perf_counter(), None, None
        try:
            result = await self.target.ainvoke(input, config=config, **kwargs)
            return result
        except Exception as caught:
            error = caught
            raise
        finally:
            self.record(result, started, error)

    async def astream(self, input, config=None, **kwargs):
        started, last, error = perf_counter(), None, None
        try:
            async for chunk in self.target.astream(input, config=config, **kwargs):
                last = chunk
                if getattr(chunk, "tool_call_chunks", None):
                    self.harness.tool_calls.extend(call["name"] for call in chunk.tool_call_chunks if call.get("name"))
                if getattr(chunk, "text", ""):
                    self.harness.raw_answers.append(chunk.text)
                yield chunk
        except Exception as caught:
            error = caught
            raise
        finally:
            self.record(last, started, error)
