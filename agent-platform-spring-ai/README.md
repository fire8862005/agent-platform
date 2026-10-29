# Spring AI 请求增强

框架在 Agent 请求过程中提供工具选择、证据采集、执行生命周期、超时和结果处理。原生请求和响应由业务构造，不维护第二套 Spring AI API，也不限制业务使用模型、Advisor、结构化输出或多模态能力。

原生能力目录、RAG 接入示例和职责边界见 [Spring AI 扩展指南](../docs/spring-ai-extensions.md)。统一交付字段为 `evidence`，记录的 `kind` 区分工具结果和检索来源。

`AgentAutoConfiguration` 通过 Boot 的 `AutoConfiguration.imports` 发现，无须扫描平台包。各默认 Bean 在业务提供同类型 Bean 时退让。

按 ID 路由多个 Agent、传递请求元数据及接收执行事件，见 [Runtime 上下文与执行事件](../docs/runtime-context-events.md)。这些能力复用下述执行器和生命周期，默认不加载会话或持久化任务。

| 组件 | 职责 |
| --- | --- |
| `AgentRequestExecutor` | 通用执行边界，保留业务返回类型，统一生命周期、超时及执行异常 |
| `AgentRequestContext` | 本次 ExecutionContext、工具选择、工具装饰、来源记录和证据快照 |
| `AgentToolResolver` | 可选的场景工具选择，不执行工具或解释业务权限 |
| `EvidenceToolCallback` | 委托原生工具调用并记录成功/失败工具来源 |
| `AgentChatService` | 文本问答便捷组合，提供 Answer 和明确类型的 AgentStreamEvent |
| `AgentChatServiceFactory` | 显式绑定每个 Agent 的 Client、工具 resolver 和回答策略 |
| `AgentRegistry` / `AgentRuntime` | Agent 定义查询端口与按 ID 调用；业务决定定义来源及热更新 |
| `ExecutionEventSink` | 可选的执行观察端口；与业务必须成功的生命周期提交区分 |
| `AgentExecutionLifecycle<T>` | 可选的请求级业务资源、结果提交与终态扩展 |
| `EvidencePolicy` / `StrictEvidencePolicy` | 仅作用于文本入口的回答策略；默认放行，严格策略显式启用 |

## 原生请求接入

注入 `AgentRequestExecutor` 和业务配置的 `ChatClient`，在执行函数内部完成原生调用：

```java
ChatResponse response = executor.call(execution -> client.prompt()
    .messages(messages)
    .options(options)
    .advisors(spec -> spec.param("conversationId", conversationId))
    .call()
    .chatResponse());

OrderSummary summary = executor.call(execution -> client.prompt()
    .user("生成订单摘要")
    .call()
    .entity(OrderSummary.class));

Flux<ChatResponse> responses = executor.stream(execution -> client.prompt()
    .messages(messages)
    .stream()
    .chatResponse());
```

`messages`、`options`、会话 ID 和 DTO 均由业务提供。通用执行器不会补写 user/system/ToolContext，不执行文本长度校验、证据回答拦截或结果转换；完整 ChatResponse 的 metadata、usage 及原生流信号得以保留。流式不插入 start/complete 数据事件，也不累计正文。原生 API 的返回形式无需框架逐一适配。

同步执行函数必须完成操作并返回最终值；不要从 `call` 返回尚未执行的 Publisher、RequestSpec 或 ResponseSpec，否则延迟执行不在治理范围内。响应式操作通过 `stream` 返回 Flux，在每次订阅内创建原生请求。执行器会为每次订阅创建独立状态，取消向上游传播。

执行函数内可读取 `execution.executionId()` 和 `execution.evidence()`，并将它们组合到业务返回类型中；需要观测为业务拦截时调用 `execution.markBlocked()`。框架默认记录 `agent.execution` 日志和指标，不强制改变业务响应协议或持久化证据。

## 工具选择与证据独立使用

按场景选择工具：

```java
var toolRequest = new AgentToolRequest(message, context);
ChatResponse response = executor.call(execution -> client.prompt()
    .messages(messages)
    .toolCallbacks(execution.selectTools(toolRequest))
    .toolContext(toolRequest.context())
    .call()
    .chatResponse());
```

`selectTools` 调用业务或默认 resolver，校验 null、空工具名和重复名称，并将返回的工具包装成证据回调。自动配置的默认 resolver 返回空集合，不扫描容器内的 `ToolCallbackProvider`。应用通过 factory 显式绑定 provider，或声明自己的 resolver。

业务使用原生工具而不需要场景选择时，直接装饰 callbacks 或 provider：

```java
ChatResponse response = executor.call(execution -> client.prompt()
    .messages(messages)
    .toolCallbacks(execution.wrap(orderTools))
    .toolContext(context)
    .call()
    .chatResponse());
```

`orderTools` 可以是 `ToolCallback` 或 `ToolCallbackProvider`。装饰结果绑定本次轨迹，只在本次执行使用，不缓存为 Client 默认工具或单例。已有 `@Tool` 对象可以通过 `ToolCallbacks.from(bean)` 转成原生 callbacks 后逐个装饰。

通过 Client 默认配置、原生 `.tools()`、工具名称解析或 Advisor 动态添加且未被装饰的工具仍可以执行，但不会自动产生平台证据。框架未接管最终工具解析/执行器，不能宣称自动覆盖所有工具；需要采集证据的回调使用本次 `wrap` 或 `selectTools`，避免重复包装或重复注册。无工具、手动工具循环和非文本结果均可使用通用执行器，工具循环仍由业务所选 Spring AI 模式负责。

工具较多时可组合工具组：

```java
@Bean
AgentToolResolver agentToolResolver() {
    var groups = AgentToolGroupRegistry.builder()
        .providerGroup("customer", customerTools)
        .providerGroup("order", orderTools)
        .build();
    return AgentToolGroupResolver.byContext(groups, "domain");
}
```

领域识别、分类器、可信主体和最终授权属于业务。未知组返回空集合。`AgentToolRequest` 对业务 context 做浅层只读快照，null 按空 Map 处理；嵌套值由业务保证稳定。context 不自动变成下游凭据。

## 文本便捷入口与配置优先级

只需要文本问答时注入 `AgentChatService`，使用 `answer(message, context)`、`answerStream(message, context)`，或第三个参数 `Consumer<ChatClient.ChatClientRequestSpec>`：

```java
var answer = agent.answer(message, context, request -> request
    .system("你是订单助手")
    .messages(history)
    .options(ChatOptions.builder().temperature(0.1).build()));
```

文本入口创建 RequestSpec、执行配置函数，再调用 `.user(message)`、`.toolCallbacks(选中并包装的工具)`、`.toolContext(context)`。平台会在 ToolContext 放入一个保留的 `AgentRequestContext` 值，供应用 Advisor 读取本次 execution；它不会进入模型消息，业务工具应忽略该保留键。当前 user 文本以 message 为准，历史消息保留，工具按原生规则合并，ToolContext 同名字段以参数 context 为准。resolver 看不到配置函数额外加入的 context。配置函数只配置请求，调用由便捷入口完成。需要完全自主构造输入输出时，使用通用执行器。

业务可声明自己的 `ChatClient` Bean 配置共享 system、options 和 Advisor。默认 Client 仅在 `agent.system-prompt` 非空时设置 system，默认不强制业务提示；业务声明 Client 后该属性不再自动应用。只有单一候选 Client（或明确的 `@Primary`）时才自动提供默认文本服务；多个 Client 且没有主候选时不猜测绑定关系。

每个 Agent 显式绑定自己的 Client 和工具：

```java
@Bean
AgentChatService orderAgent(AgentChatServiceFactory factory,
        @Qualifier("orderClient") ChatClient client,
        @Qualifier("orderTools") ToolCallbackProvider tools) {
    return factory.create(client, tools);
}
```

`factory.create(client)` 创建无工具的文本 Agent；`factory.create(client, resolver, policy)` 可绑定该 Agent 专属的选择器和策略。factory 不查找其他 provider、业务 Advisor 或容器中的策略，省略策略时使用新的通用 `EvidencePolicy`。Advisor、记忆和模型选项继续在应用 Client 中配置，各 Agent 无须共同启用。`AgentRuntime.chat/chatStream` 已通过注册表托管原生请求与受限子 Agent 委派，父子执行共享预算、期限和取消；业务边界、使用方式和限制见 [运行时文档](../docs/runtime-context-events.md)。

工具自身的错误码或返回标签由应用通过 `ToolResultPolicy` Bean 解释，默认实现只表示回调正常返回；框架不内置业务返回协议。SPI 的作用范围和依赖方向见 [扩展边界](../docs/extension-contracts.md)。

默认文本服务和 factory 创建的服务复用注入的 `AgentRequestExecutor`，factory 不创建另一份执行器。业务提供该 Bean 后，其超时、序列化与观测配置对两种装配方式均生效；文本输入输出长度仍由 factory 的 `AgentProperties` 控制。各 Agent 的 resolver 只绑定到本次上下文，生命周期 `onStart` 中的 `selectTools` 也使用该 Agent 的选择器，不修改共享执行器。每次调用或流式订阅独立创建 executionId 和来源轨迹。

容器已有 Jackson `ObjectMapper` 时，自动配置可提供 `AgentRequestExecutor`；它还使用 resolver、执行属性和 ObservationRegistry，不依赖 ChatClient/ChatModel，即使没有模型也可单独装配。容器已有执行器时即可装配 factory，不再额外要求 ObjectMapper Bean；默认文本入口还需要单一候选 ChatClient。没有观测注册表时使用 NOOP。模型 starter 由业务选择，平台不传递 Ollama 依赖。无 Web 的应用可自行提供 ObjectMapper 或引入对应自动配置，不必为执行增强引入 Web starter。

原生 `executor.call/stream(operation, lifecycle)` 使用执行器的默认 resolver；需要指定工具集合时可用第三参传入本次 resolver，生命周期可传 `null`。factory 创建的 Agent 始终使用显式绑定的 resolver，省略工具则为空；自动装配的默认文本服务使用容器中的 resolver。

`answerStream` 返回 `Flux<AgentStreamEvent>`：`Start` 表示执行开始，`Delta` 携带正文片段，`Complete` 携带最终 Answer。消费方通过类型匹配处理事件，错误通过原生 onError 传播，不使用空字段判断阶段。HTTP SSE 场景可引入可选的 [agent-platform-web](../agent-platform-web/README.md)，复用默认协议、错误事件、心跳和取消处理；核心模块不依赖此模块，通用执行器仍保留原生返回类型。

## 可选的请求级生命周期

业务需要任务落库、会话准入或资源释放时，实现 `AgentExecutionLifecycle<T>`，将工厂传给执行入口。无需数据库、记忆或任务记录的 Agent 继续使用原有入口即可。

```java
// 文本入口：第四参为生命周期工厂，第三参仍是原生请求配置。
return agent.answerStream(message, context, request -> request.options(options),
    () -> new TaskLifecycle(tasks, conversationId));

// 原生入口：保留结构化类型，生命周期与模型输出类型一致。
OrderSummary result = executor.call(execution -> client.prompt()
    .user(message).call().entity(OrderSummary.class),
    () -> new SummaryLifecycle(repository));
```

`TaskLifecycle`、`SummaryLifecycle` 是应用实现。平台在每次调用或订阅内创建独立实例，工厂只构造对象，资源获取放在 `onStart(AgentRequestContext)`；部分启动失败也调用 `close()`。未订阅不启动，重复订阅不共享生命周期实例。应用自行定义任务字段、会话键和准入规则。

`onResult` 在结果交付前执行：原生流的每个元素都会触发，文本入口只提交最终 `Answer`，应用无需匹配 Start/Delta/Complete。结果保存失败传播执行异常，文本入口不会发布对应的 Complete。正常完成调用 `onComplete`，失败调用 `onError`，取消调用 `onCancel`，随后清理；各终态阶段和清理最多执行一次。完成回调或清理失败也会转失败路径；主异常保留，失败处理和清理的二次异常作为 suppressed 保留。

流式回调串行执行，并用 boundedElastic 隔离阻塞工作。取消后的清理异步完成，无法再向已取消的客户端交付清理异常；平台记录失败类型，持久化重试或恢复由应用决定。回调不是跨模型、数据库和网络的事务，也不保证副作用回滚。模型执行时限不提供对阻塞业务回调的强制终止，数据库和外部资源仍需配置自身超时。

## 回答策略与失败语义

默认 `EvidencePolicy` 只做通用来源分类：无成功来源时标记 `NO_SOURCE`，只有工具结果时标记 `TOOL_RESULT_AVAILABLE`，只有检索来源时标记 `RETRIEVAL_SOURCE_AVAILABLE`，两类来源同时存在时标记 `MULTIPLE_SOURCE_TYPES`。业务可以在自己的 ChatClient 或请求 Advisor 中选择性应用策略；需要记录 RAG 文档引用时，通过 `AgentRequestContext.from(request).record(new RetrievalSource(...))` 写入本次轨迹。平台不执行检索、不解释 metadata，也不会替所有 Agent 安装业务 Advisor。

要求回答前至少具有一个成功工具结果或检索来源时显式声明：

```java
@Bean
EvidencePolicy evidencePolicy() {
    return new StrictEvidencePolicy();
}
```

严格策略在无成功工具结果或检索来源时返回 `BLOCKED`，且只放行已有成功来源后的流式正文。demo 通过 `strict-evidence` profile 显式启用，默认使用框架的放行策略。自定义文本策略可分别覆盖 `evaluate` 和 `allowStream`；最终策略无法撤回已经发送的片段。上述策略不作用于通用执行器。成功检索来源只表示检索器返回了来源，不表示来源满足权限、内容质量或事实核验要求；业务策略仍可要求指定知识库、最低分数或同时具备工具结果。

同步、流式执行失败传播 `AgentExecutionException`，携带 executionId、原始 cause 和失败时已有证据快照，不转换为正常 Answer；同步 JVM Error 记录失败后原样抛出。业务交付层决定 HTTP/SSE 错误协议及允许公开的字段。工具失败证据只含通用错误，但 cause 属于应用内部诊断数据，不应直接序列化。取消和超时不会回滚已发生的业务操作，晚完成工具不会补写已交付的失败快照。

`ToolExecutionExceptionProcessor` 由 Spring AI 或业务提供。是否让 Spring AI 将工具异常交回模型，使用原生 `spring.ai.tools.throw-exception-on-error` 或业务 Bean 配置；demo 默认设为 true，并通过 `tool-recovery` profile 展示 false。如果原生处理器恢复后继续生成，框架记录工具失败证据，同时将正常结束的整体调用视为完成，不把工具失败等同于整个执行失败。

## 超时与观测

| 属性 | 默认值 | 范围 |
| --- | --- | --- |
| `agent.call-timeout` | `0s`（关闭） | 通用执行器及文本入口同步调用 |
| `agent.stream-idle-timeout` | `60s` | 增强流相邻信号等待时间；Runtime 流式注册表查询单独使用同一时限 |
| `agent.stream-max-duration` | `3m` | 每次订阅内的总执行时长，不随输出刷新 |
| `agent.max-message-length` | `2000` | 仅文本入口的 message |
| `agent.max-output-length` | `32000` | 仅文本入口正文，UTF-16 code unit |
| `agent.system-prompt` | 空 | 仅框架创建默认 Client 时使用 |

默认同步操作在调用线程执行，保留业务线程上下文；启用 `call-timeout` 后在 boundedElastic 上执行并等待结果，超时取消并尝试中断。跨线程不保证传播业务事务、认证或其他 ThreadLocal，所需数据应显式传入。底层连接/读取超时仍使用模型和工具的原生配置；取消不保证终止不可中断调用或远程执行。

流式操作在 boundedElastic 上订阅，以隔离可能阻塞的工具。应用启用 `spring.reactor.context-propagation=auto`，配合 Reactor Context 和 Micrometer 传播模型/工具的父子观测。流式限制覆盖执行函数创建的整个 Flux；返回 Flux 之外的异步工作和交付耗时不在该边界内。

文本长度在正文缓冲/发布前检查，同步在模型返回后检查。它不限制完整原生响应、工具结果、证据总大小或 SDK 已经分配的内存。超限是执行异常，不伪装成截断后的成功结果。

每次执行生成 ID 和一次 `agent.execution` 观测，终态为 succeeded/blocked/failed/timed_out/cancelled；默认日志不打印正文或异常消息，观测错误只保留异常类型。Spring AI 模型与工具观测继续使用原生机制，不重复计时。指标存储、业务证据持久化、鉴权、脱敏和真实 MCP 接入仍由业务及部署设施负责。

日志事件与关联字段：

| 事件 | 字段与含义 |
| --- | --- |
| `agent.execution.start/end` | executionId、模式或终态；结束含耗时、toolCount 和 retrievalSourceCount，失败含异常类型、根因类型及代码位置 |
| `agent.tools.select.start/end` | executionId；选择结束含耗时、选中数量与名称，空集合正常记录；失败含异常类型 |
| `agent.tool.start/end` | executionId、toolCallId、工具名称；结束含状态和耗时，失败含异常类型与根因类型 |

正常阶段日志为 INFO，选择或工具执行失败为 WARN，只记录类型名，不打印异常消息、堆栈、工具描述、Schema、参数、返回正文或业务 context。工具失败日志独立于整体执行终态，即使异常被恢复，也不会丢失该次失败记录。

`toolCallId` 在每次实际回调调用时生成，同一次调用的 start/end 共用，重复、并发调用各自独立；它是平台日志关联 ID，不等于模型的 tool-call ID，不写入业务 ToolContext 或 ToolEvidence。只有 start、没有 end 可以帮助定位未返回的选择器或工具，但不能据此断言下游已终止。超时、取消后工具仍可能晚完成，其结束日志继续使用原 ID。

选择日志只覆盖显式调用 `selectTools` 的过程，不代表 Client 最终合并后的完整工具清单；直接 `wrap` 不产生选择日志。工具执行日志只覆盖经过证据装饰的回调，不自动覆盖 Client 默认或 Advisor 动态加入且未经装饰的工具。

手动装配时，使用 `new AgentChatServiceFactory(executor, properties)` 后显式创建 Agent。也可直接 `new AgentChatService(client, executor, properties, policy)`，此时使用执行器的默认 resolver；第五参可显式指定该 Agent 的 resolver。两种方式均不创建第二个执行器。AgentProperties 使用完整六字段构造器，工具证据装饰器必须传入执行 ID。日常 Boot 接入使用容器 Bean 即可。

可运行的能力目录、profile 和 HTTP 请求见 [demo 文档](../agent-platform-demo-app/README.md)。
