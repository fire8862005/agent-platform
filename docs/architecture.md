# Agent 平台架构

本文说明当前实现、模块职责与接入边界。首次接入请读[快速开始](api-quickstart.md)。基线：Java 25+、Spring Boot 4.1.2、Spring AI 2.0.2、Jackson 3；Maven 坐标前缀 `org.dw:quick-start-boot-`，包名前缀 `quick.start.boot.agentplatform`，当前工程版本 `0.2.0-SNAPSHOT`。

## 1. 模块与依赖

接入一个业务场景时，从 `AgentDefinition` 和所选模型开始。交付协议、上下文来源、业务状态与外部连接按场景挂接。框架提供执行、隔离、预算、并发和观测机制，应用负责数据含义、权限及业务决策。按业务场景查选型决策树、依赖组合和端到端接入代码，请查看[场景快速上手总目录](scenarios/README.md)；最小上手入口见[快速开始](api-quickstart.md)。

~~~mermaid
flowchart TB
    U["调用方 / 浏览器"] --> A["业务应用：认证、ACL、领域流程"]
    A -->|AgentRequest| E["spring-ai：AgentClient / AgentRuntime"]
    E --> R["治理、Advisors 与 ChatClient"]
    R --> M["模型与受管工具"]
    R --> C["core：关联、执行事件、证据"]
    A -.-> W["web：公开结果与 SSE"]
    A -.-> T["task-state：状态、CAS 与事件日志"]
    A -.-> I["identity：可信 OIDC 身份与下游会话租约"]
    T -.->|逐轮状态投影| R
    R -.->|按请求准备| P["mcp-client：连接与工具发现"]
    P -.->|MCP| B["MCP 服务：原生服务或独立 mcp-adapter"]
    B -.-> D["业务 API：再授权与数据访问"]
~~~

图中实线是主调用路径，虚线是按需接入。模块间 Maven 依赖以各 `pom.xml` 为准。

| 模块 | 职责 | 不负责 |
| --- | --- | --- |
| `agent-platform-core` | 执行关联、事件、证据模型、请求内轨迹、有界循环、结构化摘要和结构化查询结果；不依赖 Spring AI | Spring 容器、HTTP、领域权限 |
| `agent-platform-identity` | 可信 OIDC 身份解析；按 Servlet 会话隔离和撤销下游业务会话租约 | 登录配置、角色/资源授权、领域账号映射 |
| `agent-platform-spring-ai` | `AgentDefinition`、Client/Runtime、准备与治理、同步工具装饰、记忆与检索接入 | 登录、业务授权、交易状态 |
| `agent-platform-web` | 公开答复投影、SSE、心跳、错误和事件游标适配 | 路由或认证、持久任务调度 |
| `agent-platform-task-state` | 逐轮状态投影、版本 CAS、补丁、外部操作和持久交互 | 领域规则、通用工作流引擎、模型续跑 |
| `agent-platform-mcp-client` | 可信连接、按执行取凭据、工具发现、选择和回收 | 服务端工具授权和数据权限 |
| `agent-platform-mcp-adapter` | 独立业务 MCP 服务入口、认证与凭据委托边界 | Agent 执行或业务 API 自身授权 |
| `agent-platform-app`、`samples/*` | 应用装配、HTTP 协议与领域策略示例 | 不被核心反向依赖 |

身份接入和查询结果 envelope 的复用边界见[公共身份与查询结果模块](identity-and-query-result.md)。普通 Agent 只需要 Spring AI 扩展层和模型 starter。多个定义通过 `AgentRuntime` 按 ID 路由；固定定义用 `AgentClient`。`AgentRoutePolicy` 可在顶层注册表查找前根据应用分类选择目标定义，默认策略保持请求 `agentId` 不变；子 Agent 调用遵循委派工具指定的目标，不重复套用顶层路由。有唯一或 `@Primary` 定义时自动提供绑定的 Client；没有定义且存在唯一或主 `ChatClient` 时可装配 `default` 定义。手工装配可用 `AgentClientFactory`，不必复制执行器。

## 2. 请求、身份和信任边界

模型由各定义绑定的 Spring AI `ChatClient` 决定。部署可切换默认模型或厂商，应用也可按业务条件选择绑定不同模型的 Agent。模型资格、数据范围和降级条件由应用决定。配置与代码见[切换大模型](api-quickstart.md#切换大模型)。

`AgentRoutePolicy` 是执行前的应用路由扩展点，可使用服务端分类器把超出某个业务 Agent 职责的问题分派到已注册的通用答疑 Agent。路由策略返回目标 ID 不构成授权，也不代表模型已获得目标工具权限；目标定义的 resolver、工具回调和下游业务接口仍各自执行授权。该路由不会在执行后因为证据不足而自动重试，`StrictEvidencePolicy` 仍按原策略阻断无证据的业务回答。

`AgentDefinition` 是可共享配置：稳定 ID、原生 `ChatClient`、工具 resolver、证据策略和局部执行策略。`AgentRequest` 是本次请求：消息、会话关联、可信工具上下文、可选准备和请求级限制。执行器每次调用或订阅建立独立 `AgentRequestContext`、证据轨迹和计数。`streamExecution` 例外是**一个句柄对应一次订阅**，不是可重复启动的流。

| 信息 | 用途 | 不能替代 |
| --- | --- | --- |
| `ExecutionMetadata` | 关联 execution、Agent、主体和会话；用于观测和子执行追踪 | 认证凭据、记忆存储键 |
| `ToolContext` | 服务端注入授权上下文、任务引用或其它可信运行值 | 模型生成的 JSON 参数、客户端自报权限 |
| `ChatMemory` | 提供模型可用的会话窗口；普通路径由 `AgentConversations` 派生命名空间化键 | 可展示的完整聊天历史、领域状态、审计日志 |
| `TaskKey` / `TaskSnapshot` | 租户、主体和任务归属，以及结构化状态和版本 | 登录校验、资源 ACL |

HTTP 应用先完成认证，再通过 `TaskOwnerResolver` 映射可信主体、通过 `TaskAccessAuthorizer` 检查所访问任务；也可在已认证服务层直接传入 `TaskKey`。读取任务快照、回放、工具和实际写入均须检查相应权限。`toolGroup` 是应用约定的服务端选择上下文，不是框架权限凭据；分组缩小模型所见工具，不替代工具和下游授权。固定演示身份仅供本地使用。

普通会话用一个稳定 `AgentConversations` 命名空间，将 tenant、subject、conversation 同时用于执行关联和记忆隔离。框架提供会话键派生和 `ChatMemory` 接入机制；业务应用选择持久化实现，并定义保留、删除、完整轮次提交、并发冲突处理和追问上下文等策略。会话键只负责隔离，不能代替认证或访问授权。

`AgentConversations` 安装 Spring AI 的消息记忆 Advisor。应用可以维护独立的聊天历史，以原子方式提交成功问答，并在 `AgentRequest.prepare(...)` 中构造交给模型的上下文。需要结构化领域状态时使用 `TaskStateStore`，需要持久等待、恢复或回放时接入 `TaskRunStore`。

MDS 助手按认证后的 OIDC issuer/subject 和服务端会话 ID 隔离聊天历史。其 90 天滚动保留、单会话/全部会话删除及最近 10 轮追问窗口都是 MDS 业务策略。问答正文写入独立配置的 JDBC 数据库，成功查询以完整问答轮次通过 revision CAS 提交；planner 路径由数据库直接读取最近 10 个完整轮次，历史读取接口仍可返回保留期内的完整历史。planner 上下文窗口由 `MDS_PLANNER_CONTEXT_WINDOW` 配置，默认 8192，预留 96 个输出 Token 和 512 个安全余量，估算超预算时在模型调用前停止。每轮业务数据仍从 MDS 当前权限接口重新读取。MDS 调用审计继续仅记录元数据并使用独立数据库连接。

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
2. 上下文组装先建立必要区段，再做 Token 预算；应用可提供可裁剪内容或 reducer，仍超预算时拒绝该次模型调用。`AgentContextSupport` 将组装和预算检查放入原生工具循环，使首轮和工具回填后的请求都走同一边界。`ContextBudgetAdvisor` 面向每次调用；不是跨整个执行的计费配额。带图请求需模型适配的估算器；文本估算器不冒充多模态估算器。
3. 平台装饰工具，检查活跃状态与调用预算并记录状态。`ToolResultPolicy` 默认只把正常返回视为工具成功；应用可解释特定业务结果。工具异常不是可重试的格式拒绝，也不会自动回滚已发生的写入。
4. 文本入口应用证据策略；原生与结构化入口保留 Spring AI 响应/转换语义，不应用文本证据策略或文本长度限制。`entity` 一次转换，框架标记可识别格式错误但不自动重试。Provider 用量可能未知或累计，不能把重复快照相加或当作计费账本。

`AgentExecutionLifecycle` 工厂按执行创建；启动、结果、完成、失败/取消及清理各有回调，业务 I/O 自行限时。准备资源通过 `AgentPreparationContext.register` 移交关闭所有权，迟到登记会关闭，不把线程中断当作真实网络 I/O 已停止。执行期限覆盖准备、模型与工具；流还受空闲期限限制，注册表查询使用独立期限。定义与请求的执行策略只收紧上限。

**业务钩子与流式落库策略。** 业务按阶段接入六类钩子：`AgentRequest.prepare` / `AgentPreparationContext`（执行前准备与资源托管）、`AgentExecutionLifecycle<T>`（`onStart` / `onPrepared` / `onResult` / `onComplete` / `onError` / `onCancel` / `close` 强一致回调）、Spring AI `Advisor`（工具循环内每轮模型调用前）、`GuardedToolCallback`（单工具前后）、`ExecutionEventSink`（旁路过程事件，失败不影响主结果）以及 `TaskRunStreamSupport` / `streamExecution().toolsDrained()`（流式任务落库与断连工具排空）。流式落库由业务按一致性级别选择：强一致业务状态在 `onResult`、`TaskRunStreamSupport` 或 `toolsDrained()` 后经短事务落库再交付终态（`Delta` 实时下发不阻塞，生命周期回调运行在 `Schedulers.boundedElastic()`，且严禁将大模型调用包进数据库事务）；审计、埋点与慢通知走 `ExecutionEventSink` 或异步队列并行处理。完整执行顺序、真实代码实例、注意事项及已知缺口见[执行生命周期与业务钩子指南](execution-hooks.md)。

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

**Booking 的恢复。** `AgentClient` 与 `AgentRuntime` 的 `streamExecution(request)` 提供独立的 `toolsDrained()`。只在已关闭受管同步工具入口、且已进入的回调全部退出后完成；普通 `answerStream` 无需改写。Booking 在正常、异常、取消后共享一次写回，在独立订阅上调度 JDBC，保留任务更新和输入请求两条事件；不为统一写法迁移到 `TaskRunStreamSupport`。错误通知无需等待写回，恢复依据是已持久化的快照和事件。

**信号范围。** 工具退出不等于后台任务、远端已接收的异步请求、模型或资源清理已停止；回调永久阻塞时不会提前放行。框架不承诺交易回滚、进程重启续跑或自动核对 `RUNNING`。业务明确选择开放输入、失败或人工核对；跨进程需要独立的执行隔离与恢复设计。

**交付与回放。** `AgentPublicAnswer` 与默认 `AgentSseSupport` 投影公开文本和状态，不序列化原始工具证据。自定义 mapper 同样要按接收者权限投影，诊断和审计日志另设访问与脱敏策略。`TaskRunSseSupport` 用 `Last-Event-ID` 或 `after` 解析游标并封装应用投影；客户端先读取快照再补齐事件，按游标去重，不自动重投过期输入。这是持久业务事件回放，不是重传每段模型输出，也不是 SSE 恰好一次交付。

## 6. 外部系统与观测

### MCP 接入

已有 MCP 服务只需要客户端模块。由可信部署选择连接和工具上限，由应用凭据服务按当前认证主体换取目标 token，再用 `McpAgentTools.prepare` 接到请求准备阶段。连接、凭据解析和发现资源按执行管理；配置、令牌和工具权限不能由用户正文或模型选择。普通业务 HTTP 的独立适配可使用 MCP adapter；该服务仍须校验入站身份、委托范围、下游授权。默认远程 HTTP 传输要求 HTTPS，loopback 可用于本机联调。客户端、适配模块和 RuoYi 的接入入口统一见[快速开始](api-quickstart.md#5-按需运行示例)。

### 检索与观测

可以直接使用 Spring AI RAG，并用 `RetrievalEvidenceQueryAugmenter` 记录实际交给查询增强器的来源。来源存在不证明每个回答断言被支撑，应用自己控制资料权限和输出投影。执行 ID 串起生命周期、工具、检索和日志；内部执行事件、客户端回答流和持久任务事件是不同协议。使用上下文诊断时不要默认暴露原始正文、密钥或敏感数据。

客服样例对照两种检索路径：退款政策由应用在模型生成前读取，排障手册由模型按需调用工具。两条路径共用服务端检索授权规则和公开来源投影；普通会话不需要任务状态，每次模型调用都受输入预算约束。样例入口见[快速开始](api-quickstart.md#5-按需运行示例)。

PostgreSQL/pgvector 样例展示另一侧的知识生命周期：按资料结构分块，事务内入库和检索验收，再显式切换生效版本。查询同时约束租户、生效版本和文档可见性。导入和发布代码留在样例，不引入 Agent 运行时依赖，也不替业务做鉴权或审批。样例入口见[快速开始](api-quickstart.md#5-按需运行示例)。

MDS 助手展示业务应用侧查询审计与 Micrometer/Prometheus 指标接线。框架现有 `Observation` 和 `ExecutionEventSink` 观测 Agent 执行及工具调用，MDS 的审计身份、planner 结果、MDS 来源和业务权限状态仍由应用记录。Actuator 端点、管理端口、审计库连接和保留策略属于应用部署配置，不作为框架默认值。具体配置见[快速开始](api-quickstart.md#mds-助手观测)。

**范围。** 框架不新增登录系统、历史保留策略、分布式工作流或审计平台。两阶段审批通用化、结构化自动修复重试和更多媒体不是本期能力。需要可运行的接线、测试命令和样例入口，见[快速开始](api-quickstart.md)。

框架提供 `AgentExecutionMetrics` recorder 及 `MicrometerAgentExecutionMetrics` 适配，按执行关联记录耗时、结果状态、工具调用量和 provider 明确返回的 token。没有 usage 时只记录 unknown，不进行 token 或费用推算。实现通过自动配置注入 `MeterRegistry`，业务应用可以替换 recorder 并提供业务能力标签，框架不定义告警阈值、价格、预算或领域含义。

框架和 MDS 助手的后续事项及完成状态统一跟踪在[TODO 文档](todo.md)，包括查询目录生命周期观察接口。只有第二个独立业务应用实际复用查询目录并确认相同指标需求后，才评估增加框架扩展；通用机制不携带业务参数、凭据、用户身份或领域错误解释。

旧设计与阶段验收保留在 Git 历史，例如 `git show 81b4080:docs/business-agent-api-assessment.md`；不作为当前 API 指南。
