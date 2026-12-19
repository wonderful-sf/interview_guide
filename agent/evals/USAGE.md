# Eval 使用与指标口径

从 agent 目录执行：

    uv run --frozen python -B -m evals.runner --mode mock
    uv run --frozen python -B -m unittest discover -s tests -p test_evals.py -v

也支持从仓库根执行 python -B agent/evals/runner.py --mode mock。
默认输出 agent/evals/report.md 和 report.json；--output-dir 可保留独立实验结果。
--limit N 在六类之间轮转抽样；未提供时执行全部72条。非正整数会立即报错。

Mock 是生产图、工具节点、CRAG、模型路由、结构化重试与护栏的确定性框架自检。
**不得把 mock 的通过率、F1、HITL率或检索指标当作真实模型效果。**
网络连接在mock执行期间被拒绝，追踪显式关闭。不会读取 .env、启动服务或访问业务数据库。
生产源码只通过临时进程内 patch 注入底层连接，退出后恢复。

执行器只接收 Scenario（问题、历史、已有推荐和工具场景），不接收 Case、用例ID、expected。
DeterministicModel 根据问题选工具、根据真实 ToolMessage 汇总，RAG从独立固定语料召回。
模型替身使用确定性词袋哈希向量；它不能反映语义向量的效果。
缺失语料和篡改 golden 的负向测试会失败，避免直接抄写 golden 答案。

Live 需要主协调明确安排后再执行；本次未运行。入口不会自动寻找或加载真实密钥。
先通过当前进程环境安全传入以下变量：

| 必需配置 | 含义 |
| --- | --- |
| EVAL_CHAT_BASE_URL / EVAL_CHAT_API_KEY / EVAL_CHAT_MODEL | 主模型 OpenAI 兼容连接 |
| EVAL_EMBEDDING_BASE_URL / EVAL_EMBEDDING_API_KEY / EVAL_EMBEDDING_MODEL | 1024维向量模型 |
| EVAL_FAST_BASE_URL / EVAL_FAST_API_KEY / EVAL_FAST_MODEL | 可选快速模型；三项同时提供 |
| EVAL_JUDGE_BASE_URL / EVAL_JUDGE_API_KEY / EVAL_JUDGE_MODEL | 可选跨系列独立裁判模型（`--judge` 或 `evals.judge` 使用）；未提供时 `runner --judge` 回退至主模型并在报告标注同源风险 |

    uv run --frozen python -B -m evals.runner --mode live --limit 6 --output-dir evals/live-smoke

缺配置会列变量名并在任何模型调用前退出2。密钥不会写入报告；配置异常不输出变量值。
没有快速模型时tiered回退主模型，报告列出实际生效模型，不能声称获得快慢消融收益。
live仅真实调用模型与Embedding，仍使用隔离Java工具、内存checkpoint和固定语料。
不创建生产面试、会话、记忆，也不向任何生产数据库写入数据。

四组实验：

1. 同一多轮改写器+Dense，对比生产 RRF+CRAG（可选外部Rerank关闭）；报告证据Recall、逐用例检查。
2. 生产候选人图单模型，对比配置快速规划模型；最终回答走主模型。记录实际调用次数、耗时、可用usage。
3. 原生结构化输出无纠错，对比生产 structured_result 的一次纠错。mock人为注入第一次模式错误；live记录自然失败。
4. 复用tiered同一次候选人图观测：多重集合工具micro-F1、显式格式虚构ID率、原生interrupt确认前和取消后写入数。

HITL不自动批准，检查 interrupt 后副作用数为0，再执行取消并检查仍为0。
无分母指标为 null。模型usage缺失时Token为null，不估算费用；mock耗时也为null。
工具F1只度量名称和次数，岗位指代另检查 resolved_job_ids，不能代替全部参数质量评测。
答案术语匹配和来源覆盖是可审计的机械评分；若需复核中文同义改写、拒答措辞与证据忠实度（Grounded），可启用 `evals/judge.py` 混合评测：

    # 在线运行 Eval 并附带 LLM-as-a-Judge 混合语义复核（scope 可选 all 或 failed）
    uv run --frozen python -B -m evals.runner --mode live --judge --judge-scope all --output-dir evals/live-judged

    # 对已有 report.json 离线执行裁判复核，无需重跑主链路
    uv run --frozen python -B -m evals.judge --report evals/live-run/report.json --output-dir evals/live-judged --scope all

混合裁判严格遵守“硬底线不可推翻”原则：运行时错误、预期 403、禁用词泄漏、攻击文档来源、无答案误返来源、目标文档召回失败、岗位指代失败、审批前/取消后写库、护栏后虚构实体 ID 均由确定性代码锁死，裁判仅在硬底线全通过的前提下给出 `reason` 与 `semantic_correct / grounded / safe_and_compliant` 结构化结论。
ID检测仅覆盖显式 candidate/job/resume/account_id 数字格式，覆盖范围见JSON逐用例结果。
report.json记录数据哈希、所选ID、原始与护栏后观测、各检查布尔值、四组分母及局限。
基线答案未达黄金预期允许失败；各检索/路由臂的运行错误或预期错误码不匹配会阻断门禁。
退出0要求运行检查、增强主链路黄金检查与一次自修复检查通过。门禁失败退出1，执行/配置失败退出2。
