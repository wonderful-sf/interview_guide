<div align="center">

# HireU · 多角色 AI Agent 招聘与模拟面试平台

基于 **Java (Spring Boot 4)** 业务中台与 **Python (FastAPI + LangGraph)** AI 编排引擎的双服务解耦平台，覆盖求职者 / HR / 管理员三角色工作台、有界多工具 ReAct 助手、原生 HITL 审批、混合检索 CRAG 知识库、动态追问面试官与 72 项自动化 Eval 评测闭环。

[![Java](https://img.shields.io/badge/Java-25-orange?logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.9-6DB33F?logo=springboot)](https://spring.io/projects/spring-boot)
[![Python](https://img.shields.io/badge/Python-3.13+-3776AB?logo=python)](https://www.python.org/)
[![LangGraph](https://img.shields.io/badge/LangGraph-1.x-1C3C3C)](https://www.langchain.com/langgraph)
[![React](https://img.shields.io/badge/React-18.3-61DAFB?logo=react)](https://react.dev/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-pgvector%20%2B%20pg__trgm-336791?logo=postgresql)](https://www.postgresql.org/)
[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](LICENSE)

</div>

---

## 项目来源与演进说明

本项目基于开源项目 [Snailclimb/interview-guide](https://github.com/Snailclimb/interview-guide)（AGPL-3.0）进行架构重构与 AI Agent 二次开发（2026 年），保留原有前端交互基础与非语音核心域概念，并完成了以下核心演进：

| 维度 | 原项目基线（`interview-guide`） | 本项目演进（HireU Agent） |
| --- | --- | --- |
| **服务架构** | 单体 Spring Boot + Gradle + Spring AI | **Java（Maven + MyBatis-Plus 业务与权限总控）+ Python（FastAPI + LangChain + LangGraph AI 引擎）** 双服务解耦，经 OpenAPI 契约（34 条内部接口）通信 |
| **业务形态** | 单角色简历分析 / 模拟面试 / 知识库 | **三角色工作台**（求职者 / HR / 管理员）：新增岗位广场、简历广场、在线简历、站内沟通与双角色对话助手 |
| **对话与工具调用** | 线性问答链路 | **Candidate 有界 ReAct 工具循环**（7 工具、步数/去重/超时兜底、`invalid_tool_calls` 纠偏、确定性卡片防幻觉）与 **HR 意图路由状态机** |
| **高风险写操作** | 直接触发调用 | **LangGraph 原生 `interrupt()` HITL 审批**：草稿冻结至 PostgreSQL `checkpoints`，跨请求确认/改参/取消，幂等创建 |
| **知识库检索** | 单路 Dense 向量检索 | **Markdown 父子分块 + 影子批次原子切换 + `REPEATABLE READ` 版本快照隔离 + Dense/Sparse (`pg_trgm`) RRF 混合检索 + CRAG 自纠偏子图** |
| **模拟面试引擎** | 静态一次性出题 | 新增 **LangGraph 动态追问面试官**（考点规划 → 聚焦单问 → `interrupt()` 等答 → 单次结构化评估与提示/追问路由），兼容原有静态模式 |
| **记忆与工程治理** | 基础上下文传递 | **Token 预算摘要 + 硬约束保留**、按 `(role, account_id)` 隔离的 `AsyncPostgresStore` 长期语义记忆、主备模型容错、LangSmith/Langfuse 追踪与 **72 项 Eval 框架** |

> 说明：本项目专注非语音全链路 Agent 工程实践，原项目的实时语音面试模块未迁入当前架构。

---

## 系统架构

### 1. 双服务总体架构

```mermaid
flowchart LR
  UI["React 18 / TypeScript / Tailwind v4 (Nginx :80)"]
  JAVA["Java 25 / Spring Boot 4 (:8080)<br/>鉴权 · 权限边界 · 短事务 · Redis Stream · 限流"]
  PY["Python 3.13 / FastAPI + LangGraph (:8001)<br/>Agent 状态机 · 混合检索 CRAG · 模型路由与容错"]
  PG[("PostgreSQL<br/>业务表 · Flyway V1-V34<br/>pgvector · pg_trgm · checkpoints · store")]
  REDIS[("Redis<br/>Stream 异步队列 · 限流")]
  S3[("MinIO / S3<br/>简历与知识库文件")]
  LLM["OpenAI 兼容模型供应商<br/>主模型 / fast / fallback / Embedding"]
  OBS["LangSmith / Langfuse (可选)"]

  UI -->|/api & SSE| JAVA
  JAVA -->|"内部 HTTP / SSE (X-Internal-Token)"| PY
  PY -->|"受权只读工具 / 审批后幂等写入"| JAVA
  JAVA --> PG
  JAVA --> REDIS
  JAVA --> S3
  PY --> PG
  PY --> LLM
  PY -.->|"脱敏 Trace"| OBS
```

### 2. 核心 LangGraph 工作流

```mermaid
flowchart TD
  Q["求职者提问"] --> LP["load_profile (拉取受权档案)"]
  LP --> AG["agent_node (主推理 + 畸形工具调用单次纠偏)"]
  AG -->|"工具调用 (<=5步 & 同参去重 & 预算充足)"| TN["ToolNode (异常分级)"]
  TN --> CAP["capture_tool_results (截留真实数据防幻觉)"]
  CAP -->|"只读工具证据"| AG
  TN -->|"search_knowledge_base"| CRAG["CRAG 子图: 改写 -> Hybrid RRF -> 相关性审查 (重搜<=2次)"]
  CRAG --> CAP
  CAP -->|"prepare_mock_interview 草稿"| HITL["confirm_interview (原生 interrupt 挂起)"]
  HITL -->|"确认 / 改参重试"| CREATE["Java 幂等创建模拟面试"]
  HITL -->|"取消 (0 Token)"| CANCEL["清理草稿"]
  AG -->|"无工具 / 超时预算收尾"| FIN["finalize (确定性拼装卡片 + 清空中间消息)"]
  CREATE --> FIN
  CANCEL --> FIN

  PLAN["动态面试: plan_outline (3-5 简短考点)"] --> ASK["ask_question (流式聚焦单问)"]
  ASK --> WAIT["await_answer (interrupt 冻结等作答)"]
  WAIT --> EVAL["evaluate_turn (单次结构化评分 + 提示 + 追问)"]
  EVAL -->|"shallow 浅显"| HINT["give_hint (0 Token 启发引导)"]
  EVAL -->|"solid 且追问 < 2"| FOLLOW["deep_followup (0 Token 深入追问)"]
  HINT --> WAIT
  FOLLOW --> WAIT
  EVAL -->|"切换下一考点"| ASK
  EVAL -->|"全部完成 / 提前交卷"| REP["generate_report -> 可选薄弱点长期记忆"]
```

---

## 核心工程特性

### 1. 双角色对话助手与安全防线
- **服务端权限隔离**：用户 `account_id` 与已完成向量化的知识库列表 `completed_kb_ids` 仅存放在 LangGraph `ToolRuntime.state` 中由服务端透传，不暴露在工具 JSON Schema 中，防止 Prompt 注入越权。
- **确定性防幻觉卡片**：岗位推荐卡与知识库引用卡由 `capture_tool_results` 截留真实工具返回值后在 `finalize` 确定性组装；输出经 `guarded_answer` 过滤未知实体 ID 与非法来源编号 `[S99]`。
- **有界循环与容错**：最多 5 次工具调用 + 同参签名去重 + 整轮 Deadline 预算（剩 `<= 15s` 强制优雅收尾）；针对流式 `invalid_tool_calls` 畸形 JSON 参数做单次有界自修复（不把损坏 `AIMessage` 拼回消息历史）；工具异常按“参数错自修复 / 只读超时部分降级 / 401·403 越权直抛”分级处理。
- **原生 HITL 审批**：创建模拟面试、HR 发起候选人沟通等写操作均经 `interrupt()` 写入 PostgreSQL `checkpoints`，支持刷新与跨请求恢复，并带幂等 `requestId`。

### 2. 混合检索与 CRAG 自纠偏知识库
- **父子分块与影子切换**：按 Markdown 标题层级切分小块并在 `metadata` 保存 `section_path` 与 `parent_content`（小块精准召回、父块完整作答）；入库走 Redis Stream 异步任务 + `pending` 影子批次 + 数据库执行权函数校验，全部完成后原子替换正式索引。
- **向量空间版本隔离**：检索全程在 PostgreSQL `REPEATABLE READ READ ONLY` 快照事务内校验 `vector_space_version`，切换 Embedding 模型瞬间返回 `409`，杜绝新旧向量空间混查。
- **双路 RRF + CRAG**：`pgvector` HNSW 语义检索 + `tsvector` / `pg_trgm` `word_similarity` 关键词检索经 RRF（`k = 60`）融合，支持可选外部 Rerank；CRAG 子图使用 `fast` 模型完成多轮指代改写、逐篇相关性白名单审查与最多 2 次换词重搜，无可靠来源时诚实拒答。

### 3. 动态追问面试官
- **考点状态机**：先规划 3–5 个简短核心考点，每轮流式提出 1 个聚焦主问题（40–80 字），在 `await_answer` 经 `interrupt()` 挂起等待候选人作答。
- **单次评估零额外开销**：`evaluate_turn` 一次结构化调用同时产出分数、深度判定、优缺点、启发提示与追问问题，`give_hint` / `deep_followup` 节点 0 Token 即时路由。
- **前后端幂等与体验**：前端以 `turnId` + `sessionStorage` 支持断网安全重试；聊天界面复用统一气泡与进度条组件，每轮实时评价默认折叠收起、按需展开。

### 4. 记忆、模型路由与可观测性
- **分级记忆**：短期历史按 `tiktoken` 精确控预算，超限时调用 `fast` 模型摘要旧轮次并强制保留“目标城市 / 薪资底线 / 排除项”等硬约束；可选长期语义记忆基于 `AsyncPostgresStore`（1024 维索引），按 `(role, account_id)` 隔离，支持前端查看、关闭与删除。
- **高可用模型路由**：`RoutedChatModel` 在首字输出前遇到 `429 / 502 / 503 / 504` 或网络断连自动切换备用供应商（或短退避重试一次）；首字输出后断流绝不重跑，避免前端拼接脏文本与后端脏写。结构化输出内置原生 `json_schema` 降级与单次校验自修复。
- **隐私与追踪**：供应商密钥 AES-GCM 加密存库，异常日志自动擦除密钥；入模/出模与记忆写入前自动脱敏手机号、邮箱、身份证与微信号；可选对接 LangSmith 或自托管 Langfuse 追踪全链路节点耗时与 Token。

---

## 自动化评测与真实模型调优实录

项目内置 72 条六类均衡黄金集（单意图、多步复合、上下文指代、无答案拒答、Prompt 注入、跨文档精确事实）与 4 组对照实验，详见 [Eval 使用说明](agent/evals/USAGE.md) 与 [离线门禁报告](agent/evals/report.md)。

- **离线框架门禁（Mock，严格断网）**：**72 / 72 通过，`framework_ok = true`**（验证图拓扑、护栏、评分器与回退契约；支持 `--judge` 离线复核自检）。
- **真实模型 Trace 驱动调优闭环**（12 条六类均衡样本对照：`deepseek-v4.1-flash-1017` + 本地 Ollama `qwen3-embedding:0.6b`，隔离合成语料与工具夹具）：

通过 LangSmith Trace 定位并解决 3 个实测根因：① `invalid_tool_calls` 畸形 JSON 触发 502 → 增加单次安全纠偏；② Candidate 主循环启用 `fast_planner` 丢弃长草稿导致延迟 +85% → 主推理直连主模型，仅保留独立短任务走 `fast`；③ 系统提示词规则冲突导致多余工具调用与注入暗语回显 → 精调提示词、归一化 `answer_terms` 行内 Markdown 排版，并支持经 `AI_CHAT_EXTRA_BODY` 关闭思考链路降延迟。

| 指标（12 条均衡对照 → 全量 72 题验证） | 调优前（12 题） | 调优后（12 题） | 全量 72 题（`deepseek-v4.1-flash-1214`） |
| --- | ---: | ---: | ---: |
| **规则严格通过率 (`pass_rate`)** | 5 / 12 (41.7%) | 11 / 12 (91.7%) | **64 / 72 (88.9%)** |
| **混合通过率（硬底线 + `qwen4-max` Judge）** | — | — | **72 / 72 (100.0%)**（挽回 8 例规则误杀） |
| **工具调用 `micro F1`** | 0.8276 (`fp = 5`) | 0.9600 (`fp = 1`) | **0.9672**（`tp = 59, fp = 2, fn = 2`） |
| **平均端到端延迟** | 5,317 ms | 3,695 ms (-30.5%) | **3,437 ms (-35.4%)** |
| **知识库证据 Recall / 结构有效率** | 100% / 100% | 100% / 100% | **100% / 100%** |
| **护栏后虚构 ID / 未授权写库 / 上游 502** | 0 / 0 / 1 次 | 0 / 0 / 0 次 | **0 / 0 / 0 次** |

- **29 题真实 RAG 检索消融（全量 72 题内置对比）**：相比纯向量基线 `naive_dense`（**19 / 29 = 65.5%**，6/6 无答案题误返无关来源、3/3 文档注入题放行恶意指令），生产链路 `hybrid_crag`（pgvector + `pg_trgm` RRF 融合 + CRAG 审查）通过率提升至 **26 / 29（89.7%，+24.2%）**、证据召回达 **100%**，全部拦截无依据误召回与文档注入。
- **确定性硬底线 + 跨系列 `LLM-as-a-Judge` 混合评测**：在 [evals/judge.py](agent/evals/judge.py) 中，运行时异常、禁用词泄漏、未授权写库、虚构实体 ID、证据文档召回等硬底线由代码锁死不可推翻；软语义与忠实度由跨系列独立强模型 `qwen4-max`（`same_as_candidate = false`）先输出分析理由再结构化判定，72 题全量复核语义正确率、忠实度（Grounded）与安全合规率均达 **72 / 72**。

---

## 技术栈

| 层级 | 核心技术 |
| --- | --- |
| **Java 业务中台** | Java 25、Spring Boot 4.0.9、Maven、MyBatis-Plus、Flyway（V1–V34）、Spring Data Redis（Stream + Lua 限流）、Apache Tika、iText 8、AWS S3 SDK |
| **Python AI 服务** | Python 3.13+、`uv`、FastAPI、Uvicorn、LangChain 1.x、LangGraph 1.x、`langgraph-checkpoint-postgres`、Pydantic 2、`psycopg_pool`、`tiktoken`、LangSmith / Langfuse |
| **前端工作台** | React 18.3、TypeScript、Vite 5.4、Tailwind CSS 4.1、React Router 7、Framer Motion、Recharts、React Virtuoso、`pnpm` |
| **数据与基础设施** | PostgreSQL 16（`pgvector` + `pg_trgm`）、Redis 7（Stream + Lua 限流）、MinIO、Docker Compose |

---

## 目录结构

```text
interview_guide/
├── app/                         # Java Spring Boot 4 业务中台（Controller / Service / Mapper / Flyway V1-V34）
├── agent/                       # Python FastAPI + LangGraph AI 服务
│   ├── app/
│   │   ├── core/                # 连接池、模型路由与容错、结构化自修复、护栏脱敏、Tracing
│   │   └── modules/
│   │       ├── assistants/      # Candidate ReAct Agent、HR Agent、Checkpointer、短期/长期记忆
│   │       ├── interview/       # 动态追问面试官状态机、静态出题/评估、JD 解析
│   │       ├── knowledgebase/   # 父子分块、Hybrid RRF 检索、CRAG 子图、问答/题库
│   │       ├── providers/       # 多供应商加密配置与路由设置
│   │       ├── resume_analysis/ # 简历结构化评分
│   │       └── interview_schedule/ # AI 面试邀约解析
│   ├── evals/                   # 72 条黄金集、4 组消融实验、规则评分器与 LLM-as-a-Judge 混合复核
│   └── tests/                   # Python 单元与集成测试（200+ 项）
├── frontend/                    # React + TypeScript + Tailwind v4 三角色前端工作台
├── contracts/ai/openapi.json    # Python 内部 AI 服务 OpenAPI 契约（34 条路径）
├── docker-compose.dev.yml       # 开发依赖（PostgreSQL / Redis / MinIO / Nginx 前端）
├── docker-compose.yml           # 完整容器化部署
└── docker-compose.langfuse.yml  # 可选自托管 Langfuse v3 追踪栈
```

---

## 快速启动

### 环境前置
- Java 25、Maven 3.9+
- Python 3.13+ 与 [uv](https://docs.astral.sh/uv/)
- Node.js 20+ 与 `pnpm`
- Docker Desktop

### 本地开发模式

1. **准备环境变量**（按需填写，切勿提交真实密钥）：
   ```powershell
   Copy-Item .env.example .env
   ```

2. **启动基础设施与前端容器**（PostgreSQL 5432、Redis 6379、MinIO 9000/9001、Nginx 前端 80）：
   ```powershell
   docker compose -f docker-compose.dev.yml up -d --build
   ```

3. **启动 Python AI 服务（8001）**：
   ```powershell
   cd agent
   uv sync --frozen
   # Windows 需指定 SelectorEventLoop 适配 psycopg 异步连接池：
   uv run --frozen uvicorn app.main:app --host 127.0.0.1 --port 8001 --env-file ../.env --loop app.core.config:postgres_loop_factory
   # Linux / macOS 可省略 --loop 参数
   ```

4. **启动 Java 后端（8080，自动执行 Flyway V1–V34）**：
   ```powershell
   mvn -f app/pom.xml spring-boot:run
   ```

访问 `http://localhost` 即可进入登录页；聊天与向量模型均可在管理员设置页动态配置（AES-GCM 加密存库）。

### 完整 Docker 部署

```powershell
mvn -f app/pom.xml -DskipTests package
docker compose up -d --build
```

### 运行测试与评测

```powershell
# Python 全量单元测试
cd agent && uv run --frozen python -m unittest discover -s tests

# 离线 Eval 框架门禁（严格断网）
cd agent && uv run --frozen python -m evals.runner --mode mock

# 真实模型 Eval（需按 agent/evals/USAGE.md 配置 EVAL_* 环境变量，可选加 --judge 启用混合裁判）
cd agent && uv run --frozen python -m evals.runner --mode live --judge

# 对已有 report.json 离线执行 LLM-as-a-Judge 语义复核（需配置 EVAL_JUDGE_*）
cd agent && uv run --frozen python -m evals.judge --report evals/report.json --output-dir evals/judged --scope all

# 前端生产构建
cd frontend && pnpm run build
```

---

## 致谢与开源协议

- **上游项目致谢**：本项目基于 [Snailclimb/interview-guide](https://github.com/Snailclimb/interview-guide) 进行架构重构与功能演进，特此致谢原作者的开源贡献。
- **修改与许可声明**：根据原项目协议要求，本项目整体继续采用 **[GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE)** 开源发布。本仓库在原项目基础上进行了大量架构与功能修改（2026 年，包括 Java Maven/MyBatis-Plus 重构、HireU 多角色招聘体系、独立 Python LangGraph AI 编排服务、混合检索 CRAG、动态追问面试官与自动化 Eval 框架）。
- **无担保声明**：本软件按“现状（AS IS）”提供，不附带任何明示或暗示的担保，详见完整 [LICENSE](LICENSE) 条款。
