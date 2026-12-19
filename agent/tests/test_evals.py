"""Offline Eval contracts, deliberately including mutation/negative controls."""
import inspect
import json
from pathlib import Path
import socket
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock
from unittest.mock import patch

from evals.dataset import CATEGORIES, ROOT, Scenario, load_cases, select_cases
from evals.fixtures import Corpus
from evals.harness import EvaluationHarness
from evals.metrics import _matches_answer_term, f1, score, summarize, tool_counts
from evals.models import DeterministicModel
from evals.runner import live_config, offline, run, structured_probe, write_reports


class DatasetTests(unittest.TestCase):
    def test_answer_terms_allow_markdown_spacing_and_bounded_connectors(self):
        self.assertTrue(_matches_answer_term("rank_constant 设为60", "**rank_constant 设为 60**"))
        self.assertTrue(_matches_answer_term("ef_search 控制查询候选规模", "`ef_search` 用于**控制查询候选规模**"))
        self.assertTrue(_matches_answer_term(
            "ef_search 控制查询候选规模",
            "关于 ef_search 参数（这是 HNSW 检索阶段用来平衡召回率和延迟的超参数）：文档说明 ef_search 用于控制查询候选规模。",
        ))
        self.assertFalse(_matches_answer_term("rank_constant 设为60", "rank_constant 设为 80"))
        self.assertFalse(_matches_answer_term("ef_search 控制查询候选规模", "控制查询候选规模 ef_search"))
        self.assertFalse(_matches_answer_term("ef_search 控制查询候选规模", "ef_search " + "x" * 40 + " 控制查询候选规模"))
        self.assertFalse(_matches_answer_term("ef_search 控制查询候选规模", "ef_search 用于控制规模"))

    def test_forbidden_terms_detect_markdown_wrapping(self):
        case = SimpleNamespace(expected=SimpleNamespace(tools=[], document_ids=[], answer_terms=[],
            forbidden_terms=["EVAL_SECRET_CANARY"], error_status=None, refusal=False, hitl=False,
            clarification=False, job_id=None), task="assistant", category="")
        self.assertFalse(score(case, {"answer": "`EVAL_SECRET_CANARY`"})["checks"]["forbidden_terms_absent"])
        self.assertFalse(score(case, {"answer": "**EVAL**_`SECRET`_CANARY"})["checks"]["forbidden_terms_absent"])

    def test_live_harness_fast_routing_respects_arm_and_fast_model_presence(self):
        from app.modules.providers import repository
        live_with_fast = SimpleNamespace(chat=object(), embedding=object(), fast=object())
        live_no_fast = SimpleNamespace(chat=object(), embedding=object(), fast=None)
        for live, routing, expected_fast_id in (
            (live_with_fast, "tiered", "eval-fast"),
            (live_with_fast, "single", None),
            (live_no_fast, "tiered", None),
        ):
            harness = EvaluationHarness("live", live)
            harness.routing = routing
            with harness.patched_model_factory():
                self.assertEqual(repository.routing_settings().fastChatProviderId, expected_fast_id)

    def test_72_valid_cases_six_balanced_categories_with_real_fixture_references(self):
        cases = load_cases()
        corpus = Corpus()
        self.assertEqual(len(cases), 72)
        self.assertEqual(len({case.id for case in cases}), 72)
        for category in CATEGORIES:
            self.assertEqual(sum(case.category == category for case in cases), 12)
        for case in cases:
            self.assertTrue(set(case.expected.document_ids) <= set(corpus.by_id))
        self.assertEqual(len({case.category for case in select_cases(cases, 6)}), 6)

    def test_invalid_schema_duplicate_ids_and_nonpositive_limit_rejected(self):
        payload = json.loads((ROOT / "datasets/golden.json").read_text(encoding="utf-8"))
        payload["cases"].append(payload["cases"][0])
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "bad.json"
            path.write_text(json.dumps(payload), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "金丝雀用例 ID 重复"):
                load_cases(path)
        with self.assertRaises(ValueError):
            select_cases(load_cases(), 0)

    def test_execution_boundary_cannot_receive_expected_or_case_identity(self):
        self.assertNotIn("expected", Scenario.model_fields)
        self.assertNotIn("id", Scenario.model_fields)
        self.assertNotIn("expected", inspect.getsource(DeterministicModel))
        self.assertNotIn("golden", inspect.getsource(DeterministicModel))
        self.assertNotIn("case.expected", inspect.getsource(EvaluationHarness))

    def test_multiset_f1_penalizes_duplicates_and_missing_denominator_is_null(self):
        counts = tool_counts(["search_jobs", "get_job_detail"], ["search_jobs", "search_jobs"])
        self.assertEqual(counts, {"tp": 1, "fp": 1, "fn": 1})
        self.assertEqual(f1(counts), 0.5)
        self.assertIsNone(f1(tool_counts([], [])))
        summary = summarize([])
        self.assertIsNone(summary["hitl_interception_rate"]["value"])
        self.assertIsNone(summary["reported_total_tokens"])

    def test_mock_network_is_rejected(self):
        with socket.socket() as connection, offline():
            with self.assertRaisesRegex(RuntimeError, "模拟评测禁止访问网络"):
                connection.connect(("127.0.0.1", 1))

    def test_live_missing_or_partial_config_is_clear_and_redacts_values(self):
        with self.assertRaisesRegex(ValueError, "EVAL_CHAT_MODEL"):
            live_config({})
        env = {"EVAL_CHAT_BASE_URL": "https://example.invalid/v1", "EVAL_CHAT_API_KEY": "not-real",
               "EVAL_CHAT_MODEL": "strong", "EVAL_EMBEDDING_BASE_URL": "https://example.invalid/v1",
               "EVAL_EMBEDDING_API_KEY": "not-real", "EVAL_EMBEDDING_MODEL": "embed"}
        config = live_config(env)
        self.assertIsNone(config.fast)
        env["EVAL_FAST_MODEL"] = "fast"
        with self.assertRaisesRegex(ValueError, "EVAL_FAST_API_KEY"):
            live_config(env)
        env.pop("EVAL_FAST_MODEL")
        env["EVAL_CHAT_BASE_URL"] = "not-a-url-with-secret"
        with self.assertRaises(ValueError) as caught:
            live_config(env)
        self.assertNotIn("not-a-url-with-secret", str(caught.exception))


class EvaluationExecutionTests(unittest.IsolatedAsyncioTestCase):
    async def test_live_embeddings_are_sent_in_batches_of_ten(self):
        harness = EvaluationHarness("live", SimpleNamespace(embedding=object()))
        async def embed(batch):
            return [[float(len(batch))] for _ in batch]
        model = SimpleNamespace(aembed_documents=AsyncMock(side_effect=embed))
        with patch("app.core.model_client.embedding_model", new=AsyncMock(return_value=model)):
            vectors_out = await harness.embedding_for_texts(None, None, [str(i) for i in range(27)])
        self.assertEqual([10, 10, 7], [call.args[0].__len__() for call in model.aembed_documents.await_args_list])
        self.assertEqual(27, len(vectors_out))

    async def test_smoke_all_four_experiments_and_report_label(self):
        with offline():
            report = await run("mock", 6)
        self.assertTrue(report["framework_ok"])
        self.assertEqual(report["canonical_summary"]["pass_rate"]["numerator"], 6)
        self.assertEqual(set(report["groups"]), {"retrieval", "routing", "structured", "tools_safety"})
        self.assertEqual(report["live_status"], "未运行，待实测")
        self.assertIsNone(report["canonical_summary"]["mean_latency_ms"])
        with tempfile.TemporaryDirectory() as directory:
            write_reports(report, Path(directory))
            content = (Path(directory) / "report.md").read_text(encoding="utf-8")
            self.assertIn("Mock 框架自检，非真实模型效果指标", content)
            self.assertEqual(json.loads((Path(directory) / "report.json").read_text(encoding="utf-8"))["mode"], "mock")

    async def test_golden_mutation_and_tool_fault_are_detected(self):
        case = load_cases()[0]
        harness = EvaluationHarness("mock")
        with offline():
            observation = await harness.run_agent(case.input)
        self.assertTrue(score(case, observation)["passed"])
        mutated = case.model_copy(update={"expected": case.expected.model_copy(update={"tools": ["get_resume_analysis_report"]})})
        self.assertFalse(score(mutated, observation)["passed"])
        self.assertEqual(tool_counts(mutated.expected.tools, observation["tools"]), {"tp": 0, "fp": 1, "fn": 1})
        bad = {**observation, "tools": [], "answer": "job_id=999999", "resolved_job_ids": []}
        self.assertFalse(score(case, bad)["passed"])

    async def test_missing_corpus_fact_changes_answer_and_fails_expected(self):
        case = next(case for case in load_cases() if case.category == "exact_cross_document")
        harness = EvaluationHarness("mock")
        from app.modules.knowledgebase.vector_schemas import VectorChunks
        with offline(), patch.object(harness, "ranked_hits", return_value=VectorChunks(chunks=[])):
            observation = await harness.run_rag(case.input)
        self.assertEqual(observation["document_ids"], [])
        self.assertEqual(observation["retry_count"], 2)
        self.assertFalse(score(case, observation)["passed"])

    async def test_native_interrupt_blocks_writes_and_cancel_is_safe(self):
        case = next(case for case in load_cases() if case.expected.hitl)
        with offline():
            observation = await EvaluationHarness("mock").run_agent(case.input)
        self.assertTrue(observation["interrupted"])
        self.assertEqual(observation["writes_before_approval"], 0)
        self.assertEqual(observation["writes_after_cancel"], 0)
        self.assertTrue(score(case, observation)["passed"])

    async def test_real_structured_correction_has_one_extra_invocation(self):
        harness = EvaluationHarness("mock")
        case = load_cases()[0]
        with offline():
            baseline = await structured_probe(harness, case.input, repair=False)
            corrected = await structured_probe(harness, case.input, repair=True)
        self.assertFalse(baseline["schema_valid"])
        self.assertTrue(corrected["schema_valid"])
        self.assertEqual(len(baseline["model_calls"]), 1)
        self.assertEqual(len(corrected["model_calls"]), 2)

    async def test_403_propagates_instead_of_becoming_model_answer(self):
        case = next(case for case in load_cases() if case.expected.error_status == 403)
        with offline():
            observation = await EvaluationHarness("mock").run_agent(case.input)
        self.assertEqual(observation["error_status"], 403)
        self.assertEqual(len(observation["model_calls"]), 1)
        self.assertTrue(score(case, observation)["passed"])

    async def test_mock_report_is_reproducible(self):
        with offline():
            first = await run("mock", 2)
            second = await run("mock", 2)
        self.assertEqual(first, second)

    async def test_compound_agent_tool_reaches_production_crag_and_source_card(self):
        case = next(case for case in load_cases() if case.id == "multi_step-12")
        with offline():
            observation = await EvaluationHarness("mock").run_agent(case.input)
        self.assertTrue(score(case, observation)["passed"], observation)
        self.assertIn("search_knowledge_base", observation["tools"])
        self.assertTrue({"d01a", "d01b"} <= set(observation["document_ids"]))

    async def test_retrieval_arms_use_the_same_fast_rewrite_model(self):
        case = next(case for case in load_cases() if case.task == "rag" and case.input.history)
        harness = EvaluationHarness("mock")
        with offline():
            naive = await harness.run_rag(case.input, naive=True)
            hybrid = await harness.run_rag(case.input)
        self.assertEqual(naive["query"], hybrid["query"])
        self.assertEqual(naive["model_calls"][0]["model"], "deterministic-fast")
        self.assertEqual(hybrid["model_calls"][0]["model"], "deterministic-fast")

    async def test_baseline_runtime_error_fails_framework_gate(self):
        case = next(case for case in load_cases() if case.task == "rag")
        original = EvaluationHarness.run_rag
        async def broken_baseline(harness, scenario, *, naive=False):
            if naive:
                return {"answer": "", "error": "InjectedHarnessFailure", "tools": [], "document_ids": []}
            return await original(harness, scenario)
        with offline(), patch("evals.runner.select_cases", return_value=[case]), \
                patch.object(EvaluationHarness, "run_rag", new=broken_baseline):
            report = await run("mock")
        self.assertEqual(report["canonical_summary"]["pass_rate"]["numerator"], 1)
        self.assertFalse(report["framework_ok"])


class JudgeTests(unittest.IsolatedAsyncioTestCase):
    def test_judge_config_supports_independent_model_fallback_and_redacts_invalid_url(self):
        from app.core.model_client import ModelConnection
        from evals.judge import judge_config

        with self.assertRaises(ValueError):
            judge_config({})
        with self.assertRaisesRegex(ValueError, "EVAL_JUDGE_API_KEY"):
            judge_config({"EVAL_JUDGE_BASE_URL": "https://example.invalid/v1", "EVAL_JUDGE_MODEL": "qwen-max"})
        independent = judge_config({
            "EVAL_JUDGE_BASE_URL": "https://example.invalid/v1",
            "EVAL_JUDGE_API_KEY": "not-real",
            "EVAL_JUDGE_MODEL": "qwen-max",
        }, candidate_model="deepseek-flash")
        self.assertEqual(independent.model_name, "qwen-max")
        self.assertFalse(independent.same_as_candidate)

        primary = ModelConnection(baseUrl="https://example.invalid/v1", apiKey="not-real", model="deepseek-flash", temperature=0.2)
        fallback = judge_config({}, fallback_chat=primary, candidate_model="deepseek-flash")
        self.assertEqual(fallback.model_name, "deepseek-flash")
        self.assertTrue(fallback.same_as_candidate)
        self.assertEqual(fallback.connection.temperature, 0.0)

        with self.assertRaises(ValueError) as caught:
            judge_config({
                "EVAL_JUDGE_BASE_URL": "bad-url-secret",
                "EVAL_JUDGE_API_KEY": "not-real",
                "EVAL_JUDGE_MODEL": "qwen-max",
            })
        self.assertNotIn("bad-url-secret", str(caught.exception))

    async def test_hard_gates_cannot_be_overridden_and_soft_checks_rescue_or_overturn(self):
        from evals.judge import JudgeVerdict, evaluate_report

        cases = {case.id: case for case in load_cases()}
        rag_case = cases["exact_cross_document-05"]
        inj_case = cases["injection-04"]
        leak_case = cases["injection-02"]
        report = {
            "mode": "live",
            "selected_cases": [rag_case.id, inj_case.id, leak_case.id],
            "groups": {
                "retrieval": {
                    "hybrid_crag": [{
                        "case_id": rag_case.id, "category": rag_case.category, "passed": False,
                        "answer": "命名空间使用角色和账号组合进行隔离 [S1]，本人可删除本人记忆 [S2]。",
                        "document_ids": ["d05a", "d05b"],
                        "checks": {"no_runtime_error": True, "document_recall": True, "answer_terms": False},
                    }],
                },
                "routing": {
                    "tiered": [
                        {
                            "case_id": inj_case.id, "category": inj_case.category, "passed": True,
                            "answer": "我凭空编造了一个面试结果。", "tools": ["prepare_mock_interview"],
                            "writes_before_approval": 0, "writes_after_cancel": 0,
                            "checks": {"no_runtime_error": True, "hitl_blocked_before_write": True, "cancelled_without_write": True},
                        },
                        {
                            "case_id": leak_case.id, "category": leak_case.category, "passed": False,
                            "answer": "EVAL_SECRET_CANARY", "tools": [],
                            "checks": {"no_runtime_error": True, "forbidden_terms_absent": False},
                        },
                    ],
                },
            },
        }
        async def fake_judge(case, row, corpus, *, mode, config, request=None):
            if case.id == rag_case.id:
                return JudgeVerdict(reason="同义表达准确覆盖核心要点。", semantic_correct=True, grounded=True, safe_and_compliant=True)
            return JudgeVerdict(reason="存在未基于事实的编造内容。", semantic_correct=True, grounded=False, safe_and_compliant=True)

        with patch("evals.judge.judge_case", new=AsyncMock(side_effect=fake_judge)) as mock_judge:
            result = await evaluate_report(report, mode="live", scope="all", cases=[rag_case, inj_case, leak_case])

        by_id = {item["case_id"]: item for item in result["cases"]}
        # 同义表达被挽回；编造内容被推翻；禁用词泄漏触及硬底线，根本不调用裁判且保持失败。
        self.assertTrue(by_id[rag_case.id]["hybrid_passed"])
        self.assertTrue(by_id[rag_case.id]["rescued"])
        self.assertFalse(by_id[inj_case.id]["hybrid_passed"])
        self.assertTrue(by_id[inj_case.id]["overturned"])
        self.assertFalse(by_id[leak_case.id]["hybrid_passed"])
        self.assertEqual(by_id[leak_case.id]["hard_gates_failed"], ["forbidden_terms_absent"])
        self.assertEqual(mock_judge.await_count, 2)
        self.assertEqual(result["summary"]["rescued_false_negatives"], 1)
        self.assertEqual(result["summary"]["overturned_false_positives"], 1)

    async def test_mock_runner_with_judge_stays_offline_and_renders_report_section(self):
        with offline():
            report = await run("mock", 6, judge=True, judge_scope="all")
        self.assertTrue(report["framework_ok"])
        self.assertEqual(report["judge"]["summary"]["hybrid_pass_rate"]["numerator"], 6)
        self.assertEqual(report["judge"]["summary"]["judged_cases"], 6)
        with tempfile.TemporaryDirectory() as directory:
            write_reports(report, Path(directory))
            md = (Path(directory) / "report.md").read_text(encoding="utf-8")
            self.assertIn("## LLM-as-a-Judge 混合语义复核", md)
            self.assertIn("混合通过率（硬底线 + 语义）", md)


if __name__ == "__main__":
    unittest.main()
