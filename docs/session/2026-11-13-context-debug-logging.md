# 上下文、预算与状态补丁调试日志

## 范围

在新版分支 `codex/upgrade-spring-boot-4-spring-ai-2` 的框架源代码补充 DEBUG 埋点，供 RuoYi Agent Local 及其他接入方复用。保留工作区原有订票、法律样例及测试改动，不提交、不改旧维护分支。

## 改动

- `ContextAssemblyAdvisor` 记录装配开始、结束，各来源加载、跳过、失败，以及字符数、消息数、优先级和耗时。
- `ContextBudgetAdvisor` 记录无效输出配置、估算输入、可省略段、逐段省略和最终决策。既有必保留段、估算器、观察回调和超限拒绝行为保持原契约。
- 包内 `ContextDiagnostics` 提供可选执行关联及段 ID 的有界单行输出；无平台执行上下文的普通 ChatClient 记为 `unmanaged`。
- `TaskStatePatchAccess` 关联 executionId 和 taskId；协调器记录观察版本、最新版本、通过、显式 rebase、澄清、拒绝、冲突及失败。CAS 仍只尝试一次，不自动重审、重试。
- `RetrievalEvidenceQueryAugmenter` 在增强成功且来源全部映射、写入后记录数量。保留映射失败时不部分写入的既有语义。
- 不输出业务正文、状态或补丁值、问题、原因和来源 metadata；异常不传给日志后端，只记录类型。段 ID 与任务 ID 的控制字符替换为下划线，段 ID 输出上限为 128 字符。
- 更新 `docs/runtime-context-events.md`，说明日志前缀、关联方式、估算值与真实计费的区别。

## 验证与接入

1. 使用 Corretto 22 运行订票、法律及其依赖模块的格式化与 verify，全部通过；日志为 `target/context-debug-verify.log`。
2. 新增 8 项日志边界验证，覆盖同步与流式、Advisor 与托管 ToolContext 的执行关联、普通 ChatClient、失败原异常传播、预算拒绝、RAG 来源和状态审查结果的正文隔离、ID 换行规整。初始测试将上下文放入 ChatClient 原生工具参数，未经过平台托管接线，关联断言失败；改为实际 Runtime 使用的 `ManagedToolsAdvisor` 后通过，未为测试改变框架工具语义。
3. `mvn -s target/spring-upgrade/settings.xml -B -ntp -pl agent-platform-task-state -am spring-javaformat:apply verify` 通过：Spring AI 22 项、task-state 39 项；前一步订票 23 项、法律 3 项，共 87 项，0 失败、0 错误、0 跳过。日志为 `target/context-debug-privacy-verify.log`。
4. 对相同两个样例及依赖模块执行 `-DskipTests install`，安装到已有 `D:/m2` 本地仓库，格式检查通过；日志为 `target/context-debug-install.log`。无需额外启动服务；IDEA 的 RuoYi Agent Local 重启后加载新版依赖，继续使用原有平台包 DEBUG 配置和文件 Appender。
