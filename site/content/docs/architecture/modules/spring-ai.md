---
title: "执行与治理"
description: "把 AgentClient 构建、请求准备、模型调用、受管工具和生命周期组织在同一执行边界内。"
weight: 30
---

![执行与治理架构](/images/architecture/spring-ai.svg)
{.architecture-light}

![执行与治理架构](/images/architecture/spring-ai-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

业务把 ChatModel 或 ChatClient.Builder 交给 AgentClientFactory.builder(...) 构建 AgentClient。多助手场景由 AgentRuntime 按 ID 选择已注册的 AgentClient。请求准备、工具治理、可选的上下文处理与自动历史都在同一执行边界内完成。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  R[AgentRequest] --> D{助手选择方式}
  D -->|固定 AgentClient| C[使用已构建的 AgentClient]
  D -->|AgentRuntime| RT[按 ID 执行可选顶层路由与注册表查找]
  RT --> C
  C --> S[建立执行上下文与期限]
  S --> P[onStart、可选历史 open、prepare、onPrepared]
  P --> A[configure、准备替换与历史前置]
  A --> T[校验 Advisor 组合并由 resolver 选择最终工具]
  T --> M[ChatClient 与已配置 Advisor 链]
  M --> O{调用入口}
  O -->|answer / answerStream| X[文本长度、EvidencePolicy 与受控终结提交]
  O -->|entity| E[结构化转换]
  O -->|chatResponse| N[保留原生响应]
  X --> F[终态观测、资源回收与交付]
  E --> F
  N --> F
  M -->|异常、超时或取消| F
~~~

### 调用时序：组件怎样交接

下面展示通过 factory.builder(...).context(budget, sources...) 显式装配上下文预算的工具路径；普通请求不会自动启用 RAG、动态上下文、预算 Advisor 或自动历史，业务工具仍负责实际授权。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 应用
  participant E as AgentRequestExecutor
  participant G as 已配置 Advisor 链
  participant M as ChatModel
  participant T as 受管工具回调
  A->>E: AgentRequest（固定 Client；Runtime 路由已在可选前序完成）
  E->>E: 生命周期开始、可选历史 open、准备与工具选择
  E->>G: 新请求与可信工具上下文
  Note over G: 按构建期接线运行 Advisors；RAG / context / 预算均为可选
  G->>G: 组装本轮已配置上下文并检查已配置预算
  G->>M: Prompt 与最终工具定义
  loop 模型要求工具且执行限制允许
    M-->>G: 工具名与参数
    G->>T: 受管调用
    Note over T: 具体业务授权由工具实现负责
    T-->>G: 业务结果与工具证据
    G->>G: 如已配置预算，在下次模型调用前检查
    G->>M: 工具结果
  end
  M-->>G: 最终响应
  G-->>E: 响应与轨迹
  E-->>A: 策略评估、可选历史提交与清理后交付
~~~

失败走失败终态，不生成成功 Complete。上下文预算、工具调用上限和总执行期限分别约束输入大小、调用数量与执行时间。

<!-- ARCHITECTURE_LOGIC_END -->

上下文相关的详细接线见[上下文管理、记忆与预算](/docs/concepts/context-management/)：说明 `AgentClientFactory.Builder.context(...)` 如何组合来源、受管工具循环与最终检查，`ContextBudgetAdvisor` 如何处理超限，以及短期记忆、完整历史、摘要和长期记忆各自的边界。

## 主流程

1. **构建或路由助手**：通过 `AgentClientFactory.builder(id, chatClientBuilder)` 或 `builder(id, chatModel)` 构建完整 `AgentClient`，或经 `AgentRuntime` 按 ID 路由已注册的 `AgentClient`。
2. **准备并约束请求**：装配上下文、预算、可选自动历史与受管工具，入口为 `AgentRequestExecutor`。
3. **模型与结果交付**：托管调用、转换与受控终结提交，入口为 `ChatClient`。

## 应用需要提供

- `ChatClient.Builder`、`AgentClientFactory` 和 `AgentRequest`。
- 工具解析、准备逻辑、治理策略和生命周期扩展。

## 能力边界

子调用保持指定目标；不自动切换模型提供商，也不持久恢复跨进程编排。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-spring-ai`。

| 依赖 | 类型 |
| --- | --- |
| `spring-boot-configuration-processor` | 外部库或业务样例 |
| `micrometer-observation` | 外部库或业务样例 |
| `micrometer-core` | 外部库或业务样例 |
| `context-propagation` | 外部库或业务样例 |
| [quick-start-boot-core](/docs/architecture/modules/core/) | 平台模块 |
| `spring-ai-client-chat` | 外部库或业务样例 |
| `spring-ai-rag` | 外部库或业务样例 |
| `spring-ai-openai` | 外部库或业务样例 |
| `spring-boot-autoconfigure` | 外部库或业务样例 |
| `jackson-databind` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [AgentClient](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java) | 固定助手执行入口 |
| [AgentRuntime](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRuntime.java) | 多助手路由与受限子委派 |
| [AgentRequestExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestExecutor.java) | 准备、受管工具与终结提交 |
| [AgentClientFactory](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClientFactory.java) | 统一 Builder 组合与校验 |
| [AgentExecutionScope](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentExecutionScope.java) | 执行范围与委派 |
| [ContextBudget](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/context/ContextBudget.java) | 上下文与 RAG |

## 接入与配置

首次接入见 [API 快速上手](/docs/start/quickstart/)。聊天 API 接收 `AgentRequest`，共享配置统一通过 `AgentClientFactory.builder(id, chatClientBuilder)` 或 `builder(id, chatModel)` 构建为不可变 `AgentClient`。

### 组件与装配

| 组件 | 职责 |
| --- | --- |
| AgentClientFactory | `builder(id, chatClientBuilder / chatModel)`，克隆隔离并提供 `system`、`options`、`nativeBuilder` 及工具、上下文、证据策略、执行策略、RAG 与会话装配 |
| AgentClient | 不可变助手执行入口，持有 `id()`、隔离构建的 `ChatClient` 与共享执行器 |
| AgentRequest | 消息、关联元数据、`turnId`、工具上下文与原生配置 |
| AgentExecutionPolicy | 助手与请求可收紧的执行/空闲期限及子树调用上限 |
| AgentRequestPreparer / AgentPreparationInput | 可选的同步准备策略及本次只读输入 |
| AgentPreparationResult / AgentPreparationContext | 显式配置结果、剩余期限、活动门禁与资源取消登记 |
| AgentRegistry / AgentRuntime | `AgentClient` 注册表查询、按 ID 路由与受限子委派 |
| AgentRequestExecutor | 任意业务类型的通用执行边界与文本受控终结提交 |
| AgentRequestContext | 本次执行、工具治理、来源与证据快照 |
| AgentExecutionLifecycle | 必须影响成功与否的业务提交与清理 |
| ExecutionEventSink | 尽力交付的观察通知 |
| `rag.*`（可选 `spring-ai-rag`） | `AgentRag` 一行式授权引用 RAG 入口，以及多路混合检索、RRF 融合、查询改写/重排超时降级、同义词扩展、引用溯源与核验、结构化/父子分块 |

自动配置通过 AutoConfiguration.imports 发现，无须扫描平台包，并按无环阶段顺序装配：先装配基础设施与 `AgentClientFactory`，再在无现成 `ChatClient` 且存在单候选 `ChatClient.Builder` 时用隔离副本创建默认原生 `ChatClient`（不受应用是否提供 `AgentClient` 或 `AgentRegistry` 影响）。ObjectMapper 存在时可装配默认执行器，无须 ChatClient/ChatModel；已有执行器时可装配 factory。无观测注册表时用 NOOP。模型 starter 和 Web starter 由应用选择。默认执行器接收 `tools.jackson.databind.ObjectMapper`，直接复用 Boot 4 的 Jackson 3 Bean；JDBC 任务状态与 MCP 适配也采用相同版本。

仅当应用没有声明任何 `AgentClient` 或 `AgentRegistry`、且存在单候选 `ChatClient` 时，平台才通过 `factory.builder("default", client.mutate())` 创建 ID 为 `default` 的默认 `AgentClient`（传入容器 `AgentToolResolver` 与 `EvidencePolicy`）。随后默认 `InMemoryAgentRegistry` 从 `ObjectProvider<AgentClient>` 汇总全部 `AgentClient` Bean（重复 ID 启动失败），并以 `MutableAgentRegistry` 暴露运行时 `register`、`replace` 和 `remove`。`AgentRuntime` 只依赖 `AgentRegistry`、`AgentProperties` 和 `AgentRoutePolicy`，路由后直接调用已注册的完整 `AgentClient` 并校验 `client.id()` 与目标一致。

默认 resolver 返回空集合，不扫描容器 ToolCallbackProvider。`factory.builder(...)` 内部调用 `nativeBuilder.clone()`（或从 `ChatModel` 创建独立 `ChatClient.builder(model)`）隔离底层 Builder，公开高频入口提供 `.system(...)`、`.options(...)`、`.nativeBuilder(...)`，以及 `.tools(...)` / `.toolResolver(...)`、`.evidencePolicy(...)`、`.executionPolicy(...)`、`.context(budget, sources...)`、`.advisors(...)` 与 `.apply(...)`；同一 Builder 为单次使用对象，`evidencePolicy(...)` 不可重复覆盖。省略工具为空，省略策略使用新的通用 `EvidencePolicy`，不隐式继承容器策略。`agent.system-prompt` 仅用于平台创建默认原生 `ChatClient`；业务声明自己的 `ChatClient` 或使用 `factory.builder(...)` 时不会自动覆盖 system prompt。

### 聊天入口

```java
var agent = factory.builder("order", chatClientBuilder)
    .tools(orderTools)
    .evidencePolicy(new StrictEvidencePolicy())
    .build();

var request = AgentRequest.builder(message)
    .conversationId(conversationId)
    .memoryConversationId(memoryId)
    .toolContext(context)
    .configure(prompt -> prompt.messages(history).options(options.mutate()))
    .build();
var answer = agent.answer(request);
var events = agent.answerStream(request);
var response = agent.chatResponse(request);
var responses = agent.chatResponseStream(request);
var summary = agent.entity(request, Summary.class);
```

Runtime 提供相同的聊天方法，请求必须含 agentId；AgentClient 可省略 ID，显式不匹配时拒绝。所有入口都校验消息、选择并托管工具。answer/answerStream 额外应用文本长度和 EvidencePolicy；chatResponse/chatResponseStream 保留 ChatClientResponse，不应用文本输出限制或策略。

Runtime 与 Client 还提供 `entity(request, Class<T>/ParameterizedTypeReference<T>, lifecycle)`，保留原生 Schema 提示，并在同一治理边界内完成转换。转换后才交给类型化生命周期，转换失败进入失败终态；结构化入口同样不应用文本 EvidencePolicy 或文本长度限制。定义和请求可通过 `executionPolicy` 逐字段收紧全局执行期限、流空闲期限及调用预算；子树计数与所有祖先共享约束，详见 [执行与扩展契约](/docs/architecture/request-lifecycle/#%E6%89%A7%E8%A1%8C%E4%B8%8E%E6%89%A9%E5%B1%95%E5%A5%91%E7%BA%A6)。

`context.callAgents(requests, maxConcurrency, failureMode)` 在已授权目标内受控并行，按输入顺序返回成功或失败；`AgentExecutionScope` 为顺序根执行叠加跨轮期限、轮次及累计调用预算。MCP 配置与接入示例见 [客户端模块](/docs/architecture/modules/mcp-client/)。

每次执行依次完成生命周期 onStart、可选 prepare、onPrepared，再新建 RequestSpec：设置 user(message)、应用 configure、显式准备结果和最终记忆参数，最后选择工具并挂载本次上下文与 ManagedToolsAdvisor。配置函数只构造请求，不调用 call/stream，也不缓存 RequestSpec。未使用 prepare 时保持原生配置方式。ManagedToolsAdvisor 在工具循环前替换 callbacks 并绑定本次可信 ToolContext，未被 resolver 选中的默认/追加工具不能执行；工具实际副作用授权仍由业务处理。

准备策略通过 `AgentRequest.builder(message).prepare((input, context) -> result)` 组合。结果不含原生执行函数，不返回另一个 AgentRequest；准备、onPrepared、模型和工具共享执行期限。准备顺序及资源所有权见 [请求准备与固定顺序](/docs/architecture/request-lifecycle/#%E6%89%A7%E8%A1%8C%E4%B8%8E%E6%89%A9%E5%B1%95%E5%A5%91%E7%BA%A6)，可运行离线示例见 [PreparedAgentExample](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/PreparedAgentExample.java)。

静态 toolContext 做浅层只读快照，嵌套对象稳定性由业务保证；toolContextFactory 每次调用或订阅求值一次，适合预算等可变状态。同名键依次由 factory、准备结果覆盖，平台保留键禁止应用写入。resolver 使用合并后的工具上下文，不读取 configure 临时增加的字段。ToolContext 不自动跨 HTTP/MCP 传播。

conversationId 与 metadata 只设置执行关联，memoryConversationId 独立设置 ChatMemory.CONVERSATION_ID；两类参数互不清除。Client 必须安装记忆 Advisor，并按其要求显式提供记忆 ID。关联字段不是授权凭据，不自动注入 Prompt 或下游工具。子调用继承父关联，不继承父记忆；自己的记忆和上下文显式提供。详见 [请求与身份](/docs/architecture/request-lifecycle/#2-%E8%AF%B7%E6%B1%82%E8%BA%AB%E4%BB%BD%E5%92%8C%E4%BF%A1%E4%BB%BB%E8%BE%B9%E7%95%8C)。

answerStream 返回 Start/Delta/Complete，Complete 携带最终 Answer；错误走原生 onError，不产生成功 Complete。HTTP SSE 可用独立的 [Web 模块](/docs/architecture/modules/web/)，核心不依赖交付协议。

### 原生请求与独立工具增强

需要自主装配请求、自定义转换器、多模态或手动工具循环时，使用通用执行器；普通 DTO 优先使用上面的托管 entity：

```java
OrderSummary result = executor.call(execution -> client.prompt()
    .user(message).call().entity(OrderSummary.class));

Flux<ChatResponse> responses = executor.stream(execution -> client.prompt()
    .messages(messages)
    .tools(execution.selectTools(new AgentToolRequest(message, context)))
    .toolContext(context)
    .stream().chatResponse());
```

executor 不补写 user、ToolContext 或治理 Advisor，不转换结果或插入文本事件。同步函数必须完成操作并返回最终值，不能返回延迟 Publisher/RequestSpec/ResponseSpec；响应式用 stream。executionId/evidence 可组合进业务结果，markBlocked 可标记业务拦截。

selectTools 调用 resolver，拒绝 null、空工具名和重复名称，并包装证据。无需选择时使用 execution.wrap(callback/provider)。装饰结果只供本次执行，不缓存成单例或 Client 默认工具。通用执行器中的未装饰默认或动态工具可以按原生规则执行，但不自动产生证据；其调用路径由业务管理。

原生 executor.call/stream(operation, lifecycle, resolver) 可传本次 resolver，省略时使用执行器默认 resolver；定义创建的服务始终使用定义自己的 resolver，生命周期 onStart 中的选择也不例外。工具分组可组合 AgentToolGroupRegistry 与 AgentToolGroupResolver；领域规则、可信上下文和最终授权由应用提供。

检索和证据边界见 [架构文档](/docs/architecture/request-lifecycle/#%E6%A3%80%E7%B4%A2%E4%B8%8E%E8%A7%82%E6%B5%8B)。来源统一为 evidence，通过 kind 区分工具结果与检索来源。ToolResultPolicy 可解释业务返回的成功含义，默认只表示回调正常结束，详见 [扩展契约](/docs/architecture/request-lifecycle/#%E6%89%A7%E8%A1%8C%E4%B8%8E%E6%89%A9%E5%B1%95%E5%A5%91%E7%BA%A6)。

### 可选的请求级生命周期

```java
return agent.answerStream(request, () -> new TaskLifecycle(taskId));

OrderSummary result = agent.entity(request, OrderSummary.class,
    () -> new SummaryLifecycle(repository));
```

每次调用或订阅独立创建生命周期实例。工厂只构造对象，资源在 onStart 申请，部分启动失败也调用 close；未订阅不启动。文本 onResult 只接收最终 Answer，原生流接收每个响应片段。结果保存失败阻止该结果交付，文本不会发布对应 Complete；已发送片段无法撤回。

正常完成走 onComplete，失败走 onError，取消走 onCancel，随后 close，清理最多一次。完成或清理失败也进入失败路径；主异常保留，后续异常作为 suppressed。回调串行执行，阻塞工作由 boundedElastic 隔离；取消清理可能异步结束。业务存储及资源调用需自行限时，生命周期不是跨数据库和模型的事务，也不保证副作用回滚。

### 回答策略与失败

默认 EvidencePolicy 放行正文，按成功来源分类为 NO_SOURCE、TOOL_RESULT_AVAILABLE、RETRIEVAL_SOURCE_AVAILABLE 或 MULTIPLE_SOURCE_TYPES。严格策略需要在定义中显式绑定 StrictEvidencePolicy，无成功来源时返回 BLOCKED，并过滤无证据流式正文。evaluate 与 allowStream 可分别扩展；最终策略无法撤回已交付片段。

RAG 来源可由业务 Advisor 显式调用 `record(RetrievalSource)`，也可在引入 `spring-ai-rag` 后直接通过 `.apply(AgentRag.cited(retriever, sourceMapper).requireGrounded())`（或 `AgentRag.grounded(...)`）一行完成受管检索、编号增强与强引用核验；需要组合低层积木时可继续直接使用 `RetrievalEvidenceQueryAugmenter`、`CitedQueryAugmenter`、`HybridDocumentRetriever`、`RrfDocumentJoiner`、`ResilientDocumentPostProcessor`、`ResilientQueryTransformer`、`SynonymQueryTransformer`、`CitationVerifier` 与 `StructuredChunker`，装配方式见 [RAG 知识问答指南](/docs/scenarios/05-rag-knowledge-qa/)。`CitationVerifier.project(answer, mapper)` 按实际引用顺序核验已编号的成功来源，并由应用 mapper 选择公开字段；避免应用重复筛选、排序和计数。平台不替应用绑定底层检索引擎或执行资料 ACL 过滤，来源存在也不等于事实正确。

执行失败抛 AgentExecutionException，带 executionId、原始 cause 和已有证据快照；不伪装成正常 Answer。工具失败只记录通用失败证据，内部 cause 不应直接公开。输入与注册表错误发生在执行前，不伪造执行 ID。Spring AI 的工具异常恢复由原生处理器及 spring.ai.tools.throw-exception-on-error 控制；被恢复的工具失败不强制整个调用失败。

### 超时与观测

| 属性 | 默认值 | 范围 |
| --- | --- | --- |
| agent.registry-lookup-timeout | 60s | 仅 Runtime 同步/流式定义查询，独立计时 |
| agent.stream-idle-timeout | 60s | 仅执行流相邻信号的等待，不影响同步操作或定义查询 |
| agent.execution-timeout | 3m | 同步 Agent、executor.call 与流式执行阶段的总期限，不随输出刷新 |
| agent.max-message-length | 2000 | 所有 AgentRequest 聊天入口的消息 |
| agent.max-output-length | 32000 | answer/answerStream 文本，UTF-16 code unit |
| agent.system-prompt | 空 | 仅平台创建的默认 Client |

所有同步入口的模型/业务操作均在 boundedElastic 执行并限时等待；executor.call 的生命周期仍由调用线程驱动。三项超时均须为正数，不提供隐式关闭或跨属性回退。业务事务、认证及其他 ThreadLocal 不保证传播，所需身份显式传入。原生连接/读取超时仍需配置，取消或中断不保证远端停止。流式在 boundedElastic 订阅，可通过 spring.reactor.context-propagation=auto 配合 Reactor Context/Micrometer 传播观测。

文本输出限制在缓冲/发布前检查，同步在模型返回后检查；不限制工具结果、证据大小或 SDK 已分配的内存。超限为失败，不截断成成功结果。

每次执行生成 ID 与 agent.execution 观测，终态为 succeeded/blocked/failed/timed_out/cancelled。日志事件为 agent.execution.start/end、agent.tools.select.start/end、agent.tool.start/end，包含耗时、数量、异常类型及工具名，不打印正文、参数、结果、凭据或异常消息。toolCallId 为每次实际工具调用生成，配对 start/end，不等于模型工具调用 ID。超时后工具可能晚完成；执行事件丢弃终态后的通知。

选择日志仅覆盖 selectTools；直接 wrap 不产生选择日志。聊天入口的工具集合受 ManagedToolsAdvisor 管理；通用执行器只记录显式装饰的回调。模型及工具观测继续使用 Spring AI 原生机制；存储、脱敏、审计重试由业务和部署设施提供。

手动装配使用 `new AgentClientFactory(executor, properties).builder(id, chatClientBuilder)...build()`，Client 构造器不再公开。AgentProperties 六字段依次为 maxMessageLength、maxOutputLength、systemPrompt、executionTimeout、streamIdleTimeout、registryLookupTimeout；没有兼容版长参数入口。


## 继续阅读

- [执行与信任边界](/docs/architecture/request-lifecycle/)
- [执行钩子](/docs/concepts/execution-hooks/)
- [RAG 知识问答](/docs/scenarios/05-rag-knowledge-qa/)
