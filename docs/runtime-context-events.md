# Runtime 上下文与执行事件

首次接入见 [API 快速上手](api-quickstart.md)，包含入口对照、定义 builder、注册方式及可运行示例。

平台已提供原生请求托管、Agent 注册与路由、独立执行上下文、受限子 Agent 委派和有界续传。Lingclaw 使用这些能力运行主对话与子 Agent；会话存储、完成度判断、工具授权和 SSE 协议留在应用侧。

框架的通用定位、依赖方向和 SPI 清单见 [扩展边界](extension-contracts.md)。业务接入不能使框架依赖其实体、错误标签或协议。

## 职责与设计模式

| 组件 | 使用的模式 | 平台职责 | 应用职责 |
| --- | --- | --- | --- |
| `AgentRegistry` | 注册表、查询端口 | 按 ID 取得定义 | 从数据库构建、缓存和更新定义；校验访问权限 |
| `AgentClientFactory` | 工厂 | 绑定 Client、工具 resolver、回答策略 | 创建带模型、MCP、Advisor 配置的 Client |
| `AgentToolResolver` / `EvidencePolicy` | 策略 | 在执行链中应用可替换策略 | 按可信主体选择工具、解释业务返回值 |
| `ToolResultPolicy` | 结果判定 SPI | 将状态统一用于工具证据与 ToolCompleted | 解释自身工具的业务失败约定；原始返回值不变 |
| `ExecutionMetadata` / `ExecutionContext` | 不可变上下文 | 生成执行 ID，显式传递关联信息 | 提供可信会话、主体、租户与工作目录 |
| `EvidenceToolCallback` | 装饰器 | 记录证据和工具开始/结束通知 | 原生工具、参数校验和最终权限校验 |
| `ExecutionEventSink` | 观察端口 | 发布有序的执行通知 | 事件存储、脱敏、重试与前端协议映射 |
| `AgentExecutionLifecycle` | 生命周期回调 | 管理开始、结果、终态与清理 | 必须影响执行成功与否的业务提交 |

没有引入通用插件总线、额外执行器或业务实体父类。运行时复用原来的执行器、工具装饰器和生命周期。

## 调用与上下文

`ExecutionMetadata` 是业务入口传入的值对象，字段为 `agentId / conversationId / subjectId / tenantId / workDir`。未使用的字段可以为空；直接使用通用执行器时也不要求 Agent ID。`ExecutionContext` 由平台在每次调用或实际订阅时创建，包含新生成的 `executionId` 和该元数据。

```java
var request = AgentRequest.builder(message)
    .agentId(agentId)
    .conversationId(conversationId)
    .memoryConversationId(memoryId)
    .subjectId(subjectId).tenantId(tenantId).workDir(workDir)
    .toolContext(toolContext)
    .build();
var stream = runtime.answerStream(request, () -> new BusinessTaskLifecycle(taskId));
```

BusinessTaskLifecycle 由业务实现。conversationId 与 metadata 只设置执行关联，memoryConversationId 独立设置原生记忆参数；两者互不清除，设置顺序不影响另一类参数。Client 仍须安装记忆 Advisor，并按其契约显式提供记忆 ID。平台不自动加载历史或根据 workDir 访问目录；关联信息不是权限凭据。

AgentDefinition Bean 自动汇总进默认 `InMemoryAgentRegistry`，重复 ID 启动失败。默认 Bean 以 `MutableAgentRegistry` 类型暴露，可在运行时注册、替换和移除定义；`AgentRuntime` 只依赖查询接口 `AgentRegistry`。应用提供自定义 `AgentRegistry` Bean 时，默认实现自动退让；自定义目录需自行负责定义发现和更新，框架不会把 AgentDefinition Bean 再自动写入该目录。没有定义且有唯一或 @Primary Client 时生成 default 定义。有唯一或 @Primary 定义时提供绑定 Service，多个定义可用 Runtime 路由。配置的唯一来源为 AgentDefinition，factory 只提供 create(definition)。

同步和流式入口都在方法调用时完成消息及 ID 校验，非法输入在 SSE 适配前抛 AgentRequestValidationException。同步立即解析定义，流式每次订阅重新解析；查询均在 boundedElastic，并独立受 registry-lookup-timeout 限制。每次订阅读取当前定义、创建本次工具上下文及新执行 ID，一次已开始的执行不受后续定义替换影响。未订阅不查询、不启动生命周期或事件。

注册表通过 find(id, request) 接收本次问题及上下文快照。toolContextFactory 在一次调用/订阅内只求值一次，注册表、resolver 和工具共享该值。查询超时/取消会尝试中断，晚返回不会再启动模型；执行前失败没有 executionId 或 Started。查询时钟与后续模型执行分别计时，execution-timeout 不含注册表查询。数据库和资源调用仍需原生超时，身份不能依赖 ThreadLocal。

旧聊天长参数与 Runtime execute/executeStream 已移除；两类聊天入口都接收 AgentRequest，任意自建操作使用 AgentRequestExecutor.call/stream。

文本入口通过以下路径传递同一个 `AgentRequestContext`：

- 生命周期：`onStart(context)`；
- 工具选择器：`AgentRequestContext.fromContext(request.context())`；
- 原生 Advisor：`AgentRequestContext.from(request)`；
- 原生工具：`AgentRequestContext.fromContext(toolContext.getContext())`。

随后调用 `context.executionContext()` 读取不可变关联信息。文本入口覆盖保留键 `AgentRequestContext.ADVISOR_CONTEXT_KEY`，其他工具上下文保持原值。元数据不拼进 Prompt，也不依赖 ThreadLocal；原生执行器仍由应用显式构造请求。ToolContext 不会自动跨 HTTP/MCP 传到远程服务。

## 本地调试日志

将 `logging.level.quick.start.boot.agentplatform` 配置为 `DEBUG`，可在应用已有的 SLF4J 日志出口查看下列记录，无须额外注册 `ExecutionEventSink`：

| 日志前缀 | 可查看的信息 |
| --- | --- |
| `agent.context.assembly` / `agent.context.section` | 每轮装配的来源数、保留消息数、替换段数，各段加载、跳过、失败及字符数、耗时 |
| `agent.context.budget` | 输入估算、输入上限、预留输出、安全余量、按优先级省略的段及最终接受或拒绝决策 |
| `agent.state.patch` | 观察与当前版本、通过或显式 rebase、澄清、拒绝、字段冲突及 CAS 保存冲突 |
| `agent.rag.evidence.recorded` | 成功送入查询增强器并写入证据轨迹的文档数、来源数 |

上下文、预算和 RAG 日志带 `executionId`；普通 ChatClient 未携带平台执行上下文时标为 `unmanaged`，不会因此要求接入 Runtime。补丁工具入口关联 `executionId` 与 `taskId`，协调器用 `taskId` 记录内部审查和保存过程。段 ID 和任务 ID 的控制字符会被替换，段 ID 最多输出 128 个字符。

日志不输出 Prompt、用户消息、状态值、补丁值、澄清问题、业务拒绝原因、文档正文和来源 metadata；失败只输出异常类型。Token 数来自应用提供的估算器，不代表供应商的最终计费。预算省略只针对显式标记为可省略的上下文段，不是摘要压缩；证据记录数也不证明模型实际引用了资料。应用的文件 Appender 仍需允许 `DEBUG` 级别才能落盘。

## 执行事件契约

在 Spring 应用提供一个 `ExecutionEventSink` Bean，默认执行器会自动使用；未提供时使用 NOOP。若应用自行创建执行器，则显式通过构造器传入 Sink。多个存储或审计目的端由业务在一个 Sink 中组合。

每个事件包含 `ExecutionContext / sequence / occurredAt`。序号在同一次执行内从 1 开始，工具与模型可能切换线程，但通知在该执行内串行。不同执行可同时调用同一个 Sink，因此实现必须线程安全。

| 事件 | 触发时机 |
| --- | --- |
| `Started` | 平台创建执行状态后、业务生命周期启动前 |
| `ToolStarted` | 包装后的原生工具即将执行；含独立 `toolCallId` |
| `ToolCompleted` | 工具成功或失败，含配对 ID 和状态；不含参数或返回正文 |
| `Delta` | 文本流通过长度检查和流式回答策略后的片段；普通原生流不自动转为文本 |
| `Completed` | 执行及成功生命周期结束；`blocked` 表示回答策略是否拦截 |
| `Failed` | 执行或生命周期失败；只记录异常类型与是否超时 |
| `Cancelled` | 流订阅取消，不代表远端副作用回滚或异步清理已结束 |

一次已启动执行只发布一个终态。终态后丢弃迟到的工具和文本通知；因此取消时已开始的工具可能只有 `ToolStarted`，不能把缺失的结束通知推断为工具未执行。执行前的输入/注册表错误不会伪造一个执行 ID 或 Started。工具失败被业务恢复时可以继续执行，最终 Completed 不会抹掉已有的失败工具事件。

事件通知是进程内、尽力交付：Sink 同步调用，应快速返回；其异常被隔离并只记录类型。慢 Sink 仍会拖慢调用，平台不提供内置异步队列、磁盘日志、投递确认或恰好一次语义。需要可靠审计时，业务实现自己的队列/重试；需要“写库失败必须阻止成功”的任务提交，使用 `AgentExecutionLifecycle.onResult/onComplete`。事件是观察接口，不是授权或阻断钩子。

`AgentExecutionEvent` 与现有 `AgentStreamEvent` 分开：前者用于执行观察，后者仍承载对外文本流 Start/Delta/Complete 和最终 Answer。执行 Completed 不携带业务返回对象，业务要存最终回答应使用生命周期；不把任意原生响应序列化为审计载荷。业务发送任何事件到前端前，应筛选身份、工作目录和内部工具名等字段。

## 原生请求托管与子 Agent

Runtime 的 answer/answerStream/chatResponse/chatResponseStream/entity 查询注册表后由平台创建请求，调用业务 configure 配置 Prompt、记忆及资源，再执行 resolver。`AgentRegistry.find(id, request)` 默认委托静态查询，数据库适配器可以按可信请求快照选择模型变体。业务不自行调用 `.call()` 或 `.stream()`。entity 还在执行边界内完成 Spring AI 原生结构化转换，支持 Class 与 ParameterizedTypeReference，类型化生命周期接收转换后的值。

托管同步/流式入口及 `context.callAgent` 支持原有 `AgentExecutionLifecycle<ChatClientResponse>` 工厂。业务资源在 `onStart` 申请，在 `onResult` 读取原生响应并保存业务结果，在 `close` 释放；钩子失败进入该执行的失败路径。子执行授权、预算或定义查询拒绝时不启动业务生命周期。取消清理可异步完成，钩子的阻塞式存储调用需自行限时，完整契约见 [extension-contracts.md](extension-contracts.md)。

`ManagedToolsAdvisor` 在工具循环前替换 ToolCallingChatOptions 的 callbacks 并绑定本次可信 ToolContext，防止默认工具或配置回调追加的工具绕过选择器；复制原 options 类型，不丢失供应商参数。业务的工具安全管理器继续在实际副作用前做最终授权。原生响应完整保留，不应用文本 Answer 的证据裁剪或生成业务协议。

选中的 `AgentDelegationTool` 显式声明可委派目标。工具通过当前 `AgentRequestContext.callAgent` 发起子执行，未选目标、超出深度或调用预算均在子模型执行前拒绝。平台生成 `rootExecutionId / parentExecutionId / depth`，子执行继承父身份和会话关联、根 deadline 和共享预算，不继承父记忆参数、工具或额外上下文；子请求可显式指定自己的记忆参数与 toolContext。子回答作为委派结果返回，不计入父工具事实证据。

`AgentExecutionLimits` Bean 可覆盖默认的 256 次工具调用、32 次子调用、4 层深度；一次委派也占用一次工具预算。定义和请求的可选 `AgentExecutionPolicy` 可进一步收紧执行/空闲期限及调用上限，字段为空表示继承，全局、定义、请求逐字段取最严格值。子执行同时扣减自身和所有祖先的子树预算，深度按相对该执行的后代层数判断；期限取自身和父剩余期限的较小值，不能重新获得预算或重置根期限。取消根订阅会结束执行上下文并取消阻塞子调用，取消不保证不可中断远程操作的副作用回滚。所有同步 Agent 入口在 boundedElastic 执行，使用 `sync` 事件模式，与流式和 executor.call 统一受执行期限限制。业务自建请求使用 `AgentRequestExecutor.call/stream`。

所有 Runtime 注册表查询均在 boundedElastic 独立限时（registry-lookup-timeout）；子查询进一步受父剩余期限及取消约束。

## 有界续传与 Lingclaw 适配

core 的 `BoundedExecutionLoop` 管理首轮加 maxContinuations 次续传、顺序执行、阶段间取消检查及停止原因。`Continuation` 策略提供完成判断和下一轮准备；执行或准备失败直接传播，不隐式重试。取消可阻止后续阶段，当前轮仍由执行器取消；取消与已进入的业务写入不能视为原子操作。

Lingclaw 提供数据库 Agent 配置、Prompt/RAG/记忆 Advisor、工具授权与沙盒、子任务收据、TaskResumeService 判断、消息持久化和既有 SSE 标签适配。Harness 启用时，业务 `LingclawExecutionEventSink` 把执行与工具通知存为 AGENT_EVENT span，不复制正文与凭据。通知仍为尽力交付，慢数据库会增加延迟；不提供崩溃恢复或可靠审计保证。

默认续传每轮独立创建根执行和预算；一轮中的所有子执行共享该轮预算。可选 `AgentExecutionScope` 在其上叠加跨轮总期限、根轮次与工具/子调用预算，并只允许一个活动根执行；子执行可通过 `callAgents` 按批次并发上限调度，结果保持输入顺序。关闭 scope 取消活动等待。实际 I/O、生命周期钩子等待边界和失败模式见 [场景接入指南](agent-scenarios.md)。没有持久化调度、并行 DAG 或通用会话数据库。

## 后续扩展

按实际业务需求扩展可靠事件投递和持久化任务恢复；不把 Lingclaw 的数据库实体或协议搬进框架。

确定性测试覆盖上下文传递、真实 Spring AI 工具循环、重复订阅与配置更新、并发隔离、父子关联、预算/深度拒绝、工具事件配对、策略拦截、监听失败与提交失败的区别，以及取消、超时和有界续传。模型、数据库与外部工具使用替身，外部服务仍需部署环境验收。
