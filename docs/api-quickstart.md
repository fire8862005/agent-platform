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

需要向业务调用方区分输出格式错误时，在应用边界按类型映射，不读取异常文案：

```java
try {
    var summary = agent.entity(request, Summary.class);
    if (summary == null || summary.title() == null || summary.title().isBlank()) {
        throw new InvalidSummaryException(); // 应用定义的字段校验失败
    }
    return summary;
}
catch (AgentExecutionException failure) {
    if (failure.getCause() instanceof AgentOutputConversionException) {
        throw new InvalidSummaryException(failure.executionId()); // 应用映射为稳定业务错误
    }
    throw failure;
}
```

`AgentOutputConversionException` 只标记模型输出反序列化中的 JSON 读取或类型不匹配错误。Provider、工具、超时、DTO 构造异常和业务回调异常不归到此类。若 `onResult` 会提交结果，应在回调内先做字段校验再写入；不要在成功返回后才阻止已发生的写入。格式失败也不代表前面的工具没有执行，框架不会因此自动重试。

### HTTP 与 SSE 交付

同步 Controller 返回 `AgentPublicAnswer.from(agent.answer(request))`；流式仍用 `sse.adapt(agent.answerStream(request))`。默认 Web 回包不序列化原始工具参数、结果或 evidence；不要直接把服务端 `AgentClient.Answer` 当作 HTTP DTO。若要公开来源，由应用显式投影允许的字段。工具数据在进入模型前仍需按业务权限最小化，Web 回包映射不能保证模型正文不复述输入。HTTP DTO 只接受消息等业务输入，权限上下文由服务端构造。

应用的 `@RestControllerAdvice` 可继承 `AgentHttpExceptionHandler` 启用标准 HTTP `ProblemDetail`。它与默认 SSE 的 `event:error` 复用 `AgentPublicError`：`code` 供分支，`notice` 供展示，`executionId` 供诊断。通用错误码为 `INVALID_REQUEST`、`AGENT_NOT_FOUND`、`OUTPUT_CONVERSION_FAILED` 和 `EXECUTION_FAILED`；不按异常文案分类。HTTP 对应 400、404、500，SSE 已开始时以错误事件为准。业务错误仍由应用自己的 advice 或 SSE mapper 处理。

### 读取模型用量

用原生入口 `chatResponse` 或 `chatResponseStream`，通过生命周期的 `onStart` 获取 `executionId`，在 `onResult` 读取响应元数据中的 `Usage`。[AgentUsageExample](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/AgentUsageExample.java) 可离线运行，展示如何把结果关联到一次执行：`null` / `EmptyUsage` 表示未上报，明确上报的 `0` 则保留。例子适用于上报累计快照的模型：用最后一个有效快照，不逐片求和。接真实模型前需确认它是否上报、上报时机和计数口径；示例不汇总工具往返或跨供应商用量，不作为计费依据。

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

普通登录会话不需要任务状态模块。应用配置一个 `ChatMemory`（内存或持久化），在装配时创建共享的 `new AgentConversations("support", memory)`，每轮只传服务端已授权的会话和消息：

```java
var conversation = new AgentConversations.Key(tenantId, subjectId, conversationId);
var request = conversations.request(conversation, message);
return AgentPublicAnswer.from(agent.answer(request));
```

租户和主体须来自服务端身份；业务负责校验当前主体能否访问该会话。框架从同一份会话键写入执行元数据、派生稳定的记忆键并安装记忆 Advisor，同一个 `request` 也可用于 `answerStream`。不同 Agent 共用存储但不应共用历史时，为它们配置不同且稳定的 namespace。使用这条路径不要再装一套记忆 Advisor。数据保留、删除、完整可展示的消息记录及并发或取消后的写入规则由应用和后端决定，不承诺只保存完整轮次。

如果同时需要按权限选工具，用同一个会话入口附加应用查出的可信上下文：

```java
var request = conversations.request(conversation, message, Map.of("canReadInternal", canReadInternal));
```

`canReadInternal` 是应用根据已认证主体计算的权限，不从请求体或模型参数取得。定义中的 `toolResolver` 按 `request.context()` 选择工具，工具仍要校验实际的数据访问权限；执行元数据不授予权限。这个重载不接受原始记忆键，也不要求业务重装 Advisor。

工具集按固定组复用时，可以注册一次组目录，再用同一个会话入口传入服务端选出的组：

```java
// Agent 装配时：固定分组，选组交给应用。
var groups = AgentToolGroupRegistry.builder()
    .group("public", lookup)
    .group("staff", lookup, internalLookup)
    .build();
var definition = AgentDefinition.builder("support", chatClient)
    .toolResolver(AgentToolGroupResolver.byContext(groups, "toolGroup"))
    .build();

// 每轮请求：authorizedGroup 来自应用授权逻辑。
var request = conversations.request(conversation, message, Map.of("toolGroup", authorizedGroup));
```

`toolGroup` 是应用选的上下文键，不是框架保留字段，也不代表授权；只有显式配置了读取该键的 resolver 才会生效，缺失或未知组不挂载工具。默认聊天和自定义 SSE 示例不转发请求体中的 `toolGroup`；专用分组示例只演示场景路由。离线 [HTTP/SSE 客服样例](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/SupportConversationHttpExampleTest.java) 验证 JDBC 重连后续聊、同外部会话 ID 的历史隔离，以及在同步和 SSE 请求里自报员工组都不能扩大工具范围。

直接在请求上设置记忆 ID 或自配 Advisor 是低层入口，仅在需要自定义组装时使用：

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

### 图片输入

给使用视觉模型的普通 Agent 或任务 Agent 附加图片，不需要配置原生媒体槽：

```java
var request = AgentRequest.of("描述截图上的异常").withImage(imageBytes);
var answer = visionAgent.answer(request);

var taskRequest = taskSupport.request(authenticatedOwner, "结合任务状态核对附件")
    .withImage(imageBytes);
var events = taskVisionAgent.answerStream(taskRequest);
```

`withImage` 返回新请求，连续调用可按顺序附图；不会修改原请求、业务文本、任务身份或会话。框架从字节解码并识别 PNG/JPEG，不采信客户端声明的 MIME。每张最多 5 MiB，每个请求最多 4 张且合计不超过 10 MiB；每边不超过 4096 像素且总像素不超过 800 万。校验在调用 `withImage` 时同步执行，不合格抛出 `IllegalArgumentException`；框架不读取文件路径、不下载 URL、不接管上传服务。应用先在 HTTP 或文件边界限制读取大小、授权与并发，再把字节传入；Web 请求不要在事件循环执行解码。

已附图像在 `configure` 和 `prepare` 定下本轮消息后追加到用户消息；原生入口自行设置的媒体不受这组限制，应用不要用它绕过上传检查。选择明确支持 PNG/JPEG 的模型；如果安装了 `ContextBudgetAdvisor`，须配模型专用估算器，`TextPromptTokenEstimator` 会拒绝有媒体的 prompt。图片字节和像素限制不是模型的 token 预算；发布前需对使用的 provider 做实测。

[OpenAiImageIntegrationTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/OpenAiImageIntegrationTest.java) 在回环 HTTP 中验证 `OpenAiChatModel` 的同步与流式请求都发送准备后的文本，以及按顺序编码的 PNG/JPEG data URL。测试不调用外部服务，不代表任一远端模型已支持或验收。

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

## 5. 共享任务 Agent 与持久化流

只有需要跨轮业务状态时才依赖 `agent-platform-task-state`。`TaskAgentSupport` 不绑定 owner；共享 Agent 配置一次，每次请求显式传入服务端认证得到的 `TaskKey`：

```java
var taskSupport = TaskAgentSupport.of(taskStore, snapshot -> project(snapshot.state()));
// 共享 Bean/配置只执行一次：
var chatClient = taskSupport.configure(
    ChatClient.builder(model).defaultSystem("你是案件助手"), budgetAdvisor).build();
var agent = agentFactory.create(AgentDefinition.builder("case", chatClient).build());

// 每次请求使用认证得到的 owner；agent 是上面创建的共享 AgentClient。
var request = taskSupport.request(authenticatedOwner, message);
var events = agent.answerStream(request); // 同步调用用 agent.answer(request)
```

`request(owner, message)` 使用 owner 命名空间下的默认记忆会话；需要多个会话时用 `request(owner, conversationId, message)`，显式会话标识不能是空白字符串。使用记忆仍须配置 ChatMemory Advisor。支持对象、Agent 配置和 `AgentRequest` 可复用；请求身份、原文和每次执行的状态槽由框架绑定，保留上下文键及跨 owner 记忆覆盖会被拒绝。工具使用共享 `taskSupport` 实例的 `owner(toolContext)`、`observedSnapshot(...)` 和 `observedUserMessage(...)` 读取可信数据。认证、ACL、状态 DTO、字段规则及副作用授权仍属于应用。

只在还需要持久等待、运行状态 CAS 和事件游标时增加 `TaskRunStore` 与 `TaskRunStreamSupport`。后者在订阅时将 run CAS 到 `RUNNING`，增量实时转发；上游正常结束后，先原子保存业务决定的新状态和 event，再发出 `Complete` 和可选的 `InteractionRequested`。如果需要处理交互，不要在收到 `Complete` 时提前关闭订阅。

```java
var streamSupport = new TaskRunStreamSupport<>(runStore);
return streamSupport.stream(owner,
    observed -> new TaskRunStreamSupport.Update<>(TaskRunStatus.RUNNING, observed.state(), null,
        eventId(), "RUN_STARTED", ""),
    started -> agent.answerStream(taskSupport.request(owner, message)),
    (started, answer) -> decideNextState(started, answer));
```

示例省略通常由 DI 提供的 `TaskRunStore`、`TaskAgentSupport`、`AgentClientFactory` 和 import。可直接参考 [Legal 样例](../samples/legal-agent/README.md) 的 `analyzeMaterials`，它把运行阶段和审批提示留在业务层，调用方不用自己编排 CAS 或拼装流事件。

`decideNextState` 是业务函数，返回下一个状态、可选的 `TaskRunInteraction` 及 event 字段。CAS 冲突、存储错误会作为流错误暴露，不会盲目重试；同一个 publisher 只能订阅一次，不同 publisher 对同一仍在运行的 run 会由状态检查/CAS 拒绝。助手不自动处理 Agent 异常或取消后的回停；异常 run 的失败状态、诊断和重启后对账由应用决定。HTTP/SSE 续传仍使用 `TaskRunSseSupport` 的 event cursor。

对于会用同步工具写任务、断连后仍可继续的文本流，`AgentClient` 和 `AgentRuntime` 都提供同一个可选入口：

```java
var execution = client.streamExecution(request);
var events = execution.events();          // 交给现有 SSE 适配器，仅允许订阅一次
var toolsDrained = execution.toolsDrained(); // 可单独订阅，不会启动执行
```

`toolsDrained` 在执行正常结束、失败或取消后，等框架包装的同步回调全部退出、且不能再进入新回调时完成。不必给各个工具加包装。将任务收尾接到这个信号上；若要在 SSE 断开后收尾，须独立于 SSE 订阅，不要只把它拼接到已取消的交付流上；阻塞持久化要另行调度。框架不回滚已提交写入，也不等待工具自行派发的后台任务或远端已受理的异步工作。见 [BookingAssistantService](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) 的单次持久化和回放接入。普通对话仍直接用 `answerStream(request)`。

### Web 断线恢复

消费用户输入时，可用 `TaskRunLifecycle.resumeInput(...)`，或用 `TaskRunStreamSupport.resumeInput(...)` 在消费成功后才启动 Agent。传入当前 `interactionId` 和无副作用的下一状态决策即可，框架负责事件 ID 和 CAS；旧输入或并发落败抛出 `StaleInteractionException`。同一任务的每次待输入必须使用新的交互 ID，不能把固定表单名重复用作 ID。应用授权、材料写入、失败和取消恢复仍由业务处理。

以 [Booking HTTP 入口](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantController.java) 和 [浏览器样例](../agent-platform-demo-app/src/main/resources/static/assistant/app.js) 为例。演示环境是固定单 owner；生产项目必须替换为自己的身份解析和授权策略。

1. 在 `/task`、`/events` 和 `/stream` 都从认证主体解析 `TaskKey`，再执行任务授权；不要用客户端提交的 owner，也不要把游标当作授权凭证。`/events` 用 `TaskRunSseSupport.parseCursor(...)` 和 `adapt(...)` 返回当前任务的有限事件页（Booking 每页最多 100 条）。
2. 首次进入、断线或收到执行错误后，读取 `/task`；以 `taskView` 恢复业务数据和待交互提示，同时把快照的 `eventCursor` 作为本次补读目标。不要用快照游标覆盖本地已消费游标。
3. 请求 `/events` 时传 `Last-Event-ID: <已消费游标>`；按序处理 `task` 事件，忽略游标不大于已消费游标的重复项。每页消费后用最后处理成功的游标继续，达到目标即停；超时或未到目标且游标不前进时结束本轮同步，下次从已消费游标继续。保存游标时按登录身份和任务隔离；任务重建或切换时清除旧游标。
4. `/events` 是只读补读，不调用模型或工具，也不重放临时 `Delta`。SSE 错误仅表示该轮未完成：工具可能已提交状态，以 `/task` 为准，不自动重新发送 `/stream`。待交互以快照为准，不能把旧事件当作仍可执行的按钮。
5. 订票只有处于 `WAITING_FOR_INPUT` 时才允许发送。把用户看到的 `/task.pendingInteractionId` 放入 `POST /stream` 的 `interactionId`，缺失返回 `INVALID_REQUEST`。服务端先验证当前交互，再以 run 版本 CAS 消费它；旧 ID 或并发落败返回 `INTERACTION_STALE`，不会启动模型。收到该错误后刷新快照并保留草稿，由用户确认后再提交，不自动套用新 ID。

## 6. 运行示例与推荐顺序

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

复杂任务型 Agent 的 owner 隔离、状态补丁和可恢复流式交互接线方案见[业务 Agent 开发体验评估](business-agent-api-assessment.md)。
