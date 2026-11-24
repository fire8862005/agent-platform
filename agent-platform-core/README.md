# 平台核心抽象（`agent-platform-core`）

`org.dw:quick-start-boot-core` 零依赖 Spring AI 与 Spring 容器，提供跨模块复用的纯 Java 核心契约：

- **执行关联与事件**：`ExecutionContext`、`ExecutionMetadata`、`AgentExecutionEvent`、`ExecutionEventSink`
- **请求内证据轨迹**：`EvidenceRecord`、`ToolEvidence`、`RetrievalSource`、`EvidenceTrace`（线程安全收集；`SUCCEEDED` 仅代表操作正常结束，不替代业务成功判断或事实核验）
- **有界续传与摘要工具**：`BoundedExecutionLoop`（有界顺序续传循环）、`StructuredDigests`（防边界碰撞的长度前缀 SHA-256 摘要）
- **结构化只读查询协议**：`AgentQueryResult<T>`、`BusinessQueryCatalog<C>`、`BusinessQueryPlanExecutor<C>`

接入指南见 [场景 06：实时业务只读查询](../docs/scenarios/06-readonly-business-query.md) 与 [公共身份与查询结果模块](../docs/identity-and-query-result.md)。
