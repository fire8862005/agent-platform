# Agent 组合入口收敛重构验收记录

规范依据：[2026-12-11-agent-composition-spec.md](../../session/2026-12-11-agent-composition-spec.md)

2026-12-12 修复后已完成[独立整体验收复核](review-recheck-2026-12-12.md)：未发现新增或需重开的缺陷，F1–F6 保持 RESOLVED。独立全仓 2670 tests（21 条件跳过）、九场景 786 唯一用例、原 24+7 条观察与站点构建检查通过；缓存指标和未执行外部联调的边界见复核报告。

审核历史：[首轮 F1–F3](review-2026-12-11.md) · [二次 F2/F4](review-round2-2026-12-11.md) · [三次 F5](review-round3-2026-12-12.md) · [整体验收 F5/F6](review-batch-2026-12-12.md)。各轮保留问题与修复证据，不再分别维护当前验收结论；门禁 G0–G7 与能力矩阵 C01–C15 统一在本页维护。

## 1. 代码标识与环境基线（G0）

- 重构起点及独立验收时 `HEAD`：`d9257838789e054f84778a17e1d82f77c18859d8`（分支 `codex/upgrade-spring-boot-4-spring-ai-2`；当时改动未提交，后续分批提交见第 5.4 节及 Git）
- 基线快照位置：`target/agent-composition-refactor/G0/g0-20261211-185755/`
  - 已有未提交追踪文件差异：`target/agent-composition-refactor/G0/g0-20261211-185755/workspace-tracked.patch`（60 个已修改文件，含 task-state/booking/legal/site 既有改动，本重构严格保留未触碰无关改动）
  - 已有未跟踪文件 SHA-256 清单：`target/agent-composition-refactor/G0/g0-20261211-185755/untracked-sha256.json`（14 个未跟踪文件，排除凭据与运行数据）
- 工具版本：
  - JDK：Temurin `25.0.4.1` (`25.0.4.1+1-LTS`)
  - Maven：`3.8.9`
  - Python：`3.13.13`
  - Hugo：`v0.171.1`
  - 质量工具：`crapper`、`dryer`、`mutator`（`C:\Users\roggie\.local\bin\`）+ JaCoCo `0.8.14`
- 九类场景基线命令：`. .\scripts\use-jdk25.ps1; python scripts/verify-scenarios.py`
  - 退出码：`0`
  - 报告路径：`target/scenario-validation/20261211-185810-e128f392/result.json`
  - 结果汇总：`unique_tests=777`，9 个场景全部通过（0 失败、0 错误、0 跳过）：
    - 01 单轮、结构化与多模态：`57`
    - 02 HTTP 与 SSE 交付：`67`
    - 03 本地与 HTTP 工具：`37`
    - 04 多轮记忆与持久历史：`24`
    - 05 RAG 知识问答：`95`
    - 06 实时只读与固定组合查询：`260`
    - 07 任务、审批与恢复：`97`
    - 08 委派与有界并行：`53`
    - 09 MCP 客户端与业务适配：`104`
- 已知基线问题清单：无基线测试失败。

## 2. 门禁状态总览

| ID | 门禁 | 最终状态 | 证据与说明 |
| --- | --- | --- | --- |
| G0 | 固定重构前基线 | PASS | 已记录 HEAD、既有未提交差异与未跟踪哈希快照、工具版本与当轮九类场景报告（777 用例全绿） |
| G1 | 能力与行为承接完整 | PASS | C01–C15 全部已核验通过；C06/C09/C11 经全部 F1–F5 根因修复与复验，满足 spec 6.1–6.2、7.3–7.4 契约 |
| G2 | 每步先固定行为 | PASS | 步骤 1–4、首轮 F1–F3、二轮 F2/F4 及本轮 F5（`AdvisorOrderingGovernanceTest` 60/68 先红后绿）均严格先写红灯行为测试再修根因 |
| G3 | 每步局部回归 | PASS | 步骤 1–4 与全部审核修复轮均完成对应模块 `spring-javaformat:apply` 与定向/模块回归（0 失败、0 错误） |
| G4 | 关键失败与并发契约 | PASS | F1–F5 已全部固化为正式行为测试（`ConversationSupportTest` 新增 3 用例、`ExecutionGovernanceTimeoutTest` 25 用例、`FailureTerminationGovernanceTest` 31 用例、`AdvisorOrderingGovernanceTest` 69 用例）；两轮超时/清理探针 7/7 与 24 组 RAG 顺序探针 24/24（`calls=0`）全部通过 |
| G5 | 最终完整回归 | PASS | 最终代码串行运行 `python -X utf8 scripts/verify-scenarios.py`（9 场景全绿，`unique_tests=786`，0 失败/错误/跳过，含 Node；报告 `target/scenario-validation/20261212-003718-d08d6e76/result.json`）与全 19 模块 `mvn -B -ntp verify`（`2670` tests run，0 失败、0 错误，21 项明确条件跳过，`spring-javaformat:validate` 全通过） |
| G6 | 简化结果与旧入口清除 | PASS | 活跃源码及 `site/` 退役符号检索为 0；统一收敛为单一 `ManagedExecutionPipeline` 与单一 `AdvisorCompositionValidator`；`crapper --use-existing-coverage --threshold 10` 全通过（本轮 `AdvisorCompositionValidator` 最高 5.0 < 10.0，二轮 `ManagedExecutionPipeline`/`AgentLifecycleScope` 最高 7.2 < 10.0）；`dryer --threshold 0.80` 0 重复候选；`mutator` 本轮 `AdvisorCompositionValidator` `30 / 30`（100.0%）、二轮 `ManagedExecutionPipeline` + `AgentLifecycleScope` `68 / 68`（100.0%）、首轮 `ConversationSupport` + `JdbcConversationHistoryStore` `30 / 30`（100.0%）均 0 survived |
| G7 | 文档与证据交付 | PASS | F6 已修复：`execution-hooks.md`、`execution-hook-api.md`、`request-lifecycle.md` 与当前 `AnswerExecutionPipeline`/`ManagedExecutionPipeline` 终结时序一致；`site/data/architecture/{logic,modules}.json`、24 张 SVG、11 个架构页与全部审核/验收记录已同步；`render_architecture.py --check`、`check_docs.py`、`hugo --gc --minify`、`check_site.py`、`git diff --check` 及 `encoding_guard.py --check-question-runs` 全部 exit 0 |

**最终验收结论：PASS（G0–G7 全部满足，F1–F6 全部 `RESOLVED` 并完成全仓复验）。**

## 3. 能力承接矩阵（G1）

对照规范第 3.3 节逐项核验旧入口 → 新入口、目标变更分类与最终验证结果：

| 能力 ID | 已有能力 | 重构前入口（历史） | 当前入口 | 变更分类 | 实际验证套件 / 关键测试 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| C01 | 文本同步、文本流、原生响应及原生响应流 | `AgentClient.answer/answerStream/chatResponse/chatResponseStream` | 保留 `AgentClient` 全部入口；创建改为 `factory.builder(id, chatClientBuilder).build()` | 接口创建收敛 | `AgentClientBoundaryTest`、`AgentRuntimeTest`、`AgentCompositionBuilderTest`、`AgentCompositionBaselineCharacterizationTest` | PASS |
| C02 | 结构化 DTO、泛型结果、严格自定义转换器 | `AgentClient.entity(request, Class / ParameterizedTypeReference / StructuredOutputConverter)` | 保留 `AgentClient.entity(...)`；禁止已装自动历史的 Client 调用 `entity`/`chatResponse`/`chatResponseStream` | 接口创建收敛 + 组合拒绝 | `ManagedEntityTest`、`MdsPlannerContextTest`、`AgentAnswerHistoryTest`、`ExecutionGovernanceTimeoutTest`、`FailureTerminationGovernanceTest` | PASS |
| C03 | PNG/JPEG 输入和展示格式声明 | `AgentRequest.withImage`、`contentFormat` | 保留 `AgentRequest` 契约，经新 Builder 创建的 Client 完整传递 | 无行为变化 | `AgentRequestImageTest`、`OpenAiImageIntegrationTest`、`AgentRuntimeTest`、`AgentCompositionBaselineCharacterizationTest` | PASS |
| C04 | 本次 configure、prepare、可信工具上下文及按次 context factory | `AgentRequest.Builder.configure/prepare/toolContext/toolContextFactory` | 保留请求级扩展，固定自动历史前置顺序及原始 `request.message()` 落库 | 无行为变化 + 顺序固定 | `PreparationContractTest`、`PreparationGovernanceTest`、`PreparedAssemblyBoundaryTest`、`AgentAnswerHistoryTest` | PASS |
| C05 | 工具白名单、动态 resolver、工具循环、工具预算与结果治理 | `AgentDefinition.Builder.tools/toolResolver` + `AgentContextSupport.configure` | `AgentClientFactory.Builder.tools/toolResolver/context` | 接口迁移（已删除旧入口） | `AgentToolResolverTest`、`AgentExecutionPolicyTest`、`AgentBindingTest`、`AgentCompositionBuilderTest` | PASS |
| C06 | 上下文来源、预算、可省略段和显式超限 reducer | `AgentContextSupport.configure` + `ContextBudgetAdvisor` | `AgentClientFactory.Builder.context(ContextBudgetAdvisor, ContextSectionSource...)`；`AdvisorCompositionValidator` 在构建期与请求组装期统一拦截已知 `RetrievalAugmentationAdvisor` 与 `MemoryAdvisor` 的顺序违规（包括与预算/装配/工具循环同序及后置） | 接口迁移 + 顺序/预算校验加强（F5） | `AdvisorOrderingGovernanceTest`（69 用例，含 4 入口 × 同步/流式、独立预算、工具后续轮次裁剪/超限）、`ContextBudgetAdvisorTest`、`ContextDebugLoggingTest`、`AgentCompositionBuilderTest` | PASS |
| C07 | 原生 ChatMemory 及身份隔离的记忆读取、清空 | `AgentConversations` + `AgentRequest.memoryConversationId` | 保留 `AgentConversations`；与自动历史同装时在构建期与组装期拒绝；已知 `MemoryAdvisor` 纳入统一顺序校验（允许默认工具循环外及循环内装配前区间，拒绝同序与后置） | 保留 + 冲突与顺序校验（F5） | `AgentConversationsTest`、`SupportConversationHttpExampleTest`、`AgentAnswerHistoryTest`、`AdvisorOrderingGovernanceTest` | PASS |
| C08 | 历史窗口、分页、删除、版本与 generation 隔离 | `ConversationHistoryStore` / `JdbcConversationHistoryStore` | 保持不变（`create/recent/history/find/delete/append`），并增加包级受限时限重载传导至 JDBC 事务/查询超时 | 无公开 API 破坏 + 时限增强 | `ConversationSupportTest`、`PersistentConversationTest` | PASS |
| C09 | 自定义快照编排、任意结果投影、空投影跳过保存 | `ConversationSupport.execute/answer/answerStream/request` | 保留 `ConversationSupport.execute/request`；普通文本问答改为 `ConversationSupport.history(store, namespace, recentTurns[, projection])`；已删除 `ConversationSupport.answer/answerStream`；投影返回后进入 `append` 前复检取消与剩余期限并约束 JDBC 事务超时 | 接口重构 + 目标时序修正（R3 / F1） | `ConversationSupportTest`（12 用例）、`PersistentSupportConversationTest`、`AgentAnswerHistoryTest` | PASS |
| C10 | RAG 检索、后处理、来源与引用；知识切片和版本发布 | `RetrievalAugmentationAdvisor`、`CitedQueryAugmenter`、`CitationVerifier`、`KnowledgeReleaseRepository` | 保留 RAG 与知识模块；新增 `CitationVerifier.verify(Answer)` 与 `referencedSources(Answer)`；退款样例改为构建期 `.evidencePolicy(verifiedCitationPolicy)` 并覆写 `evaluateOverride`；RAG 顺序与完整预算受 `AdvisorCompositionValidator` 统一约束 | 接口增强 + 退款校验不可绕过（R4 / F5） | `CitationVerifierTest`、`CustomerSupportAgentTest`、`PersistentSupportConversationTest`、`MdsKnowledgeQaTest`、`AdvisorOrderingGovernanceTest` | PASS |
| C11 | 执行生命周期、取消、超时、准备资源释放、观测与指标 | `AgentRequestExecutor`、`AgentExecutionLifecycle`、`AgentExecutionMetrics` | 收敛为统一治理管道 `ManagedExecutionPipeline`：文本、原生与结构化入口共用同一绝对 `executionTimeout`（覆盖正常执行体与普通异常失败清理）；超时与取消经 `failAsync`/`cancelAsync`/`abortAsync` 异步解耦收尾不阻塞终态交付；主业务异常确定后即锁定唯一 `FAILED` 终态，超期迟到清理异常记安全诊断；`streamIdleTimeout` 仅限流式内容阶段 | 目标行为修正（R3 / F2 / F3 / F4，Spec 7.3–7.4 已登记） | `FailureTerminationGovernanceTest`（31 用例）、`ExecutionGovernanceTimeoutTest`（25 用例）、`ExecutionResourceContractTest`、`ManagedAgentLifecycleTest`、`AgentLifecycleTest`、`PreparationGovernanceTest`、`StreamLifecycleTest`、`AgentObservabilityTest`、`AgentExecutionMetricsTest`、`AgentTimeoutPolicyTest`、`AgentAnswerHistoryTest` | PASS |
| C12 | 动态助手解析、按可信请求选择变体、受限子调用与有界协作 | `AgentRegistry<AgentDefinition>` + `AgentRuntime` | `AgentRegistry` 直接返回 `Optional<AgentClient>`、`AgentClient.id()`；已删除 `AgentDefinition`；自动配置拆分为 6 个无环 `@Import` 阶段，保留单 `ChatClient` 无 Builder 与原生 `ChatClient` 并存 | 接口重构（R5） | `AgentAutoConfigurationTest`、`AgentRuntimeTest`、`AgentRuntimeRoutingTest`、`ManagedAgentRuntimeTest`、`ParallelAgentTest`、`ExecutionScopeTest` | PASS |
| C13 | 业务查询目录与固定依赖计划、身份和下游凭据 | `BusinessQueryCatalog`、`BusinessQueryPlanExecutor`、`MdsAssistant` | 保持独立领域机制；收敛 `MdsAssistant.mdsPlanner` 与 `MdsKnowledgeQa` 的 `AgentClient` 创建入口，保留顶层单次保存 | 仅创建入口迁移 | 场景 06 全量 260 用例、`MdsPlannerContextTest`、`MdsKnowledgeWebTest`、`MdsConversationWebTest` | PASS |
| C14 | MCP 发现、按执行取凭据、工具选择与连接释放 | `McpAgentTools.prepare`、`McpAgentTools.toolResolver` | 保留 `prepare` 与 `toolResolver` 组合；调用方迁至 `factory.builder(...)` | 仅创建入口迁移 | 场景 09 全量 104 用例、`McpIntegrationTest`、`McpAgentToolsTest` | PASS |
| C15 | HTTP/SSE、任务状态、租约、审批、回放与恢复 | `AgentSseSupport`、`TaskAgentSupport.configure`、`TaskRunStreamSupport` | 已删除 `TaskAgentSupport.configure`，统一改为 `TaskAgentSupport.stateSource()` 传入 `factory.builder(...).context(budget, tasks.stateSource(), ...)`；保留 `request`、patch、租约、审批、回放与 `toolsDrained` | 接口迁移（R6） | 场景 02（69）与场景 07（97）全量测试、`TaskAgentSupportTest`、`TaskAgentSupportRequestTest`、`AgentStreamExecutionTest` | PASS |

### 独立模块影响分析

- `agent-platform-core`：无代码改动，24 用例全绿。
- `agent-platform-identity`：无代码改动，5 用例全绿。
- `agent-platform-knowledge-pgvector`：无代码改动，12 用例（2 项真实 PostgreSQL 条件跳过）0 失败。
- `agent-platform-web`：无 API 破坏，18 用例全绿。
- `agent-platform-mcp-adapter`：无代码改动，35 用例全绿。
- `agent-platform-mcp-client`：更新 `McpAgentTools.java` 注释与 `McpAgentToolsTest.java`，37 用例全绿。
- `agent-platform-task-state`：新增 `TaskAgentSupport.stateSource()`，删除 `TaskAgentSupport.configure`，迁移测试，92 用例全绿。
- `agent-platform-conversation`：新增 `ConversationSupport.history(...)`，删除 `answer`/`answerStream`，保留 `execute`/`request`；修复 F1，12 用例全绿。
- `agent-platform-spring-ai`：核心重构模块（含统一治理 `ManagedExecutionPipeline`、`AgentLifecycleScope`、`AdvisorCompositionValidator` 已知 RAG/Memory 顺序校验等），281 用例全绿。
- `agent-platform-app` 与各 `samples/*`：全部生产代码与测试迁至新契约，`demo-app` 396 用例、全部样例测试 0 失败。

## 4. 分步执行日志与证据（G2 / G3）

- **步骤 1–5（主重构实施）**：完成行为固定、`AgentClientFactory.Builder` 收敛、Executor 受控终结与自动历史、路由与 6 阶段无环自动配置、旧 API 彻底清除与站点/架构图同步。
- **首轮审核修复（F1–F3，2026-12-11）**：修复投影后 `append` 复检与 JDBC 时限传导（F1）、消除生命周期锁阻塞（F2）并收敛原生/结构化入口至单一 `ManagedExecutionPipeline`（F3）。
- **二轮审核修复（F2 重开 + F4，2026-12-11）**：消除“失败清理位于期限之外且锁空闲同步执行”的错误前提，将普通业务异常收尾迁入 `applyDeadlines` 内、超时路径统一 `failAsync`/`abortAsync`、超期迟到清理记安全诊断；`FailureTerminationGovernanceTest` 31/31 先红后绿。
- **整体审核修复（F5 + F6，2026-12-12）**：
  - F5：在 `AdvisorCompositionValidator` 统一补齐已知 `RetrievalAugmentationAdvisor`（可选依赖安全识别）与 `MemoryAdvisor` 顺序约束，覆盖构建期与 `configure`/`prepare` 动态安装；`AdvisorOrderingGovernanceTest` 60/68 红灯转 69/69 绿灯，24 组顺序探针全部拦截（`calls=0`）。
  - F6：同步修正 `execution-hooks.md`、`execution-hook-api.md`、`request-lifecycle.md` 对受管文本 `Complete`、增量 `Delta`、历史先提交后回调失败对账及 `TaskRunStreamSupport` 的契约说明。

## 5. 最终回归、度量与变异证据（G4 / G5 / G6 / G7）

### 5.1 G5 回归证据入口

实施者的最终报告路径见 G5 总表，原始执行经过见整体审核记录；随后独立执行的命令、报告、计数及 21 项条件跳过明细统一见[独立复核第 2 节](review-recheck-2026-12-12.md#2-独立执行证据)。离线通过不代表真实数据库、模型或业务服务联调完成，也不代表部署或上线。

### 5.2 G6 退役符号清除、CRAP / DRY 与变异验证

1. **退役符号清零**：活跃 Java 源码、`site/content/`、`site/data/`、`site/static/` 中 `AgentDefinition`、`AgentContextSupport`、`TaskAgentSupport.configure`、`ConversationSupport.answer/answerStream`、`AgentClientFactory.create`、`new AgentRuntime(..., factory)` 均为 `0` 命中。
2. **CRAP 复杂度与覆盖门禁（阈值 < 10.0）**：
   - 本轮改动核心类 `AdvisorCompositionValidator.java`：`crapper --use-existing-coverage --threshold 10` 退出码 `0`，全部方法 **CRAP <= 5.0 < 10.0**（0 违规）。
   - 二轮与首轮核心类（`ManagedExecutionPipeline`、`AgentLifecycleScope`、`AgentRequestContext.abort`、`AnswerExecutionPipeline`、`AgentRequestExecutor`、`ConversationSupport`、`JdbcConversationHistoryStore`）全量 **CRAP <= 7.2 < 10.0**。
3. **DRY 结构重复检查（阈值 0.80）**：
   - `dryer --threshold 0.80`（`AdvisorCompositionValidator.java`）：退出码 `0`，`No duplicate candidates found.`。
4. **变异测试（`mutator --use-existing-coverage --max-workers 4`）**：
   - 本轮 F5：`AdvisorCompositionValidator.java`：**`30 / 30` KILLED，0 survived，0 uncovered（`100.0%`，exit 0）**。
   - 前轮 F1–F4：`ManagedExecutionPipeline` + `AgentLifecycleScope`（68/68）、`ConversationSupport` + `JdbcConversationHistoryStore`（30/30）、`AgentRequestExecutor`（7/7 已覆盖）、`PersistentSupportConversation`（4/4 已覆盖）均 100.0% KILLED。

以上为实施者各阶段工具记录。后续独立复核中 CRAP 使用已有 JaCoCo，mutator 使用默认 since-last-run 缓存，未加 `--mutate-all`；不得将复核的 30 KILLED 表述为重新执行了全部 30 个变异。

### 5.3 G7 文档与知识收尾

构建与交付检查命令及结果见独立复核第 2–3 节。2026-12-12 知识收尾只整理 spec 状态、TODO 与各轮审核入口：现役用法留在 `site/content/`，门禁状态留在本页，独立执行证据留在复核报告；没有改业务代码、提交或推送。

机械盘点覆盖 129 份 Markdown，路径、分类和哈希保存在 `target/agent-composition-review/neat-inventory-2026-12-12.json`：现役站点与规则检查退役符号和入口；相关会话/验收记录按历史证据保留；其他日期的业务证据不以本轮离线结果改写。Codex 生成记忆只读，不修改全局规则或其他平台记忆。

本次六份知识文件通过 `check_docs.py`（129 Markdown、60 site pages、10 modules，无失效链接/锚点）、图示一致性（24 SVG、11 diagram pages）、全局 `encoding_guard.py --check-question-runs`、逐文件空白/控制字符/冲突标记检查及 `git diff --check`。站点正文未变，沿用独立复核的 Hugo 与产物验证，不重复运行 Maven 或模型服务。

保留 G0 工作区快照、原始失败/成功日志、探针源码及运行脚本，避免丢失独有证据。删除候选仅为 `target/agent-composition-review/` 下可由同目录源码和运行脚本重新生成的 `.class` 文件；本次没有删除文件。

### 5.4 分批提交（2026-12-12）

用户授权分批提交后，按依赖顺序拆为三批，提交正文分别记录原因、范围与验证；准确提交 ID 以 Git 为准：

1. `refactor(task-state)`：统一任务运行、租约与事件批次，同步 Booking/Legal。由 G0 快照精确暂存混合文件，导出暂存树进行独立验证：11 模块 `verify` 通过，762 tests、0 failures/errors、2 条件跳过。日志 `target/commit-review/batch1-verify.log`。
2. `refactor(agent)`：装配、路由、自动历史与治理连同所有调用方、测试一起提交。暂存源码 Git blob 与已复核工作区逐项一致，复用独立复核的 2670 tests、九场景及质量工具证据，不声称本次重跑全仓回归。
3. `docs(agent)`：知识库、架构生成数据、spec 生命周期与验收记录收尾。重新运行文档/图示检查、Hugo（146 pages）、站点检查（71 HTML，无坏链），逐批执行暂存编码、差异空白与项目格式钩子。

分批过程不修改业务逻辑，不清理其他工作树；本地配置、探针、基线快照与运行日志不入库。提交与推送不作为部署、上线或真实外部联调证据。
