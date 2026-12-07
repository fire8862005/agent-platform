---
title: "执行与治理"
description: "把 Agent 定义、请求准备、模型调用、受管工具和生命周期组织在同一执行边界内。"
weight: 30
---

![执行与治理架构](/images/architecture/spring-ai.svg)
{.architecture-light}

![执行与治理架构](/images/architecture/spring-ai-dark.svg)
{.architecture-dark}

## 主流程

1. **选择执行定义**：固定定义调用，或顶层策略路由，入口为 `AgentClient / AgentRuntime`。
2. **准备并约束请求**：装配上下文、预算与受管工具，入口为 `AgentRequestExecutor`。
3. **模型与结果交付**：托管调用、转换和生命周期回调，入口为 `ChatClient`。

## 应用需要提供

- 模型 ChatClient、AgentDefinition 和 AgentRequest。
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
| [AgentClient](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java) | 选择执行定义 |
| [AgentRuntime](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRuntime.java) | 选择执行定义 |
| [AgentRequestExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestExecutor.java) | 准备并约束请求 |
| [AgentDefinition](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentDefinition.java) | 定义与准备 |
| [AgentExecutionScope](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentExecutionScope.java) | 执行范围与委派 |
| [ContextBudget](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/context/ContextBudget.java) | 上下文与 RAG |

## 接入与配置

首次接入见 [API 快速上手](/docs/start/quickstart/)。聊天 API 接收 `AgentRequest`，共享配置由 `AgentDefinition` 声明。

### 组件与装配

| 组件 | 职责 |
| --- | --- |
| AgentDefinition | ID、ChatClient、工具 resolver 与文本 EvidencePolicy |
| AgentRequest | 消息、关联元数据、工具上下文与原生配置 |
| AgentExecutionPolicy | 定义与请求可收紧的执行/空闲期限及子树调用上限 |
| AgentRequestPreparer / AgentPreparationInput | 可选的同步准备策略及本次只读输入 |
| AgentPreparationResult / AgentPreparationContext | 显式配置结果、剩余期限、活动门禁与资源取消登记 |
| AgentClientFactory | `create(definition)`，复用已注入的执行器 |
| AgentClient | 绑定一个定义的文本及原生聊天入口 |
| AgentRegistry / AgentRuntime | 定义查询、按 ID 路由与受限子委派 |
| AgentRequestExecutor | 任意业务类型的通用执行边界 |
| AgentRequestContext | 本次执行、工具治理、来源与证据快照 |
| AgentExecutionLifecycle | 必须影响成功与否的业务提交与清理 |
| ExecutionEventSink | 尽力交付的观察通知 |
| `rag.*`（可选 `spring-ai-rag`） | 多路混合检索与 RRF 融合、查询改写/重排等待超时与降级、同义词扩展、引用溯源与核验、结构化/父子分块 |

自动配置通过 AutoConfiguration.imports 发现，无须扫描平台包。提供同类型 Bean 时相应默认配置退让。ObjectMapper 存在时可装配默认执行器，无须 ChatClient/ChatModel；已有执行器时可装配 factory。无观测注册表时用 NOOP。模型 starter 和 Web starter 由应用选择。默认执行器接收 `tools.jackson.databind.ObjectMapper`，直接复用 Boot 4 的 Jackson 3 Bean；JDBC 任务状态与 MCP 适配也采用相同版本。

默认 `InMemoryAgentRegistry` 汇总 AgentDefinition Bean，重复 ID 启动失败，并以 `MutableAgentRegistry` Bean 暴露运行时 `register`、`replace` 和 `remove`。`AgentRuntime` 只依赖查询接口 `AgentRegistry`。应用提供自定义 `AgentRegistry` Bean 时，默认实现自动退让；自定义目录需自行负责定义发现和更新，普通 `AgentRegistry` 不承诺可变操作。没有定义且有单一候选 ChatClient 时创建 ID 为 default 的定义，使用容器 resolver 和 EvidencePolicy。单一候选指唯一或有 @Primary。有单一候选定义时创建默认 AgentClient；多个定义没有主候选时使用 Runtime 或显式 factory.create(definition)。

默认 resolver 返回空集合，不扫描容器 ToolCallbackProvider。定义 builder 的 tools/provider 与 toolResolver 后设置者替换前者；省略工具为空，省略策略使用新的通用 EvidencePolicy，不隐式继承容器策略。默认 Client 仅在 agent.system-prompt 非空时设置 system；业务声明 Client 后该属性不再自动应用。

### 聊天入口

```java
var definition = AgentDefinition.builder("order", client)
    .tools(orderTools)
    .evidencePolicy(new StrictEvidencePolicy())
    .build();
var agent = factory.create(definition);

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

RAG 来源可由业务 Advisor 显式调用 `record(RetrievalSource)`，也可用可选的 `RetrievalEvidenceQueryAugmenter` 或 `rag` 包内置的 `CitedQueryAugmenter`（自动注入 `[1]..[N]` 编号、空上下文拒答并写入带 `citationIndex` 的来源证据）适配 Spring AI `QueryAugmenter`。当应用引入 `spring-ai-rag` 后，还直接复用 `rag` 包提供的 `HybridDocumentRetriever`、`RrfDocumentJoiner`、`ResilientDocumentPostProcessor`、`ResilientQueryTransformer`、`SynonymQueryTransformer`、`CitationVerifier` 与 `StructuredChunker`，装配方式见 [RAG 知识问答指南](/docs/scenarios/05-rag-knowledge-qa/#%E5%85%88%E9%80%89%E6%9C%80%E5%B0%8F%E8%B7%AF%E5%BE%84)。`CitationVerifier.project(answer, mapper)` 按实际引用顺序核验已编号的成功来源，并由应用 mapper 选择公开字段；避免应用重复筛选、排序和计数。最小接线与持久多轮 + SSE 组合见上述指南。平台不替应用绑定底层检索引擎或执行资料 ACL 过滤，来源存在也不等于事实正确。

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

手动装配使用 new AgentClientFactory(executor, properties).create(definition)，Client 构造器不再公开。AgentProperties 六字段依次为 maxMessageLength、maxOutputLength、systemPrompt、executionTimeout、streamIdleTimeout、registryLookupTimeout；没有兼容版长参数入口。


## 继续阅读

- [执行与信任边界](/docs/architecture/request-lifecycle/)
- [执行钩子](/docs/concepts/execution-hooks/)
- [RAG 知识问答](/docs/scenarios/05-rag-knowledge-qa/)
