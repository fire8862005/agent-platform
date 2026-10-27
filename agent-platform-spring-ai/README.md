# Spring AI 集成

这是 Agent 开发脚手架的通用模块，提供默认实现供项目直接使用或通过 Spring Bean 定制，不是独立的运营与审计平台。

`AgentAutoConfiguration` 通过 Boot 的 `AutoConfiguration.imports` 自动发现，不依赖接入方扫描平台包。默认装配 ChatClient、回答策略与问答服务；应用提供同类型 Bean 时自动退让，无需开启 Bean 覆盖开关。默认服务注入原生 `ToolCallbackProvider` 集合，不维护第二套工具注册中心。

工具选择由 `AgentToolResolver` 负责。默认的 `DefaultAgentToolResolver` 保持兼容行为，将所有 provider 的回调交给每次请求；少量工具可以继续使用默认行为，业务应用也可以声明自己的 resolver。工具较多时，框架提供 `AgentToolGroupRegistry` 和 `AgentToolGroupResolver`，业务只需注册工具组并提供一个轻量组选择函数，不必维护长篇 `if/else`。resolver 只负责选择，不负责执行工具、记录证据或替代下游授权；`AgentChatService` 负责把选中的回调统一包装为 `EvidenceToolCallback`，因此动态工具集仍使用同一条证据链路。

```java
@Bean
AgentToolResolver agentToolResolver() {
    var groups = AgentToolGroupRegistry.builder()
    .group("customer", customerTools)
    .group("order", orderTools)
        .build();
    return new AgentToolGroupResolver(groups,
        request -> request.context().get("domain").toString());
}
```

如果领域已经由入口根据认证主体或业务流程确定，也可以直接使用 `AgentToolGroupResolver.byContext(groups, "domain")`；provider 形式的工具可用 `providerGroup(name, provider)` 注册。

领域识别仍属于应用职责；可以从可信上下文读取已确定的场景，也可以组合规则或分类器。未匹配的组返回空工具集合，最终权限校验仍由应用和下游业务系统负责。

`AgentChatService` 会在调用模型前校验 resolver 的最终工具集合，拒绝 null、空工具名和重复工具名。resolver 可以在业务侧同时完成领域选择和权限过滤；权限语义仍由应用和下游业务系统负责。

这里的 `ChatClient` 就是 Agent 使用的 Client。默认 Client 将 `AgentProperties.systemPrompt` 设置为 `defaultSystem`；应用也可以声明自己的 `ChatClient`，通过 `ChatClient.Builder` 配置 system prompt、Advisor 与模型选项：

```java
@Bean
ChatClient agentChatClient(ChatClient.Builder builder) {
    return builder
        .defaultSystem("你是企业客户服务助手")
        .defaultOptions(ChatOptions.builder().temperature(0.2).build())
        .build();
}
```

自定义 Client 后，`agent.system-prompt` 不再自动生效。共享配置使用 Builder 的 `defaultSystem`、`defaultOptions`、`defaultAdvisors`；单次请求通过 `answer(message, context, Consumer<AgentPromptSpec>)` 或对应的 `answerStream` 重载定制：

```java
var answer = agent.answer(message, context, prompt -> prompt
    .system(system -> system.text("你是{domain}助手").param("domain", "订单"))
    .options(ChatOptions.builder().temperature(0.1).maxTokens(512).build())
    .advisors(spec -> spec.param("conversationId", conversationId)));
```

`ChatOptions` 来自 `org.springframework.ai.chat.prompt`，也可使用供应商原生选项。Advisor 参数由已注册的 Advisor 解释，示例不会自动启用会话记忆。`advisors` 同样支持传入原生 Advisor 实例或列表，与默认 Advisor 按 Spring AI 规则组合。不调用对应方法时保留 Client 默认配置；请求配置不修改共享 Client，原来的两个参数调用仍然可用。流式配置函数每次订阅执行，不应保留 `AgentPromptSpec` 或修改共享状态。

`AgentPromptSpec` 只开放 system、options、advisors 和 template renderer，不暴露原生 RequestSpec 和执行入口。框架随后统一设置用户问题、证据包装后的工具回调和业务传入的 ToolContext，同步与流式仍经过相同的证据和执行约束。请求级 options 不允许携带工具 callbacks、工具名称、ToolContext 或关闭内部工具执行，否则在模型调用前失败。任意 Advisor 的内部行为仍由业务保证，不应添加未经包装的工具或绕过框架执行契约。

业务入口根据可信认证主体构造 context，字段及其业务语义由业务负责。框架在入口处做浅层只读快照，供 resolver 和工具请求共用；null 按空 Map 处理，嵌套值仍需由业务保证稳定。多个 Client 使用 `@Primary` 选定，模型 starter 由接入应用选择，平台不传递 Ollama 依赖。

工具集合允许为空列表。不在 Client 上配置 `defaultTools`、`defaultToolCallbacks` 或模型选项中的默认工具，因为额外工具可能与请求级工具合并，且不会自动经过平台的工具选择和证据包装。工具统一通过 `ToolCallbackProvider` 接入，由 `AgentToolResolver` 选择；平台目前不会反查和校验自定义 Client 的全部内部默认配置。

`AgentChatService` 按请求创建轨迹和 `EvidenceToolCallback`。装饰器只记录执行结果，原样传递原生定义、metadata、参数、ToolContext 和返回字符串，不解释身份、权限或业务错误码。框架负责 Schema、参数绑定和自动工具循环。

同步和 SSE 共用严格证据策略：无成功回调拦截正文，有工具结果仍明确标记摘要未逐项校验。流式支持等待超时与取消传播。原生异常处理器配置为传播异常，失败执行保留证据并终止问答。

流式默认限制相邻内容信号空闲 `60s`、Agent 流程总时长 `3m`、累计正文 `32000` UTF-16 code unit，分别由 `agent.stream-idle-timeout`、`agent.stream-max-duration`、`agent.max-output-length` 配置。总时长包含模型工具选择、工具执行和后续生成，且不被持续输出刷新；全部正文（含无证据丢弃的片段）在缓冲与发送之前计数。超限取消上游并按失败处理，有证据则保留证据返回 BLOCKED，无证据则抛出携带执行 ID 的异常。同步只在返回后校验正文长度，底层超时与 Token 限制仍用模型客户端配置；正文限制不能约束单片段分配、工具结果或证据总大小。

应用可通过 `EvidencePolicy` 子类 Bean 覆盖 `evaluate(answer, trace, executionId)`，统一定制正常结束的最终 Answer；服务不预先决定成功或拦截分支。执行异常仍保留独立失败处理，流式前置过滤仍不放行无证据正文；最终策略不负责已流出的文本片段。

每次实际执行创建 `AgentExecution`，提供执行 ID、开始与结束日志、Micrometer `agent.execution` 计时。同步结果和流式 chunk 携带 executionId；首个 chunk 仅携带 ID，供应用发送 start，后续为文本或最终结果。无工具记录的异常用 `AgentExecutionException` 保留 ID，由应用映射成 ProblemDetail 或 SSE error。流式订阅取消单独结束观测，不生成成功结果。

失败和超时调用标准 `Observation.error(...)`，提交的异常只包含原异常类型名，不携带原始消息、cause 或堆栈。标准指标与追踪可识别失败，`error.type` 仍保存原始类型；正常拦截、取消不标记为异常。

注入 Boot 的 ObservationRegistry；未接入时使用 NOOP。模型与工具观测复用 Spring AI，流式通过 Reactor Context 传播执行观测；应用启用 `spring.reactor.context-propagation=auto`。脚手架日志不记录业务正文或异常消息，第三方日志不属于其脱敏保证范围。指标导出、日志落盘和外部追踪由项目依赖与部署配置决定，demo 提供 Actuator 接入样例。

`agent.execution` 的低基数标签键固定包含 `mode`、`outcome` 和 `error.type`；无异常终态使用 `error.type=none`，避免 Prometheus 要求同名 meter 的标签键集合一致而丢弃后续数据。

`AgentToolExecutionAutoConfiguration` 在 Spring AI 工具自动配置之前提供默认异常处理器，应用可自行替换并承担相应失败语义。业务工具应通过 provider 接入，直接添加到 Client 默认工具或 Advisor 中的额外工具不会自动获得平台证据记录。HTTP Controller 保留在应用层。

认证、租户、数据权限、脱敏、业务校验和操作确认由应用与下游业务系统负责；原生上下文透传不代表自动传递下游凭据。当前没有真实 MCP 联调。
