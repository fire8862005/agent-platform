---
title: "场景选型全表"
description: "九类场景的依赖矩阵、真实类名与验证入口。"
weight: 20
---

本目录覆盖平台当前代码已验证支持的全部 **9 类核心 Agent 场景**。各指南按本仓库的类、方法、配置项和样例说明接入，并显式列出每类场景**当前代码的能力边界与不足**。

框架按真实业务场景的复杂度选择机制：简单问答与结构化输出 → 受控单项工具 / 查询 → 固定多步组合 → 多轮 / RAG → 状态任务与人工确认 → 受控多 Agent 协作。这是选型顺序，各类可独立接入；固定查询足够时直接使用固定计划，长任务或协作场景才引入对应机制。HTTP/SSE、会话与 MCP 根据入口和交付需求组合使用。

后续开发沿“框架场景支持”和“MDS 单项 / 固定组合覆盖”两条主线推进，批次、缺口和完成状态只在 [TODO](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md#框架按场景复杂度推进)维护。本文描述已实现支持度，不将目录列出的能力边界全部视为立即建设项，也不把后续工作统一留待用户重新提出需求。

## 接入时的最小选择与职责

按业务问题选择最少的机制，不要求从头实现所有层级。HTTP/SSE 是交付方式，MCP 是工具接入方式，可与所选场景组合，不必先做多 Agent。

| 业务复杂度 | 首选入口 | 业务方主要提供 | 先验证什么 |
| --- | --- | --- | --- |
| 单次问答、结构化结果 | [01](/docs/scenarios/01-basic-structured-multimodal/)：AgentClientFactory + AgentClient | Prompt、输出 DTO 或严格转换器、模型配置 | 调用、解析失败与超时结果 |
| 单个工具或业务查询 | [03](/docs/scenarios/03-local-and-http-tools/) / [06](/docs/scenarios/06-readonly-business-query/)：工具回调或 BusinessQueryCatalog | 工具/查询实现、参数契约、授权规则与结果投影 | 输入校验、授权前后调用及失败行为 |
| 固定多步业务组合 | [06](/docs/scenarios/06-readonly-business-query/)：BusinessQueryPlanExecutor | 固定依赖、关联键、结果组装与整单预算 | 短路、子步骤失败、调用数与时间预算 |
| 多轮、知识问答 | [04](/docs/scenarios/04-conversations-and-history/) / [05](/docs/scenarios/05-rag-knowledge-qa/)：会话与 RAG 机制 | 会话归属、存储/资料与访问规则 | 历史隔离、检索及来源边界 |
| 长任务、人工确认、外部操作 | [07](/docs/scenarios/07-task-state-approval-recovery/)：task-state | 领域状态、审批规则、外部操作与幂等语义 | 并发、重复确认、失败与恢复 |
| 确需分工的多 Agent 任务 | [08](/docs/scenarios/08-multi-agent-delegation/)：委派与有界并行 | Agent 分工、交接数据、预算与失败策略 | 上下文/凭据隔离、预算继承和失败传播 |

接入验收分开记录：**框架与业务契约**用确定性模型、固定提案和受控下游检查；**真实身份与业务数据**用对应环境独立联调；**模型理解效果**按需评测和优化。模型合法提案仍可能选错目标，框架不承诺语义零误判；结构校验、授权、范围、预算和副作用规则仍须确定执行。真实模型准确率不阻塞下一类场景或下一批业务 API 的开发。

先按[快速开始](/docs/start/quickstart/#1-验证接入)运行无需模型服务的接入验证，再进入对应指南。各篇指南提供最小依赖、可调用样例、业务接入点、失败处理和验证步骤，并说明能力边界。

## 全场景离线验收

在仓库根目录运行以下命令，一次覆盖九类场景。Python 3 和 Node.js 只用于仓库验收，不是业务接入的运行时依赖。

~~~powershell
. .\scripts\use-jdk25.ps1
python scripts/verify-scenarios.py
# 只查看清单或选择场景；多个 ID 仍合并为一次 Maven reactor
python scripts/verify-scenarios.py --list
python scripts/verify-scenarios.py 07 09
~~~

[验收清单](https://github.com/fire8862005/agent-platform/blob/main/scripts/scenarios.json)只保存现有测试源码路径，入口据此派生模块、完整类名和报告位置。默认 Maven 离线运行；首次缺少缓存时显式加 `--online`。清单不包含真实模型、真实 MDS / 若依 / PostgreSQL 环境的条件集成测试；HTTP/MCP、H2 与确定性模型均在本机受控运行。

每轮结果写入独立的 `target/scenario-validation/<run-id>/`：包含 Maven 日志、Java / Node JUnit 报告快照及 `result.json`。漏报告、旧报告、零用例、失败、错误、跳过或进程非零退出都判失败；同一套件被多类场景复用时只运行一次，按场景分别展示，汇总使用去重后的 `unique_tests`。入口会拒绝第二个并发验收进程；由于 Maven 仍使用各模块的 `target`，不要同时启动其他 Maven 构建。异常中断时先确认原进程已退出，再移除提示的锁目录。

单篇指南保留定向排查命令；其中 `-Dtest` 与 `-am` 组合时，依赖模块可能没有同名测试，需使用 `-Dsurefire.failIfNoSpecifiedTests=false`。这只允许依赖模块没有匹配测试，不能证明目标测试确实执行；成组入口另行校验每个选中套件的当轮报告。

### 成功、失败行为与业务复用

以下是场景接入验收，不代替真实业务数据或真实模型效果验收。最小依赖、业务接口/配置与调用代码见下方入口表及各类指南；具体测试集合以清单为准。

| 场景 | 直接复用的业务入口 / 样例 | 成功行为 | 必须拒绝或恢复的行为 |
| --- | --- | --- | --- |
| [01](/docs/scenarios/01-basic-structured-multimodal/) | app 的 Runtime / Native 示例；业务提供 Prompt、DTO 和模型配置 | 按 Agent ID 调用、原生响应、结构化 DTO、PNG/JPEG 输入 | 非法输入不启动模型；转换失败、超时进入失败生命周期，不提交迟到结果 |
| [02](/docs/scenarios/02-http-sse-delivery/) | app 的 HTTP / 自定义 SSE 示例；业务提供公开投影 | JSON / SSE 交付、流式增量及完成事件 | 非法请求在开流前拒绝；工具或模型失败不发成功完成，不泄漏上游正文 |
| [03](/docs/scenarios/03-local-and-http-tools/) | Local / Remote Customer 与 Support HTTP 示例；业务提供工具实现及授权 | 本地工具和受控 HTTP 工具回填模型 | 工具白名单、参数、预算及输出边界拒绝；下游错误脱敏 |
| [04](/docs/scenarios/04-conversations-and-history/) | Context RAG / Persistent Support / MDS 会话；业务提供会话归属和 Store | 多轮跟进、持久历史、版本提交 | 主体隔离、并发提交冲突；取消或失败不写成功历史 |
| [05](/docs/scenarios/05-rag-knowledge-qa/) | Customer Support / Context RAG；业务提供资料、检索与访问规则 | 授权检索、引用投影、持久多轮与 SSE 组合 | 空授权检索先于模型拒绝；错误引用、上下文超预算及提交失败不发成功完成 |
| [06](/docs/scenarios/06-readonly-business-query/) | MDS LRCP→EDC、Route→Step、CPO→LRCP/EDC、CN 影响面 | 单项及固定依赖计划、受控结果投影 | 参数/能力/身份先校验；父缺失短路，子失败整单失败，范围和预算不由模型扩大 |
| [07](/docs/scenarios/07-task-state-approval-recovery/) | Legal 与 Booking；业务提供领域状态、审批及外部操作语义 | 任务 CAS、人工交互、审批、事件游标回放和幂等操作 | 过期/重复/越权确认拒绝；断连排空工具，不确定回执按幂等键核对 |
| [08](/docs/scenarios/08-multi-agent-delegation/) | Research Handoff 与 app 并行示例；业务提供交接 DTO 与预算 | 结构化委派、有界并行及共享父预算 | 非法交接拒绝，子任务隔离上下文/记忆，继承期限与工具预算，失败可控传播 |
| [09](/docs/scenarios/09-mcp-client-and-adapter/) | 若依独立适配与 MDS MCP 切片；业务提供 Token / Credential Resolver 和 scope | Streamable HTTP、白名单工具、每主体业务凭据和公开投影 | audience/scope、跨主体及过期凭据拒绝；远端错误脱敏，完成/失败/取消释放资源 |

以上接入均直接复用既有机制。新增业务的领域字段、权限、审批含义与组合规则继续由业务实现；尚无实证需要的新公共机制保持待评估。各指南的能力边界继续有效，包括 provider 故障切换、跨进程持久化编排/自动续跑、跨 Store 原子事务、真实资料质量与业务成本/告警规则。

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
| [01 单轮文本、结构化输出与多模态](/docs/scenarios/01-basic-structured-multimodal/) | `quick-start-boot-spring-ai` | `AgentClientFactory`、`AgentClient`、`AgentRuntime`、`AgentRequest.withImage`、`AgentProperties` | [NativeAgentService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java) | 基础完备；缺多厂商故障切换、多模态 Token 估算与成本计费 |
| [02 HTTP 同步与 SSE 安全交付](/docs/scenarios/02-http-sse-delivery/) | `quick-start-boot-web` | `AgentPublicAnswer`、`AgentSseSupport`、`AgentSseEventMapper`、`AgentHttpExceptionHandler` | [AgentChatController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentChatController.java)、[DemoSseEventMapper.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventMapper.java) | 基础完备；认证、限流与 Markdown 消毒需应用侧自配 |
| [03 本地工具与既有 HTTP 系统接入](/docs/scenarios/03-local-and-http-tools/) | `quick-start-boot-spring-ai` | `AgentToolGroupRegistry`、`AgentToolGroupResolver`、`GuardedToolCallback`、`ToolResultPolicy` | [LocalCustomerTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local/LocalCustomerTool.java)、[RemoteCustomerClient.java](https://github.com/fire8862005/agent-platform/blob/main/samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote/RemoteCustomerClient.java) | 工具治理完备；无内置 RBAC 引擎，外部写副作用不可回滚 |
| [04 普通多轮记忆与持久化聊天历史](/docs/scenarios/04-conversations-and-history/) | `quick-start-boot-spring-ai`，可选 `quick-start-boot-agent-conversation` | `AgentConversations`、`ConversationHistoryStore`、`ConversationSupport` | [持久会话开发指南](/docs/concepts/conversations/)、[持久 RAG + SSE 样例](/docs/samples/customer-support-agent/#持久多轮--rag--sse) | 支持文本历史分页、近期窗口、版本提交与单会话删除，应用管理会话目录及保留规则 |
| [05 RAG 知识问答与可控知识库发布](/docs/scenarios/05-rag-knowledge-qa/) | `quick-start-boot-spring-ai` + `spring-ai-rag`；版本发布可选 `quick-start-boot-agent-knowledge-pgvector` | `CitedQueryAugmenter`、`CitationVerifier.project`、`HybridDocumentRetriever`、`StructuredChunker`、`ContextBudgetAdvisor`、`KnowledgeReleaseRepository` | [持久 RAG + SSE 样例](/docs/samples/customer-support-agent/#持久多轮--rag--sse)、[共享 PG 仓库](/docs/architecture/modules/knowledge-pgvector/)、[Context RAG](/docs/samples/context-rag/) | 通用检索治理在 Spring AI 适配层；版本发布、CAS、授权过滤和事务由可选 PG 模块统一实现，MDS 与 Context RAG 共用；真实业务质量仍需独立评测 |
| [06 实时业务只读查询与组合查询](/docs/scenarios/06-readonly-business-query/) | `quick-start-boot-core` + `quick-start-boot-identity` | `OidcAgentIdentityResolver`、`OidcBusinessSessions`、`BusinessQueryCatalog`、`BusinessQueryPlanExecutor`、`AgentQueryResult` | [MdsAssistant.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java)、[MdsQueries.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) | 机制完整；缺框架级目录观察回调，租约依赖 Servlet `HttpSession` |
| [07 有状态任务、人工审批与断连恢复](/docs/scenarios/07-task-state-approval-recovery/) | `quick-start-boot-agent-task-state`（+ `web`） | `TaskAgentSupport`、`JdbcTaskStateStore`、`JdbcTaskRunStore`、`TaskStatePatchToolSupport`、`TaskOperationExecutor`、`TaskRunStreamSupport`、`TaskRunSseSupport` | [LegalCaseAgent.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java)、[BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) | 已覆盖进程内断连排空、事件回放及样例回执恢复；不保证跨 Store 原子事务，无跨进程崩溃自动续跑 |
| [08 多 Agent 委派与有界并行编排](/docs/scenarios/08-multi-agent-delegation/) | `quick-start-boot-spring-ai` + `quick-start-boot-core` | `AgentDelegationTool`、`AgentRequestContext`、`AgentChildFailureMode`、`AgentChildResult`、`AgentExecutionScope`、`BoundedExecutionLoop` | [ResearchHandoff.java](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/ResearchHandoff.java) | 进程内受控委派完备；无跨进程持久化 DAG，交接校验需业务自写 |
| [09 MCP 工具接入与独立业务 MCP 适配](/docs/scenarios/09-mcp-client-and-adapter/) | `quick-start-boot-agent-mcp-client` / `quick-start-boot-mcp-adapter` | `McpAgentTools`、`McpTokenResolver`、`McpClientFactory`、`BusinessCredentials`、`HttpBusinessCredentialResolver` | [RuoyiDepartmentTools.java](https://github.com/fire8862005/agent-platform/blob/main/samples/ruoyi-mcp-adapter/src/main/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiDepartmentTools.java) | Streamable HTTP/Bearer 完备；仅默认同步 Client，无内置 OAuth2 Token Exchange 与连接池 |

## 4. 延伸阅读

- [平台架构总览](/docs/architecture/request-lifecycle/)：模块依赖图、执行时序与安全信任边界
- [执行生命周期与业务钩子指南](/docs/concepts/execution-hooks/)：6 类业务钩子、真实接入实例、流式落库策略与已知边界
- [平台快速开始](/docs/start/quickstart/)：最小环境验证与基础接入路径
- [公共身份与查询结果模块](/docs/concepts/identity/)：OIDC 身份、下游会话租约与只读查询契约
- [后续事项跟踪](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md)：仓库当前未完成事项与待决策能力
