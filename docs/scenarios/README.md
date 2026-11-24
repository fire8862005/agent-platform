# Agent 场景快速上手指南总目录

本目录覆盖平台当前代码已验证支持的全部 **9 类核心 Agent 场景**。每篇指南均严格依据本仓库真实存在的类、方法、配置项和样例源码编写，并显式列出每类场景**当前代码的能力边界与不足**。

## 1. 通用前置条件

所有场景共享以下仓库基线：

- **JDK 25+**（PowerShell 中先执行 `. .\scripts\use-jdk25.ps1`）
- **Spring Boot 4.1.2**、**Spring AI 2.0.2**、**Jackson 3**（`tools.jackson.*`）
- **本地安装框架制品**（外部业务项目引用 `0.2.0-SNAPSHOT` 前在平台仓库根目录执行）：

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -DskipTests install
~~~

## 2. 一图选型：我该创建哪类 Agent？

~~~mermaid
flowchart TD
    S["开始创建业务 Agent"] --> Q1{"需要调用外部系统或数据吗？"}
    Q1 -->|不需要，仅文本/结构化/视觉| S1["01 单轮、结构化与多模态"]
    Q1 -->|需要| Q2{"是只读检索/业务查询，还是有状态变更/审批？"}
    Q2 -->|知识库/文档检索| S5["05 RAG 知识问答与可控发布"]
    Q2 -->|受控只读业务 API / 跨接口组合| S6["06 实时业务只读查询与组合查询"]
    Q2 -->|调用本地方法或既有 HTTP 接口| S3["03 本地工具与既有 HTTP 系统接入"]
    Q2 -->|跨系统 MCP 服务| S9["09 MCP 客户端与独立适配服务"]
    Q2 -->|长任务状态、人工审批或断连恢复| S7["07 有状态任务、审批与断连恢复"]
    S1 --> Q3{"需要多轮记忆 / HTTP SSE / 多 Agent 协作？"}
    S3 --> Q3
    S5 --> Q3
    S6 --> Q3
    S7 --> Q3
    S9 --> Q3
    Q3 -->|对外暴露 HTTP/SSE| S2["02 HTTP 同步与 SSE 安全交付"]
    Q3 -->|多轮记忆或持久聊天历史| S4["04 普通多轮记忆与持久化历史"]
    Q3 -->|主/子 Agent 委派或有界并行| S8["08 多 Agent 委派与有界并行编排"]
~~~

## 3. 9 大场景速查矩阵与代码支持度

| 场景指南 | 必选平台模块 | 真实核心类（代码已实现） | 参考实现 | 当前支持度与主要缺口 |
| --- | --- | --- | --- | --- |
| [01 单轮文本、结构化输出与多模态](01-basic-structured-multimodal.md) | `quick-start-boot-spring-ai` | `AgentDefinition`、`AgentClient`、`AgentRuntime`、`AgentRequest.withImage`、`AgentProperties` | [NativeAgentService.java](../../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java) | 基础完备；缺多厂商故障切换、多模态 Token 估算与成本计费 |
| [02 HTTP 同步与 SSE 安全交付](02-http-sse-delivery.md) | `quick-start-boot-web` | `AgentPublicAnswer`、`AgentSseSupport`、`AgentSseEventMapper`、`AgentHttpExceptionHandler` | [AgentChatController.java](../../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentChatController.java)、[DemoSseEventMapper.java](../../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventMapper.java) | 基础完备；认证、限流与 Markdown 消毒需应用侧自配 |
| [03 本地工具与既有 HTTP 系统接入](03-local-and-http-tools.md) | `quick-start-boot-spring-ai` | `AgentToolGroupRegistry`、`AgentToolGroupResolver`、`GuardedToolCallback`、`ToolResultPolicy` | [LocalCustomerTool.java](../../samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local/LocalCustomerTool.java)、[RemoteCustomerClient.java](../../samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote/RemoteCustomerClient.java) | 工具治理完备；无内置 RBAC 引擎，外部写副作用不可回滚 |
| [04 普通多轮记忆与持久化聊天历史](04-conversations-and-history.md) | `quick-start-boot-spring-ai`（+ 应用 JDBC） | `AgentConversations`、`StructuredDigests` | [PersistentConversation.java](../../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PersistentConversation.java)、[JdbcMdsConversationStore.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/JdbcMdsConversationStore.java) | 仅键派生在框架层；历史库/删除/保留/CAS 仍在样例层未下沉为通用模块 |
| [05 RAG 知识问答与可控知识库发布](05-rag-knowledge-qa.md) | `quick-start-boot-spring-ai` + `spring-ai-rag` | `RetrievalEvidenceQueryAugmenter`、`ContextBudgetAdvisor`、`AgentContextSupport` | [CustomerSupportAgent.java](../../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportAgent.java)、[PgKnowledgeLibrary.java](../../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java) | 证据与预算在框架层；文档分块、pgvector 发布管理仍在样例层 |
| [06 实时业务只读查询与组合查询](06-readonly-business-query.md) | `quick-start-boot-core` + `quick-start-boot-identity` | `OidcAgentIdentityResolver`、`OidcBusinessSessions`、`BusinessQueryCatalog`、`BusinessQueryPlanExecutor`、`AgentQueryResult` | [MdsAssistant.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java)、[MdsQueries.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) | 机制完整；缺框架级目录观察回调，租约依赖 Servlet `HttpSession` |
| [07 有状态任务、人工审批与断连恢复](07-task-state-approval-recovery.md) | `quick-start-boot-agent-task-state`（+ `web`） | `TaskAgentSupport`、`JdbcTaskStateStore`、`JdbcTaskRunStore`、`TaskStatePatchToolSupport`、`TaskOperationExecutor`、`TaskRunStreamSupport`、`TaskRunSseSupport` | [LegalCaseAgent.java](../../samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java)、[BookingAssistantService.java](../../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) | 单进程恢复完备；不保证跨 Store 原子事务，无跨进程崩溃自动续跑 |
| [08 多 Agent 委派与有界并行编排](08-multi-agent-delegation.md) | `quick-start-boot-spring-ai` + `quick-start-boot-core` | `AgentDelegationTool`、`AgentRequestContext`、`AgentChildFailureMode`、`AgentChildResult`、`AgentExecutionScope`、`BoundedExecutionLoop` | [ResearchHandoff.java](../../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/ResearchHandoff.java) | 进程内受控委派完备；无跨进程持久化 DAG，交接校验需业务自写 |
| [09 MCP 工具接入与独立业务 MCP 适配](09-mcp-client-and-adapter.md) | `quick-start-boot-agent-mcp-client` / `quick-start-boot-mcp-adapter` | `McpAgentTools`、`McpTokenResolver`、`McpClientFactory`、`BusinessCredentials`、`HttpBusinessCredentialResolver` | [RuoyiDepartmentTools.java](../../samples/ruoyi-mcp-adapter/src/main/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiDepartmentTools.java) | Streamable HTTP/Bearer 完备；仅默认同步 Client，无内置 OAuth2 Token Exchange 与连接池 |

## 4. 延伸阅读

- [平台架构总览](../architecture.md)：模块依赖图、执行时序与安全信任边界
- [执行生命周期与业务钩子指南](../execution-hooks.md)：6 类业务钩子、真实接入实例、流式落库策略与已知边界
- [平台快速开始](../api-quickstart.md)：最小环境验证与基础接入路径
- [公共身份与查询结果模块](../identity-and-query-result.md)：OIDC 身份、下游会话租约与只读查询契约
- [后续事项跟踪](../todo.md)：仓库当前未完成事项与待决策能力
