# Agent 组合重构整体验收审核（2026-12-12）

> 实施者修复完成后，已另行完成[独立整体复核](review-recheck-2026-12-12.md)。本页保留修复说明与历史观察；最新独立执行证据、验证边界和结论见复核记录。

依据：[spec](../../session/2026-12-11-agent-composition-spec.md) 第 3.3、6、7、8、9、12 节。前轮证据：[三次审核](review-round3-2026-12-12.md)。当前门禁：[验收总表](README.md)。

**结论：已修复并复验通过（F5 / F6 均置为 `RESOLVED`；F1–F4 保持 `RESOLVED`）。** 本轮按第 4 节一次性完成 F5（统一 Advisor 顺序校验根因）与 F6（站点 3 处旧终态时序文案）的红灯测试、实现修复、质量/变异检查、全仓串行回归与站点/文档/编码验证。下文保留原审核观察基线以便追溯，不修改已定稿 spec，未执行提交或推送。

## 1. 一次交付的问题清单

| ID | 优先级 | 状态 | 问题与影响 | 修复位置与验证结论 |
| --- | --- | --- | --- | --- |
| F5 | P1 | RESOLVED | 已知 RAG Advisor 顺序未纳入统一校验；检索可发生在最终预算之后，使超限输入送达模型；原生默认、平台配置、configure、prepare 的同步与流式入口都受影响 | [AdvisorCompositionValidator.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AdvisorCompositionValidator.java) 统一补齐已知 `RetrievalAugmentationAdvisor` 与 `MemoryAdvisor` 顺序校验（build 与请求组装复用）；[AdvisorOrderingGovernanceTest.java](../../../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/AdvisorOrderingGovernanceTest.java) 69 用例先红后绿；24 组独立顺序探针全部拦截（`calls=0`） |
| F6 | P2 | RESOLVED | 站点仍用旧时序解释 onComplete 与 Complete，和当前受管文本执行管道矛盾，误导业务继续增加终态包装 | 同步修正 [execution-hooks.md](../../../site/content/docs/concepts/execution-hooks.md)、[execution-hook-api.md](../../../site/content/docs/reference/execution-hook-api.md)、[request-lifecycle.md](../../../site/content/docs/architecture/request-lifecycle.md)；`render_architecture.py --check`、`check_docs.py`、`hugo --gc --minify`、`check_site.py` 全通过 |

### F5：已知 RAG 顺序校验缺失（P1 / RESOLVED）

原缺陷：[AdvisorCompositionValidator.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AdvisorCompositionValidator.java) 仅校验内置工具/循环/装配/预算顺序及 `MemoryAdvisor` 先于预算，未识别已知 Spring AI `RetrievalAugmentationAdvisor`，导致 4 个安装入口（原生 `defaultAdvisors`、平台 `Builder.advisors`、`AgentRequest.configure`、`AgentRequest.prepare`）在同步和流式路径均可把 RAG 放在预算后或同序而绕过完整输入预算。

修复实现与每轮区间决策（依据 Spring AI 2.0.2 实际源码与 spec 6.1–6.2）：
- **可选依赖安全识别**：`agent-platform-spring-ai` 中 `spring-ai-rag` 为 `<optional>true</optional>`，`AdvisorCompositionValidator` 通过公开 `ClassUtils.isPresent` / `ClassUtils.resolveClassName` 识别 `org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor`，无反射侵入 Spring AI 内部，不在非 RAG 模块引发 `NoClassDefFoundError`，也不默默重排第三方 `order`。
- **统一消息增强 Advisor 顺序规则**（同时覆盖 `MemoryAdvisor` 与 `RetrievalAugmentationAdvisor`，供 `AgentClientFactory.Builder.build` 与 `PreparedRequestAssembly.addAdvisors` / `assemble` 复用）：
  1. 必须严格早于 `ContextAssemblyAdvisor`（`<`，同序拒绝）；
  2. 必须严格早于 `ContextBudgetAdvisor`（`<`，同序拒绝；即使未启用 `.context(...)` 仅独立安装 `ContextBudgetAdvisor` 亦生效）；
  3. 禁止与 `ToolAdvisor` 或 `ManagedToolLoopAdvisor` 同序（`==` 拒绝），并禁止楔入 `ToolAdvisor` 与 `ManagedToolLoopAdvisor` 之间。
- **工具循环外（单次）与工具循环内（每轮）的显式行为边界**：
  - Spring AI 2.0.2 中 `Advisor.DEFAULT_CHAT_MEMORY_PRECEDENCE_ORDER = Ordered.HIGHEST_PRECEDENCE + 200` 刻意小于 `ToolCallingAdvisor.DEFAULT_ORDER (+300)`（每轮对话只加载/保存一次记忆），而 `RetrievalAugmentationAdvisor` 默认 `order = 0` 位于 `(ManagedToolLoopAdvisor (+301), ContextAssemblyAdvisor (MAX-150))` 区间内（每轮工具调用都参与检索增强）。
  - 在 `ToolCallingAdvisor` 循环中，位于工具循环之前（`< ToolAdvisor`）的单次记忆或显式单次 RAG 产生的消息会被纳入 `fullTurnHistory`，因此在所有工具后续轮次仍由 `ContextBudgetAdvisor` 完整计数；而位于工具循环内（`ManagedToolLoopAdvisor < order < ContextAssemblyAdvisor`）的默认 RAG（`order = 0`）会在每轮工具回调后重新增强、经 `ContextAssemblyAdvisor` 重建上下文段并由 `ContextBudgetAdvisor` 检查完整输入与裁剪重算。两种合法区间均满足 spec 6.2 约束，所有违规与同序歧义位置一律早期拒绝。

红灯→绿灯与独立探针复验：
- 新增测试（[AdvisorOrderingGovernanceTest.java](../../../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/AdvisorOrderingGovernanceTest.java)，69 用例）：
  - 修复前运行：60/68 失败（4 安装入口 × 6 非法顺序 × 同步/流式、独立预算、记忆违规全部未拦截）。
  - 修复后运行：`Tests run: 69, Failures: 0, Errors: 0, Skipped: 0`（覆盖 4 入口 × 6 非法顺序 × 同步/流式早期拒绝且 `modelCalls=0`；4 入口有效 `order=0` 大文档预算拦截与小文档成功对照；独立 `ContextBudgetAdvisor` 拒绝违规 RAG；同步与流式工具后续轮次验证历史 + 检索 + 可省略段 + 工具结果完整预算、裁剪重算与超限拦截；显式单次 RAG 与默认/违规 `MemoryAdvisor` 校验；楔入 `ToolAdvisor` 与 `ManagedToolLoopAdvisor` 之间拒绝）。
- 独立探针重跑（`python -X utf8 target/agent-composition-review/run_batch_order_probe.py`，exit 0）：
  - 原生 `defaultAdvisors` 与平台 `Builder.advisors` 的 `budget + 1` 与 `budget` 同序共 8 组全部在 `phase=build` 抛 `IllegalArgumentException`，`checked=[]`、`calls=0`；
  - 动态 `configure` 与 `prepare` 的 `budget + 1` 与 `budget` 同序共 8 组全部在进入 Advisor 链前抛 `AgentExecutionException`（root cause `IllegalArgumentException`），`checked=[]`、`calls=0`；
  - 有效 `order = 0` 全部 8 组由预算检查 `2361` 拒绝，`calls=0`；24/24 组零模型绕过。
- 原 F1–F4 探针同步重跑（`run_probe.py` 与 `run_failure_probe.py`，exit 0）：7/7 观察全部继续通过。

### F6：站点仍描述旧的成功终态时序（P2 / RESOLVED）

原缺陷：[execution-hooks.md](../../../site/content/docs/concepts/execution-hooks.md)、[execution-hook-api.md](../../../site/content/docs/reference/execution-hook-api.md)、[request-lifecycle.md](../../../site/content/docs/architecture/request-lifecycle.md) 仍沿用“onComplete 无法保证 Complete 未交付 / 需外层 ConversationSupport 暂存终态”的旧描述，与当前 [AnswerExecutionPipeline.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AnswerExecutionPipeline.java) 与 [ManagedExecutionPipeline.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/ManagedExecutionPipeline.java) 矛盾。

修复实现：
- 统一同步上述 3 篇站点页面，明确当前受管文本执行契约：
  - `answerStream` 的增量 `Delta` 可以先交付给客户端且无法撤回；
  - 最终 `Complete` 由 Executor 暂存，须等正常终结阶段依次完成工具排空、`prepareCompletion`、可选自动历史提交、`onComplete` / `close`、资源完成与成功观测后再交付（同步 `answer` 同理）；
  - 因自动历史先于 `onComplete` / `close` 提交，提交后若 `onComplete` / `close` 失败不会交付成功 `Complete`，但本轮历史可能已落库，调用方需按轮次标识（`find`）对账；
  - 普通自动历史推荐构建期 `ConversationSupport.history(...)`，高级多调用/非文本编排继续使用 `ConversationSupport.execute` / `request`；
  - 任务运行状态与事件批次仍由外层 `TaskRunStreamSupport` 提交；原生响应流（`chatResponseStream`）继续逐片交付，不等同于文本 `Complete`。

## 2. 本轮修复后完整验证证据

1. **定向与模块回归**：
   - `. .\scripts\use-jdk25.ps1; mvn -B -ntp -pl agent-platform-spring-ai -am test "-Dtest=AdvisorOrderingGovernanceTest" "-Dsurefire.failIfNoSpecifiedTests=false"` → exit `0`（68/68 后补单测至 69/69 PASS）
   - `agent-platform-spring-ai` 全量单测 + JaCoCo 覆盖 → exit `0`（`Tests run: 281, Failures: 0, Errors: 0, Skipped: 0`）
   - 独立探针重跑（`run_batch_order_probe.py`、`run_probe.py`、`run_failure_probe.py`）→ exit `0`（24 组顺序矩阵零绕过 + F1–F4 7/7 通过）
2. **代码质量与变异（G6，针对本轮改动核心类）**：
   - `crapper --use-existing-coverage --threshold 10 agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AdvisorCompositionValidator.java` → exit `0`，最高 CRAP **5.0 < 10.0**（0 违规）
   - `dryer --threshold 0.80 agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AdvisorCompositionValidator.java` → exit `0`，`No duplicate candidates found.`
   - `mutator --use-existing-coverage --max-workers 4`（`AdvisorCompositionValidator.java`）→ exit `0`，**`30 / 30` KILLED（100.0%，0 survived，0 uncovered）**
3. **全仓串行回归（G5）**：
   - 九类离线场景：`. .\scripts\use-jdk25.ps1; python -X utf8 scripts/verify-scenarios.py` → exit `0`，9 场景全部 passed，`unique_tests=786`（0 失败/错误/跳过，含两组 Node 测试；报告：`target/scenario-validation/20261212-003718-d08d6e76/result.json`）
   - 全 19 模块 Maven Verify：`. .\scripts\use-jdk25.ps1; mvn -B -ntp verify` → exit `0`，`BUILD SUCCESS`（`Tests run: 2670, Failures: 0, Errors: 0, Skipped: 21`，`spring-javaformat:validate` 全通过）。
   - **明确条件跳过项（共 21 项，均未宣称已执行）**：真实 PostgreSQL 集成测试 15 项、MySQL 1 项、RuoYi 外部服务 3 项、本地 DOCX 文件 1 项、planner fixture 导出开关 1 项。
4. **站点构建、文档与编码防线（G7）**：
   - `python scripts/render_architecture.py --check` → exit `0`（`24 SVG + 11 diagram pages: consistent`）
   - `python scripts/check_docs.py` → exit `0`（0 missing links/anchors/problems）
   - `hugo --source site --gc --minify --baseURL https://fire8862005.github.io/agent-platform/` → exit `0`（146 pages built）
   - `python scripts/check_site.py` → exit `0`（71 html files，0 missing links/anchors）
   - `git diff --check` → exit `0`
   - `encoding_guard.py --check-question-runs` 对本轮全部新增/修改文件扫描通过（exit `0`）。

## 3. 历史修复前审核观察基线留存

修复前 24 组探针（`BatchAdvisorOrderProbe.java`）在 `ContextBudget(200, 10, 0)`（`inputLimit=190`）下的原始观察保留如下，供前后对比：

| 安装入口 | 修复前 `budget + 1`（同步/流式） | 修复前 `budget` 同序（同步/流式） | 修复后 `budget + 1` 与 `budget` 同序（同步/流式） |
| --- | --- | --- | --- |
| 原生 `Builder.defaultAdvisors` | 均成功；预算只检查 1，模型收到 2361，调用 1 次 | build 未拒绝；执行期碰巧拦截 | 均在 `phase=build` 抛 `IllegalArgumentException`，`calls=0` |
| 平台 `Builder.advisors` | 均成功；预算只检查 1，模型收到 2361，调用 1 次 | build 未拒绝；执行期碰巧拦截 | 均在 `phase=build` 抛 `IllegalArgumentException`，`calls=0` |
| `AgentRequest.configure` | 均成功；预算只检查 1，模型收到 2361，调用 1 次 | 均成功；预算只检查 1，模型收到 2361，调用 1 次 | 均在进入 Advisor 链前抛 `AgentExecutionException(IllegalArgumentException)`，`calls=0` |
| `AgentRequest.prepare` | 均成功；预算只检查 1，模型收到 2361，调用 1 次 | 均成功；预算只检查 1，模型收到 2361，调用 1 次 | 均在进入 Advisor 链前抛 `AgentExecutionException(IllegalArgumentException)`，`calls=0` |
