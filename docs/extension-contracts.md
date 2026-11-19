# 框架定位与扩展边界

agent-platform 提供可复用的 Agent 执行机制。接入项目用于验证机制和扩展点是否足够；框架 API、默认行为和依赖不能绑定某个项目的实体、返回协议或存储结构。

## 依赖方向

业务应用依赖框架，并实现框架定义的扩展接口。框架的 core、spring-ai、web 模块不依赖业务工程，不检查业务实现类、不解析业务私有字段，不根据应用名称选择分支。demo/sample 仅演示接入，不进入框架默认装配。

| 变化点 | 框架提供 | 应用实现 |
| --- | --- | --- |
| Agent 定义来源 | AgentRegistry 查询 SPI | 数据库、缓存、版本、模型变体与访问校验 |
| 请求内容 | 受治理的 AgentRequestPreparer、显式准备结果、原生 configure、Spring AI Advisor | Prompt、RAG、记忆、领域上下文 |
| 工具可见性 | AgentToolResolver 策略 | 类别筛选、租户范围、角色能力、允许委派的目标 |
| 工具副作用授权 | 原生 ToolCallback、工具调用管理器的接入能力 | 业务鉴权、参数校验、沙盒、审批、执行前拒绝 |
| 工具返回含义 | ToolResultPolicy SPI | 自有错误码、结果标签与业务失败约定 |
| 回答与来源约束 | EvidencePolicy、显式来源记录 | 领域事实判断和交付规则 |
| 观察与提交 | ExecutionEventSink、AgentExecutionLifecycle | 追踪/审计存储、消息事务、业务清理与失败处理 |
| 连续执行 | BoundedExecutionLoop.Continuation 策略 | 完成度判断、下一轮输入、进度存储 |
| 交付协议 | 原生响应、通用事件和可选 web 适配 | 既有 SSE 标签、卡片、业务结果收据 |

执行上下文、父子关联、预算、deadline 和取消传播属于通用机制。业务可配置其参数，普通扩展钩子不能绕过执行限制。业务会话、任务实体和恢复决策由应用持有。

## 请求准备与固定顺序

普通调用仍可直接 `runtime.chatResponse(AgentRequest.builder("问题").agentId("assistant").build())`。需要动态内容时，通过 `AgentRequest.Builder.prepare((input, context) -> result)` 组合准备策略，不继承模板基类，不自行驱动执行步骤。

```java
var request = AgentRequest.builder("问题")
    .agentId("assistant")
    .prepare((input, context) -> {
        context.ensureActive();
        return AgentPreparationResult.builder()
            .system(new SystemMessage("使用本轮允许的参考资料"))
            .toolContext(Map.of("lookupAllowed", true))
            .build();
    })
    .build();
var response = runtime.chatResponse(request);
```

固定顺序为校验、上下文工厂与注册表解析、绑定目标、生命周期 onStart、prepare、onPrepared、基础 configure、显式结果、保留身份/记忆参数、工具 resolver、模型执行、准备资源释放、成功终态回调及生命周期资源关闭。准备资源释放失败时执行进入失败终态，不调用生命周期 onComplete；生命周期 onComplete 失败时仍触发已登记的异常终止通知。Runtime 和已绑定 AgentClient 的文本、原生及结构化入口共用装配；每次订阅重新准备。无 prepare 时使用空结果，仍触发 onPrepared；准备失败不调用 onPrepared 或模型。onPrepared 只接收结果与治理视图，不能换目标或直接启动原生请求。

`AgentPreparationInput` 提供绑定后的 metadata、原始 message 和只读 context Map。其值可含可信应用运行绑定，并非深度不可变。准备结果显式提供 system/user/options/advisors/toolContext/memoryConversationId：未设消息、options、memory 表示保留，空结果不表示禁用工具；工具始终由 resolver 决定，返回空工具集合会覆盖默认工具。准备 options 不接受直接挂载工具或 toolContext。

准备消息替换本轮槽，保留历史和工具消息；它们是成品文本，不再解释模板占位符。options 以请求副本替换基础 options，不做字段合并；内置复制支持标准 DefaultChatOptions、DefaultToolCallingChatOptions 和可选 OpenAiChatOptions。不支持的 provider 可通过 `options(value, copier)` 显式提供线程安全深复制函数；build 和每次读取均验证返回值非空、非原对象且保持具体类型，并执行相同工具门禁。嵌套可变值的深复制由复制器负责，框架无法通用验证整个对象图。无复制器的未知类型仍拒绝。消息 metadata、媒体字节及内置 options 可变字段复制，Advisor 与 toolContext 中的可信运行引用按请求归属传递。同实例 Advisor 去重，不按类型合并，保持 Spring AI 的 order。Spring AI 默认 RequestSpec 的内部槽适配封装在平台内；自定义 RequestSpec 使用消息替换时明确拒绝。

context 顺序为静态值、factory 覆盖、准备值覆盖，平台执行上下文最后写入；请求与准备上下文不得占用平台保留键。记忆优先级为准备 memory、请求 memory，再保留 configure；执行 conversationId 不隐式成为记忆 ID。

准备、onPrepared、模型和工具共享 execution-timeout；流式另受 stream-idle-timeout，普通同步调用不受流空闲限制。子调用沿用父剩余 deadline/预算。没有额外 preparation-timeout，准备不重置期限。onStart 与终态清理等待沿用原有期限边界。

`AgentPreparationContext.remaining/ensureActive` 提供期限和活动门禁；`register(AutoCloseable)` 移交唯一关闭所有权，返回句柄提前 close 会解除并关闭，同一资源按实例最多关闭一次；迟到登记立即关闭。`onTermination(Runnable)` 只在取消、错误或超时通知，返回句柄只解除通知，正常完成不触发。用户回调锁不阻止终止标记及资源关闭；工厂迟到返回的对象仍有唯一清理所有者。一个资源关闭失败仍关闭其余资源，失败作为主错误的 suppressed 信息保留。

应用须登记实际 I/O 取消句柄或设置不超过 remaining 的下游期限，不能以 Future.cancel、Reactor timeout 或工作线程中断当作实际 I/O 已停止的证明。应用节点排空 scope 应仅接异常终止桥接，不能放入会在正常模型完成时关闭的资源列表；会话提交和交付继续由应用负责。

`AgentClient/AgentRuntime.streamExecution(request)` 的 `toolsDrained()` 不依赖 SSE 交付，且不会启动 Agent。该信号只证明已关闭本执行树的受管同步工具入口，且由工具选择器或 `AgentRequestContext.wrap(...)` 装饰的回调都已退出；不证明模型、准备回调、资源清理或工具外的后台 I/O 已停止。新调度的业务收尾不应阻塞信号发出线程；持久化失败、业务状态选择和跨进程恢复仍由应用定义。

离线可运行示例：`PreparedAgentExample`；验证命令 `mvn -o -B -ntp -pl agent-platform-demo-app -am test -Dtest=PreparationExampleTest -Dsurefire.failIfNoSpecifiedTests=false`。输出 `system=Use permitted references; tools=[lookup]`，展示无需 Lingclaw 类型的准备与动态工具选择。

## 工具结果 SPI

`ToolResultPolicy.status(tool, rawResult)` 只在原生回调正常返回后调用，允许按工具和原始返回值判定 SUCCEEDED/FAILED。默认策略表示回调正常返回，不解释任何业务文本、JSON 字段或错误码。抛出的工具异常始终记为 FAILED，不交给该 SPI 改判。

应用声明一个 ToolResultPolicy Bean，默认执行器自动使用；手工构造执行器时通过构造器传入。实现须线程安全且返回非空状态，原始工具返回值仍原样交给模型或调用者。策略影响工具证据及 ToolCompleted 事件，不自动改变整个 Agent 的终态，允许模型根据业务失败结果继续处理。

策略抛错或返回 null 时，本次执行失败，工具记为 FAILED；已发生的工具副作用不会回滚，平台不重试。调用前授权应由工具或调用管理器处理，不能通过事后的结果判定补做授权。

## 来源记录与交付边界

`StrictEvidencePolicy` 只要求本次存在至少一条成功工具或检索来源，不判断来源是否支持回答中的每个事实，也不判断来源与问题是否相关。逐项事实判断由业务通过 `EvidencePolicy` 等接入；默认的工具成功状态仅表示回调正常返回，业务失败协议由 `ToolResultPolicy` 解释。

`EvidenceToolCallback` 会把工具参数和正常返回结果记录到来源轨迹，文本 Answer 和默认 SSE 的完成/执行错误结果可以携带这些记录。工具上下文不会因此整份写入证据，但参数和正常结果中的敏感字段不会自动脱敏。应用应在工具输出边界只返回允许模型读取的数据，并在自定义结果映射或 SSE mapper 中按接收者权限裁剪来源记录；公开错误文案不代表已有来源记录也已脱敏。

`EvidenceTrace.snapshot()` 复制列表，不深复制记录内部的 Map 或结果对象。请求内的来源轨迹不提供不可篡改审计保证；业务传入的可变对象须保持稳定，需要长期审计时应自行生成稳定的序列化副本并接入审计存储。

## 托管执行生命周期

聊天入口统一接收 AgentRequest。文本 answer/answerStream 的第二参为 `Supplier<AgentExecutionLifecycle<Answer>>`；`AgentRuntime.chatResponse/chatResponseStream`、`AgentClient.chatResponse/chatResponseStream` 和 `AgentRequestContext.callAgent` 的第二参为 `Supplier<AgentExecutionLifecycle<ChatClientResponse>>`。这些入口复用执行器已有的生命周期机制；未传入时保持原有行为。

工厂只创建对象，资源申请放在 `onStart`。执行通过注册表查询、子调用授权和预算检查后才启动钩子；启动失败仍调用 `onError` 和 `close`。同步调用在 `onResult`、`onComplete` 及清理成功后交付响应，任一阶段失败会使执行失败。流式 `onResult` 处理每个原生响应片段，已交付片段不会因后续失败撤回，`onComplete` 可用于最终提交。

钩子串行执行，清理最多一次；取消走 `onCancel` 和 `close`，清理可能晚于取消通知。业务应在清理中核对资源所有权，只释放自己申请成功的资源。模型执行的超时计时不覆盖 `onStart` 和终态清理等待；阻塞式存储/资源调用应由应用设置自身超时，不能把取消视为远端事务回滚。

框架不规定业务资源类型，也不存储钩子的业务状态。应用可用同一机制管理会话、追踪关联、结果入库或事务，观察通知继续使用 `ExecutionEventSink`。

## 结构化结果与局部执行上限

`AgentClient/AgentRuntime.entity(request, Class<T> 或 ParameterizedTypeReference<T>, lifecycle)` 复用托管同步请求装配及工具治理。类型化生命周期接收转换后的 T；转换异常仍携带执行 ID 和已收集证据，成功提交前完成转换。与原生响应相同，不应用文本 EvidencePolicy 或文本输出长度限制，不把 JSON 解析成功当作业务字段校验。没有将不完整 JSON 片段当作 DTO 的 entityStream 接口。

`AgentDefinition` 与 `AgentRequest` 的可选 executionPolicy 共用不可变 `AgentExecutionPolicy`，字段为空表示继承。全局执行器、定义、请求上限逐字段取最严格值；子执行再受父剩余 deadline、所有祖先调用预算及相对深度约束。每个执行的工具和子调用计数涵盖该执行的全部后代，拒绝的尝试不退还已经扣减的计数。局部策略不改变注册表查询或生命周期启动/清理的原有期限边界；可选 `AgentExecutionScope` 另行叠加跨轮总预算及覆盖查询的绝对期限，保留阻塞生命周期钩子的等待边界。策略与 scope 由可信业务代码提供，不直接绑定外部请求体。并行批次及作用域的具体契约见 [场景接入指南](agent-scenarios.md)。

## 扩展原则

新增能力先确认属于跨应用可复用的机制，还是某个应用的决策。前者进入框架；后者通过现有 SPI/钩子实现。仅在现有扩展点无法表达实际变化时增加小而明确的接口，避免为单个项目增加配置分支或通用插件总线。

通用实现和业务适配分别验证：框架测试使用独立工具与结果约定；应用测试验证自己的 SPI 实现及协议兼容。另一应用应能在不修改框架源码的情况下接入。
