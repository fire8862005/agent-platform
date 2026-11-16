# 上下文超限缩减扩展点

## 目标

按“短窗口和结构化状态优先、自动摘要可选”的决定完善 agent-platform。预算正常时不增加裁剪或摘要成本；超限后的行为由应用显式选择。

## 操作记录

1. 检查当前分支与工作区，保留已有的上下文/状态日志修改、订票和法律样例改动以及未跟踪文件；通过 CodeGraph 确认 `ContextBudgetAdvisor` 的调用范围，并阅读此前统一上下文和任务状态实现记录。
2. 复核现有机制：`ContextAssemblyAdvisor` 每轮装配来源；`ContextBudgetAdvisor` 对最终 Prompt 估算、移除应用显式标记可省略的段，并在仍超限时拒绝；任务状态补丁已有通用 reviewer 与 CAS。本次不重复添加事实更新机制，也不新增默认摘要器。
3. 先增加行为测试并确认因 `withOverflowReducer` API 不存在而无法编译，再为 `ContextBudgetAdvisor` 增加显式启用的 `ContextOverflowReducer` 和不可变 `ContextOverflowRequest`。缩减器仅在可省略段处理后仍超限时调用一次；重新估算后仍超限则拒绝；启用缩减器仍保留原 Token 选项和决策观察器。
4. 在预算文档和能力说明中记录处理顺序、当前模型调用链同步执行、工具循环的后续轮次会重新预算、摘要成本与持久化/并发职责由应用承担。框架不内置额外 LLM 调用。
5. 定向测试覆盖同步/流式、预算足够时不调用缩减器、可省略段先处理、保留当前用户消息、缩减后仍超限拒绝及请求不可变。Corretto 22 下 `ContextBudgetAdvisorTest` 和 `ContextDebugLoggingTest` 共 22 项通过。
6. 对最终源码运行完整 `mvn verify`，14 个 reactor 模块全部成功，包含 task-state、订票和法律 Agent；Spring Java Format 检查通过。全局 `encoding_guard --check-question-runs` 对本次 6 个 Java/Markdown 文件通过，`git diff --check` 通过。
7. Crapper/Dryer 需要联网下载缺失的 Java Tree-sitter grammar，本机连接被拒绝，无法运行；Mutator 扫描受其隔离 root 参数影响未选中仓库文件，因此未据此声称质量分析通过。没有覆盖或清理既有 `.metrics/` 文件。
8. 未提交。原有工作区修改保持保留。

## 边界

- 业务决定哪些旧消息可以缩减；框架只保护本轮最新的 `UserMessage`，不会判断业务必需约束或任意工具往返的语义。
- 缩减器不得破坏系统约束、结构化状态和完整工具调用/响应轮次；调用方须依据领域策略实现并测试。
- 若缩减器内部调用 LLM，会增加延迟与费用，并需自行处理幂等、并发、失败、持久化与避免递归调用。
- 摘要不是权威任务状态，也不替代 RAG；预算治理只约束单次模型输入，不保证精确 Token 计费。
