# Agent API 快速上手

当前 API 统一为 `AgentDefinition`（Agent 配置）和 `AgentRequest`（本次请求）。本次是破坏式收敛：旧的长参数聊天方法、factory 的 Client 重载及 Runtime 的 execute 方法已移除，调用方需要迁移。

## 1. 定义 Agent

应用引入 `agent-platform-spring-ai`、所选模型的 Spring AI starter，并提供 Jackson 3 `tools.jackson.databind.ObjectMapper`。使用 Boot 4 的 Jackson 自动配置即可提供该 Bean。声明一个定义：

```java
@Bean
AgentDefinition orderAgent(ChatClient.Builder builder,
        @Qualifier("orderTools") ToolCallbackProvider tools) {
    var client = builder.defaultSystem("你是订单助手").build();
    return AgentDefinition.builder("order", client)
        .tools(tools)
        .build();
}
```

定义 Bean 自动进入默认注册表；重复 ID 会在启动时失败。省略工具就是无工具，省略策略使用通用 `EvidencePolicy`。需要按请求选择工具时用 `.toolResolver(resolver)`，需要严格来源时用 `.evidencePolicy(new StrictEvidencePolicy())`。`tools` 与 `toolResolver` 后设置者替换前者。

有唯一或 `@Primary` 定义时，平台自动提供绑定它的 `AgentClient`。没有定义且有唯一或 `@Primary` ChatClient 时，平台生成 ID 为 `default` 的定义，绑定容器的 resolver 和 EvidencePolicy。多个定义没有主候选时使用 Runtime，或自行 `factory.create(definition)`；不需要重新构造执行器。

## 2. 发起调用

```java
// 注入 AgentClient：已绑定定义，无须再次指定 ID。
var answer = agent.answer(AgentRequest.of("查询订单 123"));
var events = agent.answerStream(AgentRequest.of("查询订单 123"));

// 注入 AgentRuntime：同样的请求，显式选择 Agent。
var request = AgentRequest.builder("查询订单 123").agentId("order").build();
var routed = runtime.answer(request);
var nativeResponse = runtime.chatResponse(request); // ChatClientResponse
```

| 返回需求 | 同步 | 流式 |
| --- | --- | --- |
| 文本、来源状态及证据 | `answer(request)` → Answer | `answerStream(request)` → Start/Delta/Complete |
| 原生完整响应 | `chatResponse(request)` → ChatClientResponse | `chatResponseStream(request)` → Flux&lt;ChatClientResponse&gt; |
| 结构化结果 | `entity(request, Summary.class)` → Summary | 使用原生响应流交付片段，完成后再转换 |

AgentClient 与 Runtime 使用相同的聊天和结构化方法；都托管工具选择和生命周期，文本入口额外应用 EvidencePolicy。Runtime 还提供注册表路由与受限子 Agent 委派。绑定 AgentClient 收到其他 Agent ID 时直接拒绝。

默认 SSE：`return sse.adapt(agent.answerStream(request));`。结构化输出直接复用同一个定义和请求：

```java
var summary = agent.entity(request, Summary.class);
var summaries = runtime.entity(request,
    new ParameterizedTypeReference<List<Summary>>() {});
var saved = runtime.entity(request, Summary.class, SummaryLifecycle::new);
```

`Summary` 与 `SummaryLifecycle` 由应用定义。转换使用 Spring AI 原生 entity，自动提供类型 Schema 提示；转换在执行期限内，转换或类型化 `onResult` 失败时走 `onError/close`，不会提交成功。生命周期回调中的 I/O 仍须业务自行限时。结构化入口与原生响应一样，不应用文本 EvidencePolicy 或文本长度限制，业务自行验证 DTO 字段含义。需要自定义转换器、手动工具循环或完全自主调用时，再使用 `AgentRequestExecutor.call/stream`。

### 按 Agent 和请求收紧期限、预算

```java
var policy = AgentExecutionPolicy.builder()
    .executionTimeout(Duration.ofSeconds(30))
    .streamIdleTimeout(Duration.ofSeconds(10))
    .limits(new AgentExecutionLimits(12, 3, 2))
    .build();
var definition = AgentDefinition.builder("order", client)
    .executionPolicy(policy).tools(orderTools).build();
var request = AgentRequest.builder(message).agentId("order")
    .executionPolicy(AgentExecutionPolicy.builder()
        .executionTimeout(Duration.ofSeconds(5)).build())
    .build();
```

未设置的字段继承外层上限。执行器全局配置、定义、请求逐字段取最严格值；局部配置不能放宽外层，短查询可设置更短期限，长分析需要先在应用配置中允许更长的全局上限。子执行 deadline 取自身期限与父剩余期限的较小值；每个执行的工具/子调用预算覆盖自身及全部后代，同时扣减所有祖先预算。深度表示从该执行起允许的后代层数，0 禁止继续委派。预算每次调用/订阅独立，重用请求不会复用消耗。注册表查询仍单独受 registry-lookup-timeout 控制，生命周期启动和终态清理仍需业务自行限时。

## 3. 会话、工具上下文与原生配置

```java
var request = AgentRequest.builder(message)
    .agentId("order")                 // 仅 Runtime 必填
    .conversationId(conversationId)    // 执行关联
    .memoryConversationId(memoryId)     // 独立指定记忆，可使用同一值
    .subjectId(subjectId)
    .tenantId(tenantId)
    .toolContext(Map.of("roles", trustedRoles))
    .toolContextFactory(() -> Map.of("budget", new RequestBudget(3)))
    .configure(prompt -> prompt
        .messages(history)
        .options(ChatOptions.builder().temperature(0.1)))
    .build();
```

`RequestBudget`、身份及历史由业务提供。静态 toolContext 是浅层只读快照，不接收 null；可变预算使用 toolContextFactory，每次调用或订阅求值一次，覆盖静态同名键。一次 Runtime 执行的注册表、resolver 和工具共享本次值；重复订阅互相独立。身份字段不自动成为工具凭据，需要时显式写入可信 toolContext。

`conversationId(id)` 和 `.metadata(new ExecutionMetadata(...))` 只设置执行关联；`.memoryConversationId(memoryId)` 独立设置原生 `ChatMemory.CONVERSATION_ID` 参数。两类设置互不修改；在会话关联与记忆参数之间调整设置顺序，结果保持一致。Client 仍须安装记忆 Advisor，安装后按该 Advisor 契约显式提供记忆 ID。平台不自动加载历史或访问 workDir。

configure 接收 Spring AI 原生 RequestSpec，可设置 system、history、options、Advisor 等；平台先写入 user，再执行 configure。configure 只配置请求，不能执行 call/stream 或另起请求。工具只来自定义的 resolver，Client 默认或 configure 追加的未选工具不能绕过选择器。用于选择工具的字段统一写入 AgentRequest.toolContext，不仅放在原生配置中。

需要检索或按本轮资料决定工具时，添加可选的 `prepare`。基础 Agent 无须使用它：

```java
var request = AgentRequest.builder("查找参考资料")
    .agentId("reference")
    .prepare((input, context) -> {
        context.ensureActive();
        return AgentPreparationResult.builder()
            .system(new SystemMessage("使用允许的参考资料"))
            .toolContext(Map.of("lookupAllowed", true))
            .build();
    })
    .build();
var response = runtime.chatResponse(request);
```

`reference` 定义的 resolver 根据 `lookupAllowed` 返回候选工具；准备器不直接挂载工具。完整可运行版本见 [PreparedAgentExample](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/PreparedAgentExample.java)，使用本地资料和确定性模型，无需外部服务。

固定流程为 `onStart → prepare → onPrepared → configure → 应用准备结果 → resolver → 模型/工具 → 终态 → close`。准备结果中的 system/user 替换本轮消息槽，保留历史；options 是副本替换，未设置则保留。context 按静态、factory、准备结果依次覆盖；平台上下文最后写入，保留键禁止使用。记忆优先级为准备 ID、请求 ID、configure。Advisor 按同实例去重并遵循 Spring AI order。

准备、`onPrepared`、模型和工具共享执行期限；流式同时受空闲期限限制。准备中的实际 I/O 必须使用剩余期限并登记取消句柄：`context.register(resource)` 移交关闭所有权，`context.onTermination(action)` 仅在异常终止通知。完整空值、复制类型和清理规则见 [扩展边界](extension-contracts.md#请求准备与固定顺序)。

准备结果的 `options(value)` 使用内置安全复制。其他供应商可显式提供复制函数，无须修改框架或安装全局注册表：

```java
var options = OllamaChatOptions.builder().model("qwen3:1.7b").numCtx(4096).build();
var prepared = AgentPreparationResult.builder()
    .options(options, value -> value.mutate().build())
    .build();
```

复制函数须线程安全，返回同一具体类型的新对象，并复制其中的可变嵌套值；框架会在 build 和每次读取时调用，拒绝 null、原对象及直接挂载工具的结果。不能仅因 SDK 方法名是 copy 就假定它深复制了自定义集合；应用须验证所使用的字段。现有 OpenAI 兼容处理继续生效。

常规接入将固定 Prompt、Advisor 放在 ChatClient，将本次历史和选项放在 configure；只有动态检索、准备资源或按准备结果选工具时才使用 prepare。每项配置尽量只选一个入口；同时设置时按文档中的覆盖顺序处理。

## 4. 可选生命周期与子调用

```java
return agent.answerStream(request, DemoAnswerLifecycle::new);

// 仅在 Runtime 选中的 AgentDelegationTool 内：
var child = context.callAgent(AgentRequest.builder("处理子任务")
    .agentId("worker")
    .build());
```

生命周期是第二个参数，文本接收最终 Answer，原生入口接收 ChatClientResponse。工厂只创建对象，资源在 onStart 申请，close 释放；结果提交失败会阻止成功完成。未订阅不启动，重复订阅创建独立实例。

完整实现见 [DemoAnswerLifecycle](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/DemoAnswerLifecycle.java)：分别展示启动、结果、成功、失败、取消和清理回调；同步及流式 HTTP 入口使用同一工厂。示例只记录状态日志；实际业务可在这些阶段管理任务记录和资源。流式文本的 onResult 接收最终 Answer，原生流的 onResult 接收每个 ChatClientResponse。

子调用只允许已选委派工具声明的目标，共享父 deadline、预算和取消。子执行继承父身份与会话关联，不继承父记忆参数、工具或额外工具上下文；子请求可显式设置自己的 memoryConversationId 记忆参数及 toolContext。默认上限为 256 次工具调用、32 次子调用、4 层深度。

批量子任务使用 `context.callAgents(requests, maxConcurrency, AgentChildFailureMode.COLLECT)`，按输入顺序返回成功或失败；FAIL_FAST 会在单项失败时取消其余等待。跨轮任务用 `AgentExecutionScope` 共享期限、轮次及调用预算，`scope.run` 自动绑定每轮请求。完整 API 和离线运行示例见 [MCP、并行委派与跨轮任务](agent-scenarios.md)。

完整委派实现见 [CustomerAgentDelegationTool](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/CustomerAgentDelegationTool.java) 和 [DemoRuntimeConfiguration](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/config/DemoRuntimeConfiguration.java)：固定目标为 customer，解析 customerId，取得本次上下文，再调用子 Agent。子模型摘要返回父模型继续回答；子证据不自动成为父执行的事实证据，coordinator 的回答仍为 NO_SOURCE。

## 5. 运行示例与推荐顺序

在仓库根目录安装模块后，以 `runtime-examples` 启动 demo：

```powershell
mvn -pl agent-platform-demo-app -am install -DskipTests
mvn -f agent-platform-demo-app/pom.xml spring-boot:run '-Dspring-boot.run.profiles=runtime-examples'
```

模型地址和模型名使用 demo 的 OLLAMA_BASE_URL、OLLAMA_MODEL 配置。需要对照严格策略时同时启用 `runtime-examples,strict-evidence`。打开 [examples.http](../agent-platform-demo-app/examples.http)，按以下顺序学习；无需远程工具服务或数据库，但聊天需要支持工具调用的在线模型。

| 步骤 | 请求 | 观察结果 |
| --- | --- | --- |
| 1. 最小调用 | `POST /api/examples/runtime/assistant` | 无工具，文本标记 NO_SOURCE |
| 2. 工具与策略 | `POST /api/examples/runtime/customer`、`/customer/stream` | 仅本地客户工具；启用 strict-evidence 时对照有无证据 |
| 3. 原生返回 | `POST /api/examples/runtime/customer/native`、`/customer/native/stream` | 保留 ChatResponse；流中无文本入口的 start/complete |
| 4. 显式记忆 | `POST /api/examples/text/configured` | conversationId 关联执行，memoryConversationId 隔离记忆；按 HTTP 集合连续调用三次 |
| 5. 业务生命周期 | `POST /api/examples/runtime/assistant/lifecycle`、`/assistant/lifecycle/stream` | 观察 demo.task.* 日志；用 customer/unknown 演示失败清理 |
| 6. 子 Agent | `POST /api/examples/runtime/coordinator` | coordinator → customer → 本地工具 → 子模型 → 父模型；各自工具独立 |

渐进阅读路线：基础定义与调用（第 1～2 节）→ 准备和动态工具（第 3 节及 PreparedAgentExample）→ 生命周期（DemoAnswerLifecycle）→ 有界续传（BoundedExecutionLoop.Continuation）→ 交付（agent-platform-web）。业务提交、续传判断及专有协议由应用组合，无须增加框架分支。

离线准备示例验证（仓库根目录）：

```powershell
mvn -o -B -ntp -pl agent-platform-demo-app -am test '-Dtest=PreparationExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

输出：`system=Use permitted references; tools=[lookup]`。

未知 ID 返回 HTTP 404。`configured` 示例要求显式提供两个 ID，不推导记忆 ID；它只使用进程内记忆。委派是否发生由模型决定；AgentFlowTest 使用协议替身确定性验证完整调用链。定义查询超时的同步/流式验证见 [AgentTimeoutPolicyTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/AgentTimeoutPolicyTest.java)，不需要模型在线。

同步 Agent 与 executor.call 都在 boundedElastic 执行操作并等待结果，和流式执行统一受 execution-timeout（默认 3m）限制。stream-idle-timeout 只限制执行流相邻信号的等待；registry-lookup-timeout 单独限制 Runtime 定义查询。三项均须为正数，执行期限包含准备与 onPrepared，不包含此前的注册表查询、onStart 和终态清理等待。业务 ThreadLocal 不保证传播，请显式传递关联信息；实际连接和存储调用仍须适配剩余期限及取消。

完整生命周期、事件与扩展契约见 [Spring AI 模块](../agent-platform-spring-ai/README.md)、[Runtime](runtime-context-events.md) 和 [扩展边界](extension-contracts.md)。
