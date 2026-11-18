# 可恢复任务交互与事件续传

> 历史记录：文中订票字段关键词规范化和 `ConstraintPatch` 直接由模型提交的描述已由 2026-11-17 的结构化 `ConstraintProposal` 重构替代。

## 目标与边界

为常见业务 Agent 补足跨进程等待用户输入/审批、恢复任务状态和按游标续传进度事件的可选框架协议。模型/工具调用仍由应用显式启动；本功能不恢复进程崩溃时在途的模型或工具执行，不提供调度队列、租约、定时唤醒、审批授权策略、可靠事件投递或外部副作用补偿。

## 实现

- 新增 `TaskRunStore<S>`、`TaskRunSnapshot`、`TaskRunCommand`、`TaskRunStatus`、`TaskRunInteraction` 与 `TaskRunEvent`，将应用任务 DTO、状态、待处理交互、单调事件游标和幂等事件 ID 建模为通用边界。
- 新增 `JdbcTaskRunStore<S>`。状态 CAS 与追加事件位于同一 JDBC 事务；版本冲突和非法状态跳转被拒绝；同一 `eventId` 和相同请求内容的并发重试返回相同快照，复用 ID 提交不同内容被拒绝。
- 扩展 `task-state-schema.sql` 的 H2 参考 DDL，包含任务运行表和事件表；生产数据库迁移仍由应用管理。
- 更新 task-state 接入说明和能力路线。输入答复的业务校验、审批人身份与决定、认证后恢复调用、SSE/HTTP 事件协议和数据保留由应用负责。

## 操作日志

1. 读取最新任务状态实现记录、能力路线和 task-state/booking/legal 接线；检查工作区后保留已有未跟踪 `.codegraph/`、`.metrics/` 与 `target-platform-install.log`。
2. 先写 3 个 JDBC 行为测试并运行，预期得到新 API 缺失的编译失败；补齐领域记录、状态跳转、JDBC 事务和参考 DDL。
3. 增加审批恢复、并发版本竞争、相同事件的并发幂等、重复建任务、owner 隔离、游标回放及非法 eventId/状态边界测试；新功能共 6 项通过。
4. 使用 H2 内存数据库测试同进程重建 Store；既有 `JdbcTaskStateStoreTest` 保持文件数据库的磁盘恢复覆盖。
5. 修改 README 和 `docs/agent-capabilities.md`，注明该能力不承接运行中 LLM/tool 的断点恢复，也不替代工作流调度。
6. Maven 使用 Corretto 22 与项目缓存 settings 验证；JUnit 临时目录和 JDK 资源清理在受限用户 Temp 路径失败，最终将 Surefire `java.io.tmpdir` 指向仓库 `target/junit-tmp` 后，task-state、booking-agent、legal-agent 及依赖模块 `verify` 全部通过，格式检查通过。
7. CRAP 与 Dryer 的 Java Tree-sitter 初始化先被本地缓存权限拒绝；提升权限后下载仍因远端连接拒绝而失败。Mutator 扫描因指定分析根目录未包含源码而没有选中源文件，未将质量工具报告成通过。报告产物仅尝试写入 `target/task-run-quality/`。
8. 对本轮 Java、SQL 和中文文档运行全局 `encoding_guard --check-question-runs`，`git diff --check`；查看暂存/非暂存文件清单。未执行真实 LLM 或生产数据库联调。
9. 等待全仓 reactor `verify` 完成并确认 14 个模块均为 `SUCCESS`；复核本轮 12 个文件的编码守卫结果、`git diff --check` 和暂存区清单，未暂存文件仅为本轮功能文件及工作区原有未跟踪产物。

## 验证证据与剩余工作

- `mvn -s target/spring-upgrade/settings.xml -o -pl agent-platform-task-state,samples/booking-agent,samples/legal-agent -am '-Dmaven.compiler.proc=none' '-Dmaven.compiler.useIncrementalCompilation=false' '-DargLine=-Djava.io.tmpdir=D:/code/ai/agent-platform/target/junit-tmp' verify`：6 个 reactor 模块成功；task-state 45 项、booking-agent 23 项、legal-agent 3 项测试通过，格式检查通过。
- 全仓 reactor `verify`：14 个模块成功，最终 `BUILD SUCCESS`。
- `python C:\Users\roggie\.codex\tools\encoding_guard\encoding_guard.py --check-question-runs <本轮 12 个文件>`：12 个文件均通过；`git diff --check` 通过，暂存区为空。
- 实际数据库语法目前仅由 H2 验证；PostgreSQL/MySQL DDL 和事件负载保留/清理策略需按部署确认。
- 下一步可在 booking-agent 样例接入该协议，再评估跨进程调度/租约、HTTP 输入与审批适配、SSE Last-Event-ID 续传；真实模型离线质量回归仍由应用提供数据集和评分器。

## 续作记录

1. 复核 booking-agent 的 `BookingRunFlow` 接线和已有变异快照；补充等待审批时拒绝再次收集输入、错误交互类型和终态重复完成的行为断言，针对已有 `requestInput` 与 `requirePending` 变异幸存风险。
2. 使用 Corretto 22 执行 `agent-platform-task-state`、`samples/booking-agent` 及依赖模块的定向 `verify`；task-state 6 项、booking flow 4 项测试通过，Spring Java Format 通过。
3. 按用户提供的本地工具环境调用 CRAP、Dryer 和 Mutator。工具包已安装，但 Java grammar 缓存为空，初始化访问 GitHub 被拒绝（WinSock 10061）；独立输出目录和日志位于 `target/task-run-quality/`，因此没有把旧 `.metrics/` 快照当作本轮结果。
4. 对本轮 17 个 Java、SQL、Markdown 文件运行 `encoding_guard --check-question-runs`，全部通过；`git diff --check` 及工作区状态已复核。未提交，也未改动不可变历史数据仓。

## 本轮续作验证

1. 用 Corretto 22 重跑 demo、booking-agent 与 task-state 相关测试；首次路径断言在 Windows 不存在目标文件时触发 AssertJ `Path.endsWith(Path)` 的解析错误，改为字符串后缀断言后，demo 4 项与 booking 11 项全部通过。
2. 运行 Spring Java Format；先修复 booking 样例 3 个文件，再修复 demo 新增 5 个 Java 文件，最终全仓 14 个模块 `verify` 成功，构建日志保存在 `target/task-run-quality/full-verify.log`。
3. 执行 `node --check`、`git diff --check` 和全局 `encoding_guard --check-question-runs`；27 个文本文件通过，3 个前端资源虽按工具规则跳过文本扫描，但另行确认均为有效 UTF-8 且无 NUL 字节，JavaScript 语法检查通过。
4. 按用户指定路径执行 CRAP、Dryer、Mutator。工具帮助可用；Java/JavaScript Tree-sitter grammar 初始化访问 GitHub 被 WinSock 10061 拒绝，CRAP/Dryer/Mutator 未形成可用指标，未把失败当作质量通过，输出均隔离在 `target/task-run-quality/`。
5. 启动本轮 `quick-start-boot-demo-app-0.2.0-SNAPSHOT.jar` 做 HTTP 冒烟：首页、`/assistant/app.js`、`/assistant/app.css` 返回 200；页面表单仅含一个自然语言 textarea；`/api/booking/task` 返回 `WAITING_FOR_INPUT/DRAFT`；SSE `Last-Event-ID: 2` 只续传游标 3。Codex 浏览器预览请求已排队，CSS 有 1180/980/760px 响应式断点；未执行真实模型调用或提交自然语言消息。

## 本轮可行优化

1. 基于现有自然语言 UI 补任务快照与事件的 12 秒轮询；页面隐藏或消息处理中不重复发起同步，重新切回页面时立即续传，保留 Last-Event-ID 游标并兼容浏览器禁用 localStorage。
2. 移动导航增加遮罩、`aria-expanded`/`aria-controls` 同步、首项焦点和 Escape 关闭；将状态标签从“实时”改为“自动同步”，与实际轮询行为一致。
3. 更新 task-state、web、booking、legal 和能力路线文档，分别说明通用持久化/SSE 接线、认证主体由应用解析、业务规则由样例保留；新增法律案件流程作为第二个复用样例。
4. 本轮仅执行 JS 语法、Java 格式、Maven 定向/全仓验证、HTTP 冒烟、差异和编码检查；按用户要求不运行 CRAP、Dryer、Mutator 或真实模型回归。
5. 对 task-state、web、booking、demo、legal 新增 Java 统一执行 Spring Java Format；修复校验指出的格式问题。最终 Corretto 22 定向 reactor（11 个模块）`verify` 全部成功：task-state 45 项、web 17 项、booking 29 项、demo-app 418 项、legal-agent 5 项测试通过，包含法律案件状态恢复测试。
6. `node --check`、`git diff --check` 及本轮 17 个 Java/Markdown 文件的 `encoding_guard --check-question-runs` 通过；HTML/CSS/JS 资源由守卫按资源类型跳过，另行检查 UTF-8 与 NUL 字节。演示服务 jar 曾被之前启动的 PID 50496 占用，确认命令行归属本仓 demo 后停止，再完成打包。HTTP 冒烟：首页、JS、CSS 均返回 200，表单仅含一个 textarea，任务返回 `WAITING_FOR_INPUT/DRAFT`，`Last-Event-ID: 2` 返回事件游标 3；预览已排队到 Codex 面板，未提交真实模型消息。
7. 首次 HTTP 冒烟后补了首次同步失败提示，再次以 `-DskipTests package` 重打包并重启 demo；二次确认首页仅一个自然语言 textarea，服务端 JS 已含最终离线提示，任务与 SSE 游标响应保持正确。demo 服务保留运行在 `127.0.0.1:18180` 供预览查看。

## 2026-11-17 相对日期接线

1. 复核订票 Agent 的补丁链路；发现工具 Schema 只接受具体 `LocalDate`，而 Agent 系统上下文未提供当前日期/时区，模型无法稳定解释“下周五”。
2. 先新增端到端行为测试，固定 `2030-01-01`/`UTC`，要求模型依据上下文生成 `2030-01-11` 和 `2200.00`；测试先因缺少时钟构造器编译失败。
3. 为 `BookingAgent` 增加可注入 `Clock` 构造器，向模型提供当前日期/时区和相对日期转换约束；保留默认 UTC 构造器，业务校验仍在 `BookingService`。
4. `BookingAgentTest` 7 项全部通过。该改动属于 booking 样例的 Agent 接线，不新增框架级日期语义；相对日期由业务字段 normalizer 按需处理，模型仍负责识别修改意图并生成字段级提议，业务服务负责拒绝不合法结果。

## 2026-11-17 最终复核

1. 按 `ub-mode` 先确认行为测试再验证实现；`BookingAgentTest` 的相对日期场景固定当前日期 `2030-01-01` 和时区 `UTC`，模型生成 `2030-01-11` 后，补丁审核器接受日期与 `2200.00` 预算并持久化。
2. 使用 Corretto 22 执行 `samples/booking-agent,agent-platform-demo-app` 及依赖模块的 `verify`；订票样例 30 项、demo-app 418 项及其余 reactor 模块全部通过，最终 `BUILD SUCCESS`。
3. 该能力已在订票业务 Agent 中支持：相对日期理解由模型完成，`BookingAgent` 提供可信当前日期/时区上下文，`BookingPatchTool` 接收具体 `ConstraintPatch`，`BookingService` 负责业务校验；框架不承担订票语义解析。

## 2026-11-17 Ollama 联调修复

1. 使用 Docker 中的 `ollama-standalone-container`（`qwen3:1.7b`）提交“把出发日期改到下周五，预算提高到 2200 元。”；首次真实调用虽成功调用补丁工具，但生成了错误日期 `2026-12-15`，证明小模型仅依赖 system prompt 的日历提示不稳定。
2. 先补充 `BookingAgentTest.relativeDateMessageCarriesCanonicalDateHintForTheModelTurn` 行为测试，再在订票 Agent 消息适配层对已约定的“下周五”“本周五”按注入 `Clock` 规范化为具体 ISO 日期，同时保留日期语义提示；未把日期解析下沉到框架或 task-state。
3. 定向 `BookingAgentTest` 8 项通过；清理旧 demo 构建产物后重新运行完整 reactor package，并检查 fat jar 内嵌 booking jar 与最新模块哈希一致。
4. 重启 demo 并再次使用 Docker Ollama 复测同一自然语言消息：`amend_booking_constraints` 成功，任务版本从 0 更新到 1，日期持久化为当前日期（2026-11-17）下一个自然周周五 `2026-11-27`，预算为 `2200.00`；SSE 任务事件和服务端快照均保持可读。

## 2026-11-17 最终验证与质量工具

1. 重新构建包含最新 booking 依赖的 demo fat jar；清理旧 demo `target` 后使用完整 reactor `package`，检查 `BOOT-INF/lib/quick-start-boot-booking-sample-0.2.0-SNAPSHOT.jar` 与模块 jar SHA-256 一致。
2. 相关 reactor `verify` 通过：task-state 45 项、web 17 项、demo-app 418 项及 booking-agent 测试全部通过，最终 `BUILD SUCCESS`；测试日志保存在 `target/task-run-quality/final-verify.log`。
3. HTTP 冒烟：首页、`/assistant/app.js`、`/assistant/app.css` 均返回 200；从 `Last-Event-ID: 5` 请求 `/api/booking/events` 正确续传事件 6。`node --check`、`git diff --check` 和本轮修改文件的 `encoding_guard --check-question-runs` 通过。
4. 按用户指定目录调用 CRAP/Dryer 的 Python CLI；工具依赖可加载，但 Java Tree-sitter grammar 需要访问 GitHub manifest，网络超时，未形成 CRAP/Dry 指标，结果未声明为通过。输出与错误日志隔离在 `target/task-run-quality/`。

## 2026-11-17 认证适配与日期提示复核

1. 复核认证边界：框架不绑定 Spring Security、Sa-Token 或具体身份中心；`TaskOwnerResolver`/`TaskAccessAuthorizer` 可由 Sa-Token `StpUtil`、自建 `AuthContext`、Session 或网关主体实现，业务服务也可直接使用认证服务返回的 `TaskKey`。
2. 按行为测试先行修改 `BookingAgentTest`，确认系统提示不再依赖“本周五/下周五”的具体日期字面量；随后移除 `currentWeekFriday`、`nextWeekFriday` 字段，保留可信当前日期/时区和通用自然周规则，具体日期仅由消息适配层按 `Clock` 规范化。
3. 订票相关 reactor `verify` 通过：33 项测试无失败；`git diff --check` 与本轮 4 个文件的 `encoding_guard --check-question-runs` 通过。

## 2026-11-17 中间件、离线日期评测与认证复核

1. 删除并核对本次订票/demo 使用的 `agent-platform-ruoyi-sample-redis-1`、`agent-platform-ruoyi-sample-mysql-1`；当前框架主链路只使用 Ollama 和 H2，不依赖 Redis/MySQL。Docker 中已存在的 `quick-redis`、`quick-postgres` 是独立的 stopped 服务，未被本次链路误启动；可选 RuoYi Compose 仍仅作为单独联调夹具。
2. 复核 `relative-date-eval.json` 离线数据集，覆盖今天/明天/后天、本周/下周/下下周各工作日、周末别名、两周后、本月底和下月边界；`RelativeDateHintsTest` 按固定时钟逐条验证规范化结果，业务 Agent 再把结果交给模型生成 `ConstraintPatch`。
3. 复核认证接入：`TaskOwnerResolver` 将已认证 `Principal` 映射为服务端生成的 `TaskKey`，`TaskAccessAuthorizer` 在任务读取/修改前接入现有 ACL。框架不登录、不验证 JWT、不替业务决定租户策略；生产应用可用 Spring Security、Session 或网关主体实现同一 SPI，并在数据库和副作用入口重复校验。
4. 全仓 reactor `verify` 最终 `BUILD SUCCESS`；`git diff --check` 和本轮修改文件的 `encoding_guard --check-question-runs` 通过。`encoding_guard` 使用 `C:\Users\roggie\.codex\tools\encoding_guard\encoding_guard.py`，本轮检查 23 个文件。

## 2026-11-17 流式展示与交互事件边界

1. 先增加 Web SSE 和 demo 业务行为断言：普通 `Delta` 默认携带 `PLAIN_TEXT`，订票一轮结束后产生独立的 `InteractionRequested`；测试在协议实现前因缺少格式和交互类型失败。
2. 框架新增 `AgentContentFormat`、`AgentRequest.contentFormat` 和 `AgentStreamEvent.InteractionRequested`，业务选择的格式随 `Delta` 传到默认 SSE；payload 增加 `format` 和安全的 `interaction` 投影，并保留旧构造器兼容既有调用方。
3. 订票业务在持久化 `WAITING_FOR_INPUT` 后发出 `CLARIFICATION` 交互事件；框架只负责通用事件传输，日期含义、澄清文案和等待时机仍由 Booking Agent/BookingRunFlow 决定。
4. 前端新增 `interaction` 分支和交互标识；普通文本仍使用 `textContent`，只有 payload 明确声明 `MARKDOWN` 时才渲染受限的 http(s) 链接、粗体和行内代码，避免把模型文本直接写入 HTML。
5. 定向 `AgentSseSupportTest` 13 项、`AgentRuntimeTest` 10 项和 `BookingAssistantServiceTest` 1 项通过；随后全仓 14 模块 `verify` 通过，`node --check`、`git diff --check` 和本轮文件的 `encoding_guard --check-question-runs` 通过。CRAP、Dryer、Mutator 已按本地工具包执行扫描，但 Java Tree-sitter 依赖 `tree_sitter_language_pack` 在本地环境缺失，三项没有形成可用质量指标，日志保留在 `target/task-run-quality/`。
