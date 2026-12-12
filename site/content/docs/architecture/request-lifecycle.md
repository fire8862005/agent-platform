---
title: "执行与信任边界"
description: "模块关系、执行时序、可信身份、任务恢复与 MCP。"
weight: 20
---

本文说明当前实现、模块职责与接入边界。首次接入请读[快速开始](/docs/start/quickstart/)。基线：Java 25+、Spring Boot 4.1.2、Spring AI 2.0.2、Jackson 3；Maven 坐标前缀 `org.dw:quick-start-boot-`，包名前缀 `quick.start.boot.agentplatform`，当前工程版本 `0.2.0-SNAPSHOT`。

总体协作关系和每个模块的独立架构图见[系统架构总览](/docs/architecture/)。

## 1. 模块与依赖

接入一个业务场景时，从 `AgentClientFactory.builder(id, chatClientBuilder)` 构建 `AgentClient` 和所选模型开始。交付协议、上下文来源、业务状态与外部连接按场景挂接。框架提供执行、隔离、预算、并发和观测机制，应用负责数据含义、权限及业务决策。按业务场景查选型决策树、依赖组合和端到端接入代码，请查看[场景快速上手总目录](/docs/reference/scenario-matrix/)；最小上手入口见[快速开始](/docs/start/quickstart/)。


| 模块 | 职责 | 不负责 |
| --- | --- | --- |
| `agent-platform-core` | 执行关联、事件、证据模型、请求内轨迹、有界循环、结构化摘要和查询结果、受控查询目录与参数/领域约束校验；不依赖 Spring AI | Spring 容器、HTTP、领域权限 |
| `agent-platform-identity` | 可信 OIDC 身份解析；按 Servlet 会话隔离和撤销下游业务会话租约 | 登录配置、角色/资源授权、领域账号映射 |
| `agent-platform-spring-ai` | `AgentClientFactory`、Client/Runtime、准备与治理、同步工具装饰、上下文预算与检索接入 | 登录、业务授权、交易状态 |
| `agent-platform-conversation` | 可选的文本会话存储、近期轮次投影、版本提交和文本流终态交付 | 会话鉴权、保留策略、跨会话记忆、业务状态 |
| `agent-platform-knowledge-pgvector` | 可选的 PG 知识快照暂存、探针验证、版本 CAS 发布与租户/主体过滤；提供唯一 DDL 渲染入口 | 文档解析、身份认证、审批、回答引用投影与其他向量后端 |
| `agent-platform-web` | 公开答复投影、SSE、心跳、错误和事件游标适配 | 路由或认证、持久任务调度 |
| `agent-platform-task-state` | 逐轮状态投影、版本 CAS、补丁、外部操作和持久交互 | 领域规则、通用工作流引擎、模型续跑 |
| `agent-platform-mcp-client` | 可信连接、按执行取凭据、工具发现、选择和回收 | 服务端工具授权和数据权限 |
| `agent-platform-mcp-adapter` | 独立业务 MCP 服务入口、认证与凭据委托边界 | Agent 执行或业务 API 自身授权 |
| `agent-platform-app`、`samples/*` | 应用装配、HTTP 协议与领域策略示例 | 不被核心反向依赖 |

身份接入和查询结果 envelope 的复用边界见[公共身份与查询结果模块](/docs/concepts/identity/)。普通 Agent 只需要 Spring AI 扩展层和模型 starter。多个助手由 `AgentRegistry` 直接持有完整 `AgentClient`，通过 `AgentRuntime` 按 ID 路由；固定助手直接注入或持有 `AgentClient`。`AgentRoutePolicy` 可在顶层注册表查找前根据应用分类选择目标 ID，默认策略保持请求 `agentId` 不变；子 Agent 调用遵循委派工具指定的目标，不重复套用顶层路由。没有应用 `AgentClient` / `AgentRegistry` 且存在单候选 `ChatClient` 时自动装配 `default` `AgentClient`；存在业务 `AgentClient` 或 `AgentRegistry` 时不再追加 `default`，但默认原生 `ChatClient` 仍独立装配。手工装配统一使用 `AgentClientFactory.builder(id, chatClientBuilder)`，不必复制执行器。

## 2. 请求、身份和信任边界

模型由各定义绑定的 Spring AI `ChatClient` 决定。部署可切换默认模型或厂商，应用也可按业务条件选择绑定不同模型的 Agent。模型资格、数据范围和降级条件由应用决定。配置与代码见[切换大模型](/docs/start/quickstart/#切换大模型)。

`AgentRoutePolicy` 是执行前的应用路由扩展点，可根据可信结构化上下文或模型分类结果选择已注册的目标 Agent。涉及自然语言含义时由模型理解，策略不通过问题关键词复判能力、对象或范围；无法确定时应返回澄清或拒绝。路由策略返回目标 ID 不构成授权，也不代表模型已获得目标工具权限；目标定义的 resolver、工具回调和下游业务接口仍各自执行授权。该路由不会在执行后因为证据不足而自动重试，`StrictEvidencePolicy` 仍按原策略阻断无证据的业务回答。

`AgentClient` 封装不可变运行时配置：稳定 ID、隔离构建的原生 `ChatClient`、工具 resolver、证据策略、局部执行策略、可选受管上下文流水线与可选自动历史扩展。`AgentRequest` 是本次请求：消息、会话关联、可信工具上下文、可选准备和请求级限制。执行器每次调用或订阅建立独立 `AgentRequestContext`、证据轨迹和计数。`streamExecution` 例外是**一个句柄对应一次订阅**，不是可重复启动的流。

| 信息 | 用途 | 不能替代 |
| --- | --- | --- |
| `ExecutionMetadata` | 关联 execution、Agent、主体和会话；用于观测和子执行追踪 | 认证凭据、记忆存储键 |
| `ToolContext` | 服务端注入授权上下文、任务引用或其它可信运行值 | 模型生成的 JSON 参数、客户端自报权限 |
| `ChatMemory` | 提供模型可用的会话窗口；普通路径由 `AgentConversations` 派生命名空间化键 | 可展示的完整聊天历史、领域状态、审计日志 |
| `TaskKey` / `TaskSnapshot` | 租户、主体和任务归属，以及结构化状态和版本 | 登录校验、资源 ACL |

HTTP 应用先完成认证，再通过 `TaskOwnerResolver` 映射可信主体、通过 `TaskAccessAuthorizer` 检查所访问任务；也可在已认证服务层直接传入 `TaskKey`。读取任务快照、回放、工具和实际写入均须检查相应权限。`toolGroup` 是应用约定的服务端选择上下文，不是框架权限凭据；分组缩小模型所见工具，不替代工具和下游授权。固定演示身份仅供本地使用。

普通会话用一个稳定 `AgentConversations` 命名空间，将 tenant、subject、conversation 同时用于执行关联和记忆隔离。框架提供会话键派生和 `ChatMemory` 接入机制；业务应用选择持久化实现，并定义保留、删除、完整轮次提交、并发冲突处理和追问上下文等策略。会话键只负责隔离，不能代替认证或访问授权。

`AgentConversations` 安装 Spring AI 的消息记忆 Advisor。应用可以维护独立的聊天历史，以原子方式提交成功问答，并在 `AgentRequest.prepare(...)` 中构造交给模型的上下文。需要结构化领域状态时使用 `TaskStateStore`，需要持久等待、恢复或回放时接入 `TaskRunStore`。

MDS 助手按认证后的 OIDC issuer/subject 和服务端会话 ID 隔离聊天历史。其 90 天滚动保留、单会话/全部会话删除及最近 10 轮追问窗口都是 MDS 业务策略。运行样例的问答正文、审计和知识库共用 `spring.datasource.url/username/password`，分别使用公共 PostgreSQL 的 `mds_conversation`、`mds_audit` 和 `mds_knowledge` schema；会话与审计仍使用各自的连接池，原独立数据库凭据入口已退役，见[数据库管理](/docs/reference/database/)。成功查询以完整问答轮次通过 revision CAS 提交；planner 路径由数据库直接读取最近 10 个完整轮次，历史读取接口仍可返回保留期内的完整历史。planner 上下文窗口由 `MDS_PLANNER_CONTEXT_WINDOW` 配置，默认 8192，预留 384 个输出 Token 和 512 个安全余量，估算超预算时在模型调用前停止。每轮业务数据仍从 MDS 当前权限接口重新读取；调用审计只保存元数据。

### MDS 结构化提案路径

MDS 的自然语言理解全部交给模型：能力、对象、否定、历史指代与范围统一输出为六字段提案，包含 `CLARIFY` / `UNSUPPORTED`。代码只验证可确定的约束，不从原文或历史补参、改选能力或扩大范围。下面是业务查询的执行边界；知识问答与能力发现按各自受控入口处理。

~~~mermaid
flowchart TD
    A["用户原文与按可信身份读取的历史"] --> B["LLM：完整结构化提案"]
    B --> C["托管转换：严格解析原始 JSON"]
    C --> D["注册与白名单、显式范围、Schema、领域格式、预算"]
    D --> E["服务端账号能力授权"]
    E --> F["延迟获取当前用户凭据"]
    F --> G["固定只读 handler / MDS 数据权限"]
    G --> H["成功结果与完整轮次 CAS 提交"]
    B --> I["澄清 / 不支持：停止业务执行"]
    C -->|失败| J["拒绝：不签发凭据、不调用业务 API、不写成功轮次"]
    D -->|失败| J
    E -->|失败| J
~~~

当前只允许定向业务查询，全局能力集合为空；缺对象不转成全局。能力目录完整渲染，超出预算拒绝。账号能力授权与上游数据 ACL 都必须通过，模型结果不能授予权限；下游失败不提交成功轮次。模型语义质量、代码边界和真实身份/数据权限分别验收，原文引用位置存在只能验证证据位置。详见 [MDS 结构化提案设计](/docs/reference/proposal-design/)；后续事项见 [TODO](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md#结构化提案与查询边界)。

## 3. 一次模型执行

~~~mermaid
sequenceDiagram
    participant A as 业务应用
    participant E as Client / Runtime / Executor
    participant S as Spring AI Advisors
    participant M as 模型
    participant T as 受管同步工具
    A->>E: AgentRequest（可信上下文、用户消息）
    E->>E: 路由、装配请求、准备并选择工具
    E->>S: 交给 ChatClient
    loop 每次模型调用
        S->>S: 刷新状态 / 记忆 / 检索，检查上下文预算
        S->>M: 请求与已选工具定义
        M-->>S: 文本或工具调用
        opt 模型请求工具
            S->>T: 受限调用和版本 / 权限检查
            T-->>S: 业务结果，框架记录证据
        end
    end
    E-->>A: 原生响应，或文本 Start / Delta / Complete
~~~

### 执行与扩展契约

1. 绑定目标后依次调用 `onStart`、`prepare`、`onPrepared`。准备器使用原始消息与可信执行信息，可解析连接、补充上下文。装配时先应用原生 `configure`，再叠加准备结果，最后由 tool resolver 决定有效工具；返回空集合即不暴露工具，不能通过原生配置追加未选工具。托管图片附到最终用户消息。准备结果只覆盖显式设置的字段，其中模型选项整体替换，不逐字段合并。
2. 上下文组装先建立必要区段，再做 Token 预算；应用可提供可裁剪内容或 reducer，仍超预算时拒绝该次模型调用。通过 `factory.builder(...).context(budget, sources...)` 一次声明即可把受管工具循环、上下文装配和预算检查接入同一 `ChatClient`，使首轮和工具回填后的请求都走同一边界，并在构建期与请求期校验 Advisor 职责唯一性。`ContextBudgetAdvisor` 面向每次调用；不是跨整个执行的计费配额。带图请求需模型适配的估算器；文本估算器不冒充多模态估算器。
3. 平台装饰工具，检查活跃状态与调用预算并记录状态。`ToolResultPolicy` 默认只把正常返回视为工具成功；应用可解释特定业务结果。工具异常不是可重试的格式拒绝，也不会自动回滚已发生的写入。
4. 文本入口应用证据策略；原生与结构化入口保留 Spring AI 响应/转换语义，不应用文本证据策略或文本长度限制。`entity` 一次转换，框架标记可识别格式错误但不自动重试。Provider 用量可能未知或累计，不能把重复快照相加或当作计费账本。

`AgentExecutionLifecycle` 工厂按执行创建；启动、结果、完成、失败/取消及清理各有回调，业务 I/O 自行限时。准备资源通过 `AgentPreparationContext.register` 移交关闭所有权，迟到登记会关闭，不把线程中断当作真实网络 I/O 已停止。执行期限覆盖准备、模型与工具；流还受空闲期限限制，注册表查询使用独立期限。定义与请求的执行策略只收紧上限。

**业务钩子与流式落库策略。** 业务按阶段接入六类钩子：`AgentRequest.prepare` / `AgentPreparationContext`（执行前准备与资源托管）、`AgentExecutionLifecycle<T>`（`onStart` / `onPrepared` / `onResult` / `onComplete` / `onError` / `onCancel` / `close` 串行回调）、Spring AI `Advisor`（工具循环内每轮模型调用前）、`GuardedToolCallback`（单工具前后）、`ExecutionEventSink`（旁路过程事件，失败不影响主结果）以及 `TaskRunStreamSupport` / `streamExecution().toolsDrained()`（流式任务落库与断连工具排空）。受管文本入口由 Executor 持有候选 `Complete`：增量 `Delta` 可以先交付且无法撤回，最终 `Complete` 须等正常终结阶段依次完成工具排空、`prepareCompletion`、可选自动历史提交、`onComplete` / `close` 与资源完成后再交付；因历史先提交，若随后 `onComplete` / `close` 失败，调用方不会收到成功 `Complete`，但本轮历史可能已保存，需按 `find` 对账。普通自动历史推荐先通过 `var support = ConversationSupport.scoped(store, namespace, recentTurns)` 在构建期挂载 `support.history()` 并按 `support.request(...)` 构造请求，多调用或非文本编排继续使用 `ConversationSupport.execute` / `request`；任务运行状态与事件批次的外层提交仍由 `TaskRunStreamSupport` 负责（例如 Booking 在工具排空后保存待输入状态再发送交互事件）；原生响应流（`chatResponseStream`）继续逐片交付，不缓冲为文本 `Complete`。生命周期回调运行在 `Schedulers.boundedElastic()`，模型调用须放在数据库事务外。`ExecutionEventSink` 在发布线程同步收到通知，慢审计和通知需由应用快速入队后异步处理；框架没有自动异步投递。完整顺序、实例及边界见[执行生命周期与业务钩子指南](/docs/concepts/execution-hooks/)。

可信工具上下文按静态配置、请求工厂、准备结果依次覆盖，框架保留键不可由应用覆盖。记忆 ID 的优先级是准备结果、请求、原生配置；执行关联中的 `conversationId` 不会隐式成为记忆 ID。准备和生命周期回调拿到的对象应限制在当次执行使用，不存到共享 Agent 定义中。

`AgentRuntime` 可通过已选委派工具声明允许的目标；子执行共享父期限、预算与执行关联，不继承父工具列表或记忆键。`callAgents` 支持有界并行、按输入顺序收集结果；`AgentExecutionScope` 为顺序根轮次叠加期限与轮次/工具预算。它们不是持久化调度。

## 4. 任务状态、补丁和外部操作

`TaskAgentSupport.of(store, projection)` 是共享配置，不保存 owner；`request(owner, conversationId, message)` 每次执行创建一个 `TaskStateSlot`。状态 Advisor 逐模型回合加载并刷新该引用，工具借此读到模型所见版本，而不是自行接受模型提交的版本。状态过期时由 CAS 拒绝，避免旧观察覆盖并发写入。可用 `ownerFromAdvisorContext` 为检索选取已授权数据；业务仍负责索引和记录级 ACL。

| 能力 | 适用场景 | 业务职责 |
| --- | --- | --- |
| `directTool` | 类型化操作，字段和意图已明确，例如 Legal 的案件补丁 | DTO、schema、领域校验和变更 |
| `proposalTool` | 输入可能不完整或有歧义，例如 Booking 的日期和预算 | 字段定义、业务词典、原文证据规则、澄清与修补策略 |
| `TaskOperationExecutor` | 人工确认后提交可能有副作用的外部操作 | 领域确认、下游幂等键支持、外部回执核对 |

补丁助手统一解析、可信上下文读取和结果投影；模型格式错误可以作为结构化拒绝返回，版本冲突与存储故障不能假装已写入。外部操作绑定版本和有效期、CAS 占位后再调用下游；结果不确定时不能宣称成功或无条件重发，应按 `operationKey` 查询回执。外部副作用与本地数据库不是一笔事务。

`TaskStateStore` 保存领域状态，`TaskRunStore` 保存运行状态、待交互及事件游标。JDBC 实现对**单次运行状态和事件**做 CAS 与原子提交，不保证跨两个 store 或多次事件提交原子。`TaskRunLifecycle.resumeInput` 消费当前待输入；同一交互只能有一个胜者，旧 ID 不启动模型。

## 5. 正常结束、断连与恢复

~~~mermaid
sequenceDiagram
    participant U as 客户端
    participant B as Booking 应用
    participant S as 任务与事件存储
    participant E as Agent 执行
    U->>B: 提交当前 interactionId
    B->>S: CAS 消费待输入，进入 RUNNING
    B->>E: 订阅 execution.events()
    alt 正常完成
        E-->>B: 结束交付，且受管同步工具退出
    else 断连时工具仍在执行
        U--xB: 取消 SSE
        B->>E: 传播取消，拒绝后续工具调用
        Note over B,S: 任务保持 RUNNING，拒绝新一轮
        E-->>B: 旧工具退出，toolsDrained 完成
    end
    B->>S: 核对活动版本，变化时记 TASK_STATE_UPDATED
    B->>S: 保存 WAITING_FOR_INPUT 和 INPUT_REQUESTED
    U->>B: 读取快照，按游标补齐事件
    B-->>U: 新 interactionId
~~~

**Legal 的正常流。** `TaskRunStreamSupport` 在订阅时认领运行或消费输入，转发增量但暂存 `Complete`。只有业务决策的状态与事件提交成功，才交付 `Complete` 和可选 `InteractionRequested`。上游失败、版本冲突、存储失败不会发送成功终态；助手不决定异常之后该恢复到哪个状态。

**Booking 的恢复。** `AgentClient` 与 `AgentRuntime` 的 `streamExecution(request)` 提供独立的 `toolsDrained()`，只在受管同步工具入口关闭且已进入的回调全部退出后完成。Booking 与 Legal 都由 `TaskRunStreamSupport` 管理运行租约、工具排空和收尾。Booking 的业务决定将任务更新与输入请求两条事件原子提交；错误和取消也先排空工具，再执行中断策略，恢复依据是已持久化的快照和事件。

**信号范围。** 工具退出不等于后台任务、远端已接收的异步请求、模型或资源清理已停止；回调永久阻塞时不会提前放行。框架不承诺交易回滚、进程重启续跑或自动核对 `RUNNING`。业务明确选择开放输入、失败或人工核对；跨进程需要独立的执行隔离与恢复设计。

**交付与回放。** `AgentPublicAnswer` 与默认 `AgentSseSupport` 投影公开文本和状态，不序列化原始工具证据。自定义 mapper 同样要按接收者权限投影，诊断和审计日志另设访问与脱敏策略。`TaskRunSseSupport` 用 `Last-Event-ID` 或 `after` 解析游标并封装应用投影；客户端先读取快照再补齐事件，按游标去重，不自动重投过期输入。这是持久业务事件回放，不是重传每段模型输出，也不是 SSE 恰好一次交付。

## 6. 外部系统与观测

### MCP 接入

已有 MCP 服务只需要客户端模块。由可信部署选择连接和工具上限，由应用凭据服务按当前认证主体换取目标 token，再用 `McpAgentTools.prepare` 接到请求准备阶段。连接、凭据解析和发现资源按执行管理；配置、令牌和工具权限不能由用户正文或模型选择。普通业务 HTTP 的独立适配可使用 MCP adapter；该服务仍须校验入站身份、委托范围、下游授权。默认远程 HTTP 传输要求 HTTPS，loopback 可用于本机联调。客户端、适配模块和 RuoYi 的接入入口统一见[快速开始](/docs/start/quickstart/#5-按需运行示例)。

### 检索与观测

可以直接使用 Spring AI RAG，并用 `RetrievalEvidenceQueryAugmenter` 记录实际交给查询增强器的来源；针对企业知识库常见的多路召回、重排超时降级、查询改写保护、引用溯源与结构化分块，`agent-platform-spring-ai` 的 `rag` 包另提供一组实现 Spring AI 原生接口的可选治理积木（`HybridDocumentRetriever`、`RrfDocumentJoiner`、`ResilientDocumentPostProcessor`、`ResilientQueryTransformer`、`SynonymQueryTransformer`、`CitedQueryAugmenter`、`CitationVerifier`、`StructuredChunker`），详见[RAG 知识问答指南](/docs/scenarios/05-rag-knowledge-qa/)。来源存在或编号合法均不替代语义事实核查，应用仍负责底层检索 ACL 权限过滤和输出投影。执行 ID 串起生命周期、工具、检索和日志；内部执行事件、客户端回答流和持久任务事件是不同协议。使用上下文诊断时不要默认暴露原始正文、密钥或敏感数据。

客服样例对照两种检索路径：退款政策由应用在模型生成前读取，排障手册由模型按需调用工具。两条路径共用服务端检索授权规则和公开来源投影；普通会话不需要任务状态，每次模型调用都受输入预算约束。样例入口见[快速开始](/docs/start/quickstart/#5-按需运行示例)。

可选模块 [agent-platform-knowledge-pgvector](/docs/architecture/modules/knowledge-pgvector/) 负责知识生命周期，公开 `stage / publish / activeVersion / retrieve` 四个操作。MDS 和 Context RAG 是薄门面，保留各自的文件解析、分块、身份与引用接线；共享模块依赖 Spring AI pgvector 和 Spring JDBC，不依赖 Agent 运行时，也不向 core/spring-ai 反向引入 JDBC。

`stage` 在数据库事务外分批计算文档与 probe 向量，再在一个自有 `READ_COMMITTED` 事务中登记版本、写向量并验证 probe；`publish` 是另一次独立的 CAS 切版事务。检索读取 active/profile 后释放连接，再计算 query 向量，最后按固定版本和 `tenant AND version AND (公开 OR 本人)` 条件查询。`stage / publish / retrieve` 拒绝外层事务、Spring 同步作用域和目标 DataSource 线程绑定资源，调用方须在这些作用域外调用。

仓库构造不执行 SQL/DDL；迁移工具执行 `PgVectorKnowledgeSchema.renderSql(...)` 的唯一模板，样例薄门面显式用同一入口初始化。仅支持 NONE/HNSW；`hnswEfSearch` 在 Options 构造时限制为 `0..1000`，0 表示不设置，`1..1000` 对应事务内 `SET LOCAL`。已有发布版本可继续读取，旧指纹版本重新 stage 被拒绝，新增发版使用新版本号；不自动清库。接入与运行见[快速开始](/docs/start/quickstart/#可选postgresql-版本化知识发布)及 [Context RAG](/docs/samples/context-rag/)。

MDS 助手展示业务应用侧查询审计与 Micrometer/Prometheus 指标接线。框架现有 `Observation` 和 `ExecutionEventSink` 观测 Agent 执行及工具调用，MDS 的审计身份、planner 结果、MDS 来源和业务权限状态仍由应用记录。Actuator 端点、管理端口、审计库连接和保留策略属于应用部署配置，不作为框架默认值。具体配置见[快速开始](/docs/start/quickstart/#mds-助手观测)。

**范围。** 框架不新增登录系统、历史保留策略、分布式工作流或审计平台。两阶段审批通用化、结构化自动修复重试和更多媒体不是本期能力。需要可运行的接线、测试命令和样例入口，见[快速开始](/docs/start/quickstart/)。

框架提供 `AgentExecutionMetrics` recorder 及 `MicrometerAgentExecutionMetrics` 适配，按执行关联记录耗时、结果状态、工具调用量和 provider 明确返回的 token。没有 usage 时只记录 unknown，不进行 token 或费用推算。实现通过自动配置注入 `MeterRegistry`，业务应用可以替换 recorder 并提供业务能力标签，框架不定义告警阈值、价格、预算或领域含义。

框架和 MDS 助手的后续事项及完成状态统一跟踪在[TODO 文档](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md)，包括查询目录生命周期观察接口。只有第二个独立业务应用实际复用查询目录并确认相同指标需求后，才评估增加框架扩展；通用机制不携带业务参数、凭据、用户身份或领域错误解释。

旧设计与阶段验收保留在 Git 历史，例如 `git show 81b4080:docs/business-agent-api-assessment.md`；不作为当前 API 指南。

## 7. 业务 Agent 开发与上线检查

先确认 Agent 要交付的业务结果、回答所需的权威来源、可以执行的动作，以及何时向用户澄清或交给人工。单轮只读场景可从一个 `AgentClient` 起步。遇到追问再接 `AgentConversations.memory()` 或 `ConversationSupport.scoped(...)`，需要依据文档作答再接 `AgentRag`，涉及跨轮审批或外部写入再接任务状态。依赖与代码示例见[场景快速上手总目录](/docs/reference/scenario-matrix/)。

### 上下文、知识与记忆

下表用于架构选型。短期记忆与完整历史的区别、单次输入预算计算、可省略段、完整轮次裁剪，以及应用实现摘要/长期记忆时的边界，统一见[上下文管理、记忆与预算](/docs/concepts/context-management/)。

| 关注点 | 业务设计决策 | 当前平台与接入参考 |
| --- | --- | --- |
| 上下文组装 | 明确每次模型调用需要哪些指令、当前问题、历史片段、检索证据和任务状态。只投影完成本轮所需的字段，可信身份和凭据由服务端持有。 | `AgentRequest.prepare` 和 `AgentClientFactory.Builder.context(...)` 提供准备与组装入口。[执行生命周期与业务钩子](/docs/concepts/execution-hooks/) |
| Token 预算与裁剪 | 按模型窗口给输出和安全余量留空间。先省略低优先级区段，再按完整轮次裁剪旧历史，保留当前问题、必要规则和工具调用与响应的配对。仍装不下时提示缩小范围或补充明确条件。 | 接入 `ContextBudgetAdvisor` 后，每次模型调用前检查预算，包括工具回填后的调用。可选 `RecentTurnsContextOverflowReducer` 裁剪模型输入中的旧轮次，持久化历史由应用管理。[裁剪示例](/docs/scenarios/04-conversations-and-history/#超预算时确定性裁剪旧轮次) |
| 短期记忆与聊天历史 | 短期记忆用于当前会话的指代和追问。完整历史面向用户查阅，单独决定完整轮次的提交、并发冲突、保留期与删除策略。 | `AgentConversations` 将应用提供的 `ChatMemory` 按命名空间、租户、主体和会话隔离。Context RAG 演示持久化有限窗口与版本提交，MDS 演示保留期内的完整历史与独立的追问窗口。[多轮记忆与历史](/docs/scenarios/04-conversations-and-history/) |
| 长期记忆与会话摘要 | 只有跨会话确实需要复用的偏好或经过校验的事实才值得持久化。定义写入条件、来源、有效期、冲突、更正与删除。长会话需要摘要时，保留来源和未决事项，并在读取时按需加载。 | 通用长期记忆及自动摘要由应用实现。可参考普通会话历史的存储和归属校验，单独设计跨会话数据的授权和生命周期。[会话存储参考](/docs/scenarios/04-conversations-and-history/) |
| 知识库与实时数据 | 知识库明确资料负责人、可见范围、生效版本、撤回与引用要求。政策与手册适合 RAG，订单状态和余额等实时事实通过受控 API 按当前权限重新查询。 | `agent-platform-spring-ai` 内置混合检索、RRF 融合、改写/重排超时降级、引用编号与核验及结构化分块积木；可选 `agent-platform-knowledge-pgvector` 覆盖 PG 版本暂存发布与权限过滤。应用负责底层 ACL 过滤与语义事实核查。[RAG 知识库](/docs/scenarios/05-rag-knowledge-qa/) · [实时业务查询](/docs/scenarios/06-readonly-business-query/) |

### 执行、交付与运维

| 关注点 | 业务设计决策 | 当前平台与接入参考 |
| --- | --- | --- |
| 能力边界与澄清 | 模型理解自然语言并明确表达澄清或不支持；代码验证结构、注册能力、参数、范围、权限与预算，缺参或失败不得扩大范围。业务结论要求可核实的资料或工具结果。 | `AgentRoutePolicy` 支持执行前分派，`StrictEvidencePolicy` 支持文本入口的证据阻断。应用对原生和结构化结果另做业务校验。[路由接入](/docs/start/quickstart/#业务-agent-请求路由) |
| 身份、工具与文件 | 按已认证主体校验会话、资料、任务与工具访问。将用户输入、检索材料和工具返回作为数据处理，工具和下游服务独立鉴权。需要处理上传文件或生成产物时，由应用管理归属、访问与清理。 | 平台提供可信工具上下文、工具筛选和受限调用。文件工作区由应用按场景管理。[本地与 HTTP 工具](/docs/scenarios/03-local-and-http-tools/) · [MCP 接入](/docs/scenarios/09-mcp-client-and-adapter/) |
| 状态、审批与恢复 | 用结构化状态保存进度、待确认项和外部回执。分别定义断线后的事件补齐、等待输入后的下一轮、服务重启后的运行核对。外部写入超时或结果未知时按操作键查回执。 | `TaskStateStore` 管领域状态，`TaskRunStore` 管运行与事件。外部操作可接审批、CAS 和回执核对。跨进程恢复策略由业务编排。[有状态任务与恢复](/docs/scenarios/07-task-state-approval-recovery/) |
| 模型、编排与资源上限 | 验证模型对工具调用、结构化输出和所需模态的支持。设置执行期限、并发及工具调用上限。只有拆分职责或隔离工具确有收益时才引入多 Agent，明确各自可接收的信息和失败处理。 | `AgentExecutionPolicy`、`AgentExecutionScope` 和有界委派提供执行约束。模型资格、故障降级和流量限制由应用或部署决定。[模型切换](/docs/start/quickstart/#切换大模型) · [多 Agent 委派](/docs/scenarios/08-multi-agent-delegation/) |
| 交付、观测与成本 | 定义成功、阻断、超时和取消时用户看到什么。流式结果明确终态何时生效。用执行 ID 串联排障，关注延迟、失败率、工具调用量和已知 Token 用量，按权限投影答复并为日志脱敏。 | SSE 和生命周期钩子支持公开投影与终态交付，Micrometer 支持执行观测。告警阈值和计费规则由部署方配置。[HTTP 与 SSE](/docs/scenarios/02-http-sse-delivery/) · [执行钩子](/docs/concepts/execution-hooks/) |

上线前用代表性问题和异常场景做回归。覆盖正常回答与来源、歧义与无证据、租户隔离、长对话裁剪、工具超时和流式断连。涉及写操作时，加测重复确认、并发版本冲突、下游已受理但本地没有收到回执，以及重启后的状态核对。模型、提示词、工具 schema 或知识库版本变化时，用同一组案例比较回答质量、工具调用正确性、延迟和用量。

### 会话能力的平台化建议

当一致性规则可以独立于业务验证时，由平台统一实现。哪些数据可以保存、哪些内容适用于当前请求，由应用决定。会话原文、模型窗口、派生摘要与跨会话偏好可以分别使用各自的保留和授权规则。

| 能力 | 平台职责与实现状态 | 应用保留的决策 |
| --- | --- | --- |
| 会话历史与轮次提交 | `ConversationHistoryStore` 已提供历史分页、近期完整轮次读取、按代次和版本原子提交、轮次查询与会话删除。可显式接入 `JdbcConversationHistoryStore`。 | 负责身份与会话鉴权、迁移、保留期。选择可存储的用户输入和答复投影。 |
| 短期窗口与上下文裁剪 | `ConversationSupport.scoped(...)` 提供构建期 `history()` 自动文本历史与成对请求构造，在执行器终结阶段完成提交后再交付 `Complete`；多调用或非文本编排继续使用 `ConversationSupport.execute(...)`。最终模型输入仍可接入 `ContextBudgetAdvisor.textTokens(...)` 等预算和裁剪 Advisor。 | 决定从历史中读取多少轮、如何投影、哪些结果写入。单纯需要临时记忆时也可使用 `AgentConversations.memory()`。 |
| 会话摘要 | 可复用的契约是记录摘要覆盖的会话代次和轮次范围、拼接有效摘要之后的近期原文，以及源轮次删除或更正后的失效处理。当前由应用按需实现。 | 决定何时生成、允许处理哪些内容、如何校验及何时回读原文。 |
| 长期记忆 | 可复用的边界是按主体与用途限定读写范围，管理来源、有效期、更正和删除。当前应用按自身的数据模型管理持久偏好。 | 定义允许跨会话使用的事实、写入确认方式，以及当前请求可以使用哪些条目。 |

历史保留与模型窗口分别配置。模型调用应在数据库事务外运行，提交使用短事务。断线后，可按客户端发起本轮时关联的稳定轮次标识核对提交结果。审批进度和外部回执使用任务状态与外部操作协议。接线见[持久会话开发指南](/docs/concepts/conversations/)。
