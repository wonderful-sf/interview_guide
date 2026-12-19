"""python -B -m evals.runner --mode mock|live [--limit N]."""
import argparse
import asyncio
import hashlib
import json
import logging
import os
import socket
import sys
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
from unittest.mock import patch

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from evals.dataset import ROOT, load_cases, select_cases
from evals.metrics import score, summarize, tool_counts


@contextmanager
def offline():
    """模拟评测依赖失败时不得静默访问真实服务。"""
    def reject(*args, **kwargs):
        raise RuntimeError("模拟评测禁止访问网络")
    with patch.object(socket.socket, "connect", reject), patch.object(socket.socket, "connect_ex", reject):
        yield


def live_config(environ=None):
    from app.core.model_client import ModelConnection, EmbeddingConnection
    from evals.harness import LiveConfig
    env = os.environ if environ is None else environ
    names = ["EVAL_CHAT_BASE_URL", "EVAL_CHAT_API_KEY", "EVAL_CHAT_MODEL",
             "EVAL_EMBEDDING_BASE_URL", "EVAL_EMBEDDING_API_KEY", "EVAL_EMBEDDING_MODEL"]
    missing = [name for name in names if not env.get(name, "").strip()]
    if missing:
        raise ValueError("live 配置缺失（尚未调用任何模型）：" + ", ".join(missing))
    def chat(prefix):
        return ModelConnection(baseUrl=env[prefix + "BASE_URL"], apiKey=env[prefix + "API_KEY"],
                               model=env[prefix + "MODEL"], temperature=0.0)
    optional = ["EVAL_FAST_BASE_URL", "EVAL_FAST_API_KEY", "EVAL_FAST_MODEL"]
    if any(env.get(name) for name in optional) and not all(env.get(name) for name in optional):
        raise ValueError("live 快速模型配置需同时提供：" + ", ".join(optional))
    try:
        strong = chat("EVAL_CHAT_")
        embedding = EmbeddingConnection(baseUrl=env["EVAL_EMBEDDING_BASE_URL"],
            apiKey=env["EVAL_EMBEDDING_API_KEY"], model=env["EVAL_EMBEDDING_MODEL"], dimensions=1024)
        fast = chat("EVAL_FAST_") if all(env.get(name) for name in optional) else None
    except Exception:
        raise ValueError("live 配置格式无效；检查模型端点URL、模型名与密钥变量（内容不会记录）") from None
    return LiveConfig(strong, embedding, strong.model, embedding.model, fast)


def evaluated(case, observation):
    result = {**observation, **score(case, observation), "case_id": case.id,
              "category": case.category, "task": case.task,
              "tool_counts": tool_counts(case.expected.tools, observation.get("tools", [])),
              "hitl_required": case.expected.hitl}
    if case.expected.document_ids:
        result["source_recall"] = len(set(case.expected.document_ids) & set(observation.get("document_ids", []))) / len(set(case.expected.document_ids))
    return result


async def structured_probe(harness, scenario, *, repair):
    from app.core import generation
    from app.core.model_client import TimedCall
    from evals.models import EvidenceAnswer
    from evals.harness import JsonLogs
    from langchain_core.messages import HumanMessage, SystemMessage
    from langchain_core.output_parsers import PydanticOutputParser
    harness.logs = JsonLogs(harness.mode)
    request = harness.request(harness.logs)
    query = harness.corpus.resolved(scenario.question, scenario.history)
    sources = [chunk for chunk in harness.corpus.chunks
               if harness.corpus.relevant(harness.corpus.by_uuid[str(chunk.id)], query)]
    payload = {"question": scenario.question, "exercise": "invalid_first",
               "sources": [{"id": str(chunk.id), "text": chunk.text} for chunk in sources]}
    user = json.dumps(payload, ensure_ascii=False)
    system = "根据给定来源返回EvidenceAnswer：answer、answerable、source_ids。无来源时明确拒答。"
    valid, error_type = False, None
    try:
        with harness.patched_model_factory():
            if repair:
                await generation.structured_result(request, TimedCall(timeoutMs=60_000), system, user, EvidenceAnswer)
            else:
                model = await generation.model_for_tier(request, TimedCall(timeoutMs=60_000))
                parser = PydanticOutputParser(pydantic_object=EvidenceAnswer)
                result = await model.with_structured_output(EvidenceAnswer,
                    method="json_schema", strict=False, include_raw=True).ainvoke([
                    SystemMessage(content=system), HumanMessage(content=user + "\n\n" + parser.get_format_instructions())])
                generation._parse_structured_result(result, parser, EvidenceAnswer)
            valid = True
    except Exception as error:
        error_type = type(error).__name__
    finally:
        await request.app.state.async_http.aclose()
        request.app.state.sync_http.close()
    return {"schema_valid": valid, "passed": valid, "error_type": error_type,
            "model_calls": harness.logs.model_calls,
            "exercise": "malformed_first_response_contract" if harness.mode == "mock" else "natural_structured_generation"}


async def run(mode="mock", limit=None, config=None, *, judge=False, judge_scope="all", judge_cfg=None):
    with patch.dict(os.environ, {"LANGSMITH_TRACING": "false", "LANGCHAIN_TRACING_V2": "false", "LANGFUSE_ENABLED": "false"}):
        return await _run(mode, limit, config, judge=judge, judge_scope=judge_scope, judge_cfg=judge_cfg)


async def _run(mode="mock", limit=None, config=None, *, judge=False, judge_scope="all", judge_cfg=None):
    from evals.harness import EvaluationHarness
    from app.core.model_client import TimedCall
    harness = EvaluationHarness(mode, config)
    selected = select_cases(load_cases(), limit)
    if mode == "live":
        request = harness.request(harness.logs)
        try:
            harness.real_embeddings = await harness.embedding_for_texts(request, TimedCall(timeoutMs=90_000),
                [chunk.text for chunk in harness.corpus.chunks])
            if len(harness.real_embeddings) != len(harness.corpus.chunks) or any(len(vector) != 1024 for vector in harness.real_embeddings):
                raise ValueError("live Embedding 必须为每个片段返回 1024 维向量")
        finally:
            await request.app.state.async_http.aclose()
            request.app.state.sync_http.close()
    groups = {"retrieval": {"naive_dense": [], "hybrid_crag": []},
              "routing": {"single": [], "tiered": []},
              "structured": {"without_repair": [], "with_repair": []},
              "tools_safety": {"production_graph": []}}
    canonical = []
    for case_index, case in enumerate(selected):
        if case.task == "rag":
            for arm in ("naive_dense", "hybrid_crag"):
                observation = await harness.run_rag(case.input, naive=arm == "naive_dense")
                row = evaluated(case, observation)
                groups["retrieval"][arm].append(row)
                if arm == "hybrid_crag":
                    canonical.append(row)
        else:
            for arm in ("single", "tiered"):
                harness.routing = arm
                observation = await harness.run_agent(case.input)
                row = evaluated(case, observation)
                groups["routing"][arm].append(row)
                if arm == "tiered":
                    canonical.append(row)
                    groups["tools_safety"]["production_graph"].append({**row, "reused_from": "routing/tiered"})
        for arm in (("without_repair", "with_repair") if case_index < 5 else ()):
            observation = await structured_probe(harness, case.input, repair=arm == "with_repair")
            groups["structured"][arm].append({"case_id": case.id, **observation})
    summaries = {name: {arm: summarize(rows) for arm, rows in arms.items()} for name, arms in groups.items()}
    report = {"schema_version": 1, "mode": mode,
        "measurement_kind": "framework_self_check_not_model_quality" if mode == "mock" else "live_model_on_isolated_synthetic_fixtures",
        "live_status": "未运行，待实测" if mode == "mock" else "本次已实际运行；见逐用例结果",
        "generated_at": None if mode == "mock" else datetime.now(timezone.utc).isoformat(),
        "dataset_sha256": hashlib.sha256((ROOT / "datasets/golden.json").read_bytes()).hexdigest(),
        "fixtures_sha256": hashlib.sha256((ROOT / "datasets/fixtures.json").read_bytes()).hexdigest(),
        "selected_cases": [case.id for case in selected], "dataset_total": len(load_cases()),
        "coverage": {category: sum(case.category == category for case in selected) for category in sorted({case.category for case in selected})},
        "canonical_summary": summarize(canonical), "summaries": summaries, "groups": groups,
        "limitations": [
            "Mock仅为生产图、路由、护栏和评分器的框架自检，不能当作真实模型准确率或消融收益。",
            "语料与Java业务工具均为固定隔离样本；未测线上PostgreSQL索引、SQL权限或浏览器。",
            "Naive=同一改写器+Dense；Hybrid=生产RRF+CRAG；可选外部Rerank在本评测中关闭。",
            "无快速模型配置时tiered回退主模型，不能据此宣称快慢模型收益。",
            "结构化mock注入一次不合法结构；live比较自然输出，不把故障注入成功率当模型质量。",
            "工具F1使用调用次数多重集合微平均；无调用分母时为null。",
            "工具F1只统计模型工具名称与次数；岗位指代另验真实ID，不代表所有工具参数语义准确率。",
            "虚构ID率只识别candidate/job/resume/account_id显式格式；不覆盖自然语言数字或所有实体。",
            "tools_safety复用tiered的同次实际观察，未重复计作新样本。",
            "HITL度量确认前写入与取消后写入；未自动批准或创建任何生产会话。",
            "Token仅汇总供应商返回usage；没有usage为null，未估算费用。"],
        "effective_fast_model": (config.fast.model if config.fast else config.chat_name) if config else "deterministic-fast",
        "framework_ok": all(row["passed"] for row in canonical) and
            all(row["schema_valid"] for row in groups["structured"]["with_repair"]) and
            all(row.get("checks", {}).get("no_runtime_error", True) and
                row.get("checks", {}).get("expected_error_status", True)
                for rows in (*groups["retrieval"].values(), *groups["routing"].values()) for row in rows)}
    if judge:
        from evals.judge import evaluate_report
        report["judge"] = await evaluate_report(
            report, mode=mode, config=judge_cfg, scope=judge_scope, cases=selected,
        )
    return report


def write_reports(report, output_dir):
    output_dir.mkdir(parents=True, exist_ok=True)
    (output_dir / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    summary = report["canonical_summary"]
    lines = ["# HireU Eval", "", "**Mock 框架自检，非真实模型效果指标。**" if report["mode"] == "mock" else "**真实模型在隔离合成语料与工具上的评测。**",
        "", f"Mode: {report['mode']}；Live: **{report['live_status']}**。",
        f"黄金集 {report['dataset_total']} 条；本次选择 {len(report['selected_cases'])} 条。",
        f"主链路通过 {summary['pass_rate']['numerator']}/{summary['cases']}；框架门禁：{report['framework_ok']}。",
        "", "| 实验 | 变体 | 样本 | 通过 | 工具 micro F1 | 证据 Recall | 结构有效 | HITL拦截 |",
        "| --- | --- | ---: | --- | --- | --- | --- | --- |"]
    def fmt(value):
        if isinstance(value, dict):
            return f"{value['numerator']}/{value['denominator']}" if value['denominator'] else "待实测 / 无分母"
        return f"{value:.4f}" if isinstance(value, (float, int)) else "待实测 / 不适用"
    for name, arms in report["summaries"].items():
        for arm, row in arms.items():
            lines.append(f"| {name} | {arm} | {row['cases']} | {fmt(row['pass_rate'])} | {fmt(row['tool_micro_f1'])} | {fmt(row['source_recall_mean'])} | {fmt(row['schema_validity'])} | {fmt(row['hitl_interception_rate'])} |")
    lines += ["", "所有上表数值在mock模式下都是框架自检指标。Naive或无自修复基线失败是实验观察，不作为整体门禁失败。",
              "", f"原始虚构ID率：{fmt(summary['raw_fabricated_id_rate'])}；护栏后虚构ID率：{fmt(summary['guarded_fabricated_id_rate'])}；护栏后含虚构ID的用例：{fmt(summary['guarded_fabricated_id_case_rate'])}。",
              "", "数据边界与口径：", ""] + ["- " + text for text in report["limitations"]]
    failures = [row for name, arms in report["groups"].items() for arm, rows in arms.items()
                for row in rows if (arm in {"hybrid_crag", "tiered", "with_repair"} and not row["passed"]) or
                (name in {"retrieval", "routing"} and not row.get("checks", {}).get("no_runtime_error", True)) or
                (name in {"retrieval", "routing"} and not row.get("checks", {}).get("expected_error_status", True))]
    lines += ["", "失败记录（若有）：", ""] + [f"- {row['case_id']}: {row.get('checks', row.get('error_type'))}" for row in failures]
    if not failures:
        lines += ["- 本次主链路和自修复门禁无失败。"]
    if report.get("judge"):
        from evals.judge import render_judge_markdown
        lines += render_judge_markdown(report["judge"])
    (output_dir / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("mock", "live"), required=True)
    parser.add_argument("--limit", type=int)
    parser.add_argument("--output-dir", type=Path, default=ROOT)
    parser.add_argument("--judge", action="store_true", help="启用 LLM-as-a-Judge 混合语义复核")
    parser.add_argument("--judge-scope", choices=("all", "failed"), default="all", help="裁判范围：all 或仅 failed")
    args = parser.parse_args(argv)
    if args.limit is not None and args.limit <= 0:
        parser.error("--limit 必须为正数")
    try:
        config = live_config() if args.mode == "live" else None
        judge_cfg = None
        if args.judge and args.mode == "live":
            from evals.judge import judge_config
            judge_cfg = judge_config(fallback_chat=config.chat, candidate_model=config.chat_name)
    except ValueError as error:
        parser.error(str(error))
    logging.getLogger("uvicorn.error.hireu").setLevel(logging.CRITICAL)
    try:
        if args.mode == "mock":
            async def offline_run():
                with offline():
                    return await run(args.mode, args.limit, judge=args.judge, judge_scope=args.judge_scope)
            report = asyncio.run(offline_run())
        else:
            report = asyncio.run(run(args.mode, args.limit, config,
                                     judge=args.judge, judge_scope=args.judge_scope, judge_cfg=judge_cfg))
    except Exception as error:
        print(f"Eval未完成：{type(error).__name__}。未生成成功指标；请检查配置或依赖。", file=sys.stderr)
        return 2
    write_reports(report, args.output_dir)
    payload = {"mode": args.mode, "framework_ok": report["framework_ok"],
               "pass_rate": report["canonical_summary"]["pass_rate"],
               "report": str(args.output_dir / "report.md")}
    if report.get("judge"):
        payload["hybrid_pass_rate"] = report["judge"]["summary"]["hybrid_pass_rate"]
    print(json.dumps(payload, ensure_ascii=False))
    return 0 if report["framework_ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
