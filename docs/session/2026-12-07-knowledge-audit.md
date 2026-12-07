# 知识库源码核对基线

核对日期：2026-12-07。源码基线：`8aa6d30b03163cca179d1f92382e737aff5c4234`；本地 HEAD 与核对时 GitHub `main` 的提交一致，工作区没有业务源码改动。本次以源码、实际配置和行为测试为准，检查知识库已有的 18 篇复用指南及首页、分层、术语、能力契约等手写页。

这是一份有日期的核对记录。后续代码发生变化时，应重新检查对应说明和示例；同步脚本只保证源文档与站点一致，不自动证明源文档符合实现。

## 已修正的差异

| 旧说明或容易误解的表述 | 当前实现与修正 |
| --- | --- |
| Runtime 仅按 agentId 路由，不支持动态分派 | 顶层先调用 `AgentRoutePolicy`，可选择已注册定义及其模型；子调用不重复该路由，固定 `AgentClient` 不经过策略。没有失败后的自动 provider 切换。 |
| ToolResultPolicy 配置在 AgentDefinition 上 | 策略通过 Bean 注入共享 `AgentRequestExecutor`，或通过执行器构造参数传入；定义 Builder 没有该配置项。 |
| SSE 适配器每次订阅都会重新执行 | 适配器只订阅上游并映射事件；冷流重复订阅可启动新执行，同一个 `streamExecution` 句柄拒绝重复订阅。 |
| ExecutionEventSink 与主流程自动并行 | Sink 在发布线程同步通知，同一执行串行；通知异常被捕获，慢处理仍会拖慢执行。异步队列由应用提供。 |
| 在 onComplete 写库也能保证成功事件未交付 | `onResult` 可阻断当前结果交付；需要等正常结束和提交后才发 `Complete` 时，应使用显式暂存终态的组件。 |
| MDS 会话正文使用独立配置的数据库 | 会话、审计、知识库共用 `spring.datasource.*` 连接配置，按 schema 分隔；会话和审计仍使用各自连接池。 |
| 当前 MDS 能力目录为 38 项 | 当前为 41 项：29 单项、11 固定组合、1 横向查询；新增 Reason / Message / CDA Code 详情，MCP 仍只暴露原两项。历史验证中的 38 项保留其当时含义。 |
| RAG 的“硬超时取消”“零延迟” | 实现限制等待并请求中断，不保证远端 I/O 已停止；同义词扩展是本地计算，自定义 fallback 同步执行且不受委托 timeout 包裹。 |
| TaskRunStore 可直接解决跨进程长任务续跑 | Store 保存运行、交互和事件；重启后的认领、回执核对与编排恢复仍由业务实现。 |

能力契约页同时明确：MDS 六字段提案属于该业务的应用协议，普通问答和工具调用不要求照搬。

## 核对范围与实现入口

| 指南范围 | 实现依据与核对点 |
| --- | --- |
| [快速开始](../../site/content/docs/start/quickstart.md)、[场景 01](../../site/content/docs/scenarios/01-basic-structured-multimodal.md) | 根 `pom.xml` 的 Java 25、Boot 4.1.2、Spring AI 2.0.2；[AgentProperties](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentProperties.java) 的六个默认配置；[AgentClient](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java) 的文本、原生、结构化和图片入口。 |
| [架构](../../site/content/docs/architecture/request-lifecycle.md)、[钩子](../../site/content/docs/concepts/execution-hooks.md)及手写分层、术语页 | [AgentRuntime](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRuntime.java)、[AgentRequestExecutor](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestExecutor.java)、[ExecutionEventPublisher](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/ExecutionEventPublisher.java)：路由、准备、生命周期、事件及交付顺序。 |
| [场景总表](../../site/content/docs/reference/scenario-matrix.md)及首页、栏目导读 | 依赖与九类场景入口对照各模块 `pom.xml`、[场景测试清单](../../scripts/scenarios.json)及样例；持久状态、断连回放与自动续跑分别描述。 |
| [场景 02](../../site/content/docs/scenarios/02-http-sse-delivery.md) | [AgentSseSupport](../../agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/AgentSseSupport.java)：映射、心跳、错误与订阅；[AgentStreamExecution](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentStreamExecution.java)：单次订阅和工具排空。 |
| [场景 03](../../site/content/docs/scenarios/03-local-and-http-tools.md) | [GuardedToolCallback](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/tool/GuardedToolCallback.java)、[自动配置](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentAutoConfiguration.java)：限长、授权、结果投影和 ToolResultPolicy 的作用位置。 |
| [持久历史](../../site/content/docs/concepts/conversations.md)、[场景 04](../../site/content/docs/scenarios/04-conversations-and-history.md) | [ConversationSupport](../../agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationSupport.java)、JDBC Store 与 Context RAG / MDS 样例：历史窗口、代次/版本 CAS、turnId、完整轮次及提交后终态。 |
| [场景 05](../../site/content/docs/scenarios/05-rag-knowledge-qa.md)、[知识仓库](../../site/content/docs/architecture/modules/knowledge-pgvector.md) | [CitationVerifier](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java)、[RAG 超时实现](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RagDiagnostics.java)、[PG 仓库](../../agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/PgVectorKnowledgeRepository.java)：编号投影、等待/取消、事务外 embedding、stage/publish、配置默认值及 ACL 过滤。 |
| [场景 06](../../site/content/docs/scenarios/06-readonly-business-query.md)、[提案协议](../../site/content/docs/reference/proposal-design.md)及手写能力契约 | [MdsProposalProtocol](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsProposalProtocol.java)、[能力目录](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[MdsQueryContract](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueryContract.java)：严格转换、目录、范围、领域格式、授权、延迟凭据和固定只读执行。 |
| [场景 07](../../site/content/docs/scenarios/07-task-state-approval-recovery.md)、[场景 08](../../site/content/docs/scenarios/08-multi-agent-delegation.md) | TaskRunStreamSupport、TaskOperationExecutor、BookingAssistantService、AgentRequestContext、AgentExecutionScope：CAS、审批、工具排空、回执核对、委派白名单和共享预算；不承诺分布式事务或重启自动续跑。 |
| [场景 09](../../site/content/docs/scenarios/09-mcp-client-and-adapter.md) | [McpAgentTools](../../agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpAgentTools.java)、默认 Client 工厂及独立 adapter：连接配置、工具白名单、元数据投影、凭据委托和执行结束回收。 |
| [身份与查询结果](../../site/content/docs/concepts/identity.md) | OidcAgentIdentityResolver、OidcBusinessSessions、AgentQueryResult：可信 issuer/claim、Servlet 租约隔离、结果不可变投影；身份解析不替代授权。 |
| [数据库管理](../../site/content/docs/reference/database.md) | [公共配置](../../config/database.properties)、MdsQueryAuditConfiguration、MdsKnowledgeConfiguration 及样例启动脚本：连接入口与 schema。数据库迁移历史作为既有记录保留，本次未操作数据库或外部公共 Compose。 |

## 本次验证

- `python scripts/verify-scenarios.py`：九类场景全部通过，去重后 **756 项，0 失败、0 错误、0 跳过**，包括确定性模型、本机受控 HTTP/MCP、H2 和前端 Node 测试。
- 额外运行 7 个已有专项套件：AgentRuntimeRoutingTest、AgentStreamExecutionTest、ExecutionResourceContractTest、ToolResultPolicyTest、MdsCodeDetailsBatchTest、MdsQueryContractTest、MdsQueryContractCompatibilityTest；合计 **484 项，0 失败、0 错误、0 跳过**。
- 文档修正先写回源指南，再通过 `scripts/sync_site_docs.py` 生成站点页。Hugo 生产构建无告警；40 份 HTML、31 个内容页的本地链接与锚点检查通过，19 篇源指南的相对文件链接均存在。
- 本轮 31 个新增或修改的文本文件通过全局 `encoding_guard --check-question-runs`，无跳过或缺失。浏览器已确认新增页、导航和中文搜索收录。

专项复现命令：

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -o -B -ntp -pl agent-platform-app,samples/mds-assistant -am '-Dtest=AgentRuntimeRoutingTest,AgentStreamExecutionTest,ExecutionResourceContractTest,ToolResultPolicyTest,MdsCodeDetailsBatchTest,MdsQueryContractTest,MdsQueryContractCompatibilityTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

源码对照与上述行为测试支持这里列出的接口和边界。本次没有逐段独立编译所有文档示意片段，也没有重做真实模型效果、目标 MDS/MaxKey/RuoYi 权限、真实 PG 数据迁移或备份恢复验收；相关历史报告不能替代这些环境的当前验证。
