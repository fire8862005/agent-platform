# Runtime 上下文与执行事件

平台已提供原生请求托管、Agent 注册与路由、独立执行上下文、受限子 Agent 委派和有界续传。Lingclaw 使用这些能力运行主对话与子 Agent；会话存储、完成度判断、工具授权和 SSE 协议留在应用侧。

框架的通用定位、依赖方向和 SPI 清单见 [扩展边界](extension-contracts.md)。业务接入不能使框架依赖其实体、错误标签或协议。

## 职责与设计模式

| 组件 | 使用的模式 | 平台职责 | 应用职责 |
| --- | --- | --- | --- |
| `AgentRegistry` | 注册表、查询端口 | 按 ID 取得定义 | 从数据库构建、缓存和更新定义；校验访问权限 |
| `AgentChatServiceFactory` | 工厂 | 绑定 Client、工具 resolver、回答策略 | 创建带模型、MCP、Advisor 配置的 Client |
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
var metadata = new ExecutionMetadata(agentId, conversationId, subjectId, tenantId, workDir);
var stream = runtime.answerStream(metadata, message, toolContext,
        prompt -> prompt.advisors(advisor -> advisor.param("conversationId", conversationId)),
        () -> new BusinessTaskLifecycle(taskId));
```

示例中的 `BusinessTaskLifecycle` 由业务实现；会话记忆 Advisor 需要业务显式安装在 Client 中。平台不会根据 `conversationId` 自动加载历史，也不会根据 `workDir` 访问或切换目录。这些字段只是关联信息，不是权限凭据，不能直接采信 HTTP 客户端或模型传入的身份。

Runtime 的同步和流式入口均在方法调用时完成文本输入校验，非法输入在进入注册表或 SSE 适配前抛出 `AgentRequestValidationException`。同步入口随后立即查询注册表；流式入口在每次订阅时通过 `boundedElastic` 查询，同一 Flux 重复订阅会读取当前定义并创建新的执行 ID。一次已开始的执行保持自己的定义，不受后续替换影响。未订阅不会查询定义或产生执行事件。注册表默认是空的，自动装配不会把默认 Client 隐式登记为 Agent。

流式注册表查询独立使用 `agent.stream-idle-timeout` 限制等待，包含排队等待执行的时间；超时发出 `TimeoutException` 并尝试中断查询，取消订阅也会取消查询。即使数据库调用不能中断、后来才返回定义，也不启动模型执行。查询发生在执行器启动前，因此查询失败、超时或取消均没有执行 ID 和执行事件；业务入口按自己的协议处理这些错误。查询时限与随后执行器的空闲/总时长限制分别计时，`agent.stream-max-duration` 不包含注册表查询；同步注册表查询的数据库超时仍由业务适配器配置。业务身份等信息显式提供，不能依赖查询线程继承入口的 ThreadLocal。

原有 `answer(agentId, message, context)` 入口继续可用，并自动携带 Agent ID。原有 `AgentChatService` 与通用执行器 API 继续可用，未显式提供元数据时为空。

文本入口通过以下路径传递同一个 `AgentRequestContext`：

- 生命周期：`onStart(context)`；
- 工具选择器：`AgentRequestContext.fromContext(request.context())`；
- 原生 Advisor：`AgentRequestContext.from(request)`；
- 原生工具：`AgentRequestContext.fromContext(toolContext.getContext())`。

随后调用 `context.executionContext()` 读取不可变关联信息。文本入口覆盖保留键 `AgentRequestContext.ADVISOR_CONTEXT_KEY`，其他工具上下文保持原值。元数据不拼进 Prompt，也不依赖 ThreadLocal；原生执行器仍由应用显式构造请求。ToolContext 不会自动跨 HTTP/MCP 传到远程服务。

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

`AgentRuntime.chatStream/chat` 查询注册表后由平台创建请求，调用业务 configure 配置 Prompt、记忆及资源，再执行 resolver。`AgentRegistry.find(id, request)` 默认委托静态查询，数据库适配器可以按可信请求快照选择模型变体。业务不自行调用 `.call()` 或 `.stream()`。

托管同步/流式入口及 `context.callAgent` 支持原有 `AgentExecutionLifecycle<ChatClientResponse>` 工厂。业务资源在 `onStart` 申请，在 `onResult` 读取原生响应并保存业务结果，在 `close` 释放；钩子失败进入该执行的失败路径。子执行授权、预算或定义查询拒绝时不启动业务生命周期。取消清理可异步完成，钩子的阻塞式存储调用需自行限时，完整契约见 [extension-contracts.md](extension-contracts.md)。

`ManagedToolsAdvisor` 在工具循环前替换 ToolCallingChatOptions 的 callbacks 并清空 toolNames，防止默认工具或配置回调追加的工具绕过选择器；复制原 options 类型，不丢失供应商参数。业务的工具安全管理器继续在实际副作用前做最终授权。原生响应完整保留，不应用文本 Answer 的证据裁剪或生成业务协议。

选中的 `AgentDelegationTool` 显式声明可委派目标。工具通过当前 `AgentRequestContext.callAgent` 发起子执行，未选目标、超出深度或调用预算均在子模型执行前拒绝。平台生成 `rootExecutionId / parentExecutionId / depth`，子执行只继承身份关联、根 deadline 和共享预算，工具、记忆和额外上下文由子定义及显式参数提供。子回答作为委派结果返回，不计入父工具事实证据。

`AgentExecutionLimits` Bean 可覆盖默认的 256 次工具调用、32 次子调用、4 层深度；一次委派也占用一次工具预算。取消根订阅会结束执行上下文并取消阻塞子调用，取消不保证不可中断远程操作的副作用回滚。原生同步托管使用 `sync` 事件模式，`call-timeout` 非零时限制调用；为零时使用 `stream-max-duration` 作为托管执行上限。子调用还受到父剩余期限限制，不能重置根期限。原有泛用 `execute/executeStream` 仍是业务自建请求的兼容入口。

原生 `chat` 的注册表查询也在 boundedElastic 独立限时（stream-idle-timeout）；子查询进一步受父剩余期限及取消约束。此处区别于旧文本同步入口的查询行为。

## 有界续传与 Lingclaw 适配

core 的 `BoundedExecutionLoop` 管理首轮加 maxContinuations 次续传、顺序执行、阶段间取消检查及停止原因。`Continuation` 策略提供完成判断和下一轮准备；执行或准备失败直接传播，不隐式重试。取消可阻止后续阶段，当前轮仍由执行器取消；取消与已进入的业务写入不能视为原子操作。

Lingclaw 提供数据库 Agent 配置、Prompt/RAG/记忆 Advisor、工具授权与沙盒、子任务收据、TaskResumeService 判断、消息持久化和既有 SSE 标签适配。Harness 启用时，业务 `LingclawExecutionEventSink` 把执行与工具通知存为 AGENT_EVENT span，不复制正文与凭据。通知仍为尽力交付，慢数据库会增加延迟；不提供崩溃恢复或可靠审计保证。

续传每轮独立创建根执行和预算；一轮中的所有子执行共享该轮预算。当前没有跨轮总预算、持久化调度、并行 DAG 或通用会话数据库。

## 后续扩展

按实际业务需求扩展跨轮 scope、可靠事件投递和持久化任务恢复；不把 Lingclaw 的数据库实体或协议搬进框架。

确定性测试覆盖上下文传递、真实 Spring AI 工具循环、重复订阅与配置更新、并发隔离、父子关联、预算/深度拒绝、工具事件配对、策略拦截、监听失败与提交失败的区别，以及取消、超时和有界续传。模型、数据库与外部工具使用替身，外部服务仍需部署环境验收。
