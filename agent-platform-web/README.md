# 可选 SSE 交付适配

`agent-platform-web` 提供默认 SSE 协议、错误转换、心跳和订阅生命周期处理。它依赖 Spring Web 的 `ServerSentEvent`，不引入 Web 服务器 starter、不创建 Controller，也不修改原生 ChatClient 或通用执行器的返回类型。HTTP 应用自行选择 Spring MVC 或 WebFlux。

## 包与职责

```text
quick.start.boot.agentplatform.web
├── AgentSseSupport                 交付适配、心跳和订阅生命周期
├── AgentSseEventMapper             业务协议扩展接口
├── config
│   ├── AgentSseAutoConfiguration   缺失时自动装配
│   └── AgentSseProperties          SSE 交付配置
└── defaultprotocol
    ├── DefaultAgentSseEventMapper  默认事件映射
    ├── AgentSsePayload             默认 data DTO
    ├── AgentSseEventNames          默认事件名
    └── AgentSseMessages            默认安全提示
```

通用适配 API 保留在 `web`，默认协议的四个类位于 `web.defaultprotocol`。使用默认协议时导入该包的 DTO 和常量；自定义协议只需实现 `web.AgentSseEventMapper` 并定义自己的 DTO、事件名和文案。`AgentSseSupport` 的无 mapper 重载组合默认实现，其他重载使用传入的业务映射。

心跳是通用交付机制：`:keep-alive` 注释由适配器内部命名常量维护，不属于默认协议的事件名，也不产生业务 data。默认协议类型只定义在 `web.defaultprotocol`，通用扩展接口不要求业务复用默认 payload 或事件名。

## 默认接入

Web 应用引入此模块；只需执行增强的应用引入 `agent-platform-spring-ai` 即可：

```xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-web</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
```

Boot 通过 AutoConfiguration.imports 装配 `AgentSseSupport` 和 `AgentSseProperties`。适配器不要求存在模型或 AgentClient；业务提供同类型适配器 Bean 时默认装配退让。

Controller 注入 AgentClient 和 AgentSseSupport 后只负责业务输入与路由：

```java
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;

@PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody Question question) {
    return sse.adapt(agent.answerStream(AgentRequest.builder(question.message()).toolContext(contextFromBusiness()).build()));
}
```

文本入口返回 `Flux<AgentStreamEvent>`，具有三个明确的事件类型：

| 核心事件 | 默认 SSE event | data |
| --- | --- | --- |
| `Start(executionId)` | `start` | executionId、notice |
| `Delta(executionId, text)` | `delta` | executionId、text |
| `Complete(result)` | `complete` | executionId、最终 Answer result |
| 上游错误信号 | `error` | executionId、通用 notice、失败时已有 evidence |

默认事件名和安全提示集中在 `AgentSseEventNames`、`AgentSseMessages` 中，业务不需要复制这些常量。自定义协议的事件名和文案由业务模块自行定义，例如 demo 的 `DemoSseEventNames` 与 `DemoSseMessages`；它们只代表业务线协议，不会改变核心 `AgentStreamEvent` 类型。

文本流的正常阶段由类型明确表达。执行错误继续通过 Reactor onError 传播；Web 适配器负责将其转换为一次 error 事件，不追加 complete。SSE 序列随后正常结束，客户端仍应把 error 当作业务失败。执行器在转换前已经记录 failed/timed_out，交付完成不会修改该终态。

默认错误映射从 AgentExecutionException 读取执行 ID 和证据；其他错误使用本次订阅已看到的事件 ID，尚未收到事件时为 null。默认 payload 不含原始 cause、异常消息或堆栈。适配器不会虚构执行 ID，不负责生成或持久化证据。

调用 `answerStream` 时同步抛出的参数校验异常发生在适配前，仍由应用的 HTTP 异常处理器交付，例如 demo 返回 HTTP 400。响应写出后的 IO 错误及网络断开由 Web 容器处理；适配器只能传播上游取消，不能保证错误事件已送达客户端。

## 业务定制

自定义事件名称、payload 类型或错误文案时，实现 `AgentSseEventMapper<T>`。`map(event)` 负责正常事件的协议映射，`mapError(error, executionId)` 负责失败事件的格式和允许公开的内容。

可运行实现见 [DemoSseEventMapper](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventMapper.java)：它将 Start、Delta、Complete 映射为 `ready / content / finished`，错误映射为 `problem`，业务 DTO 使用 `requestId / value`。事件名和文案分别维护在 [DemoSseEventNames](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventNames.java) 与 [DemoSseMessages](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseMessages.java)，mapper 引用常量，不重复编写协议字符串。Controller 注入业务 mapper 后组合调用：

```java
return sse.adapt(agent.answerStream(AgentRequest.builder(message).toolContext(context).build()), businessMapper);
```

mapper 可注册为业务 Bean 注入 Controller，也可复用无状态实例。它只处理协议映射，不需要复制心跳、单次订阅和取消处理；不要在 mapper 内订阅、重试或重新调用 Agent。自定义错误映射负责决定可公开字段，避免直接返回异常对象。

任意原生 Flux 也能复用交付机制，业务提供两个映射函数：

```java
return sse.adapt(responses, businessProtocol::mapResponse, businessProtocol::mapError);
```

`businessProtocol` 是业务自己的映射对象，两个方法分别接收上游元素和 Throwable，并返回相同 payload 类型的 `ServerSentEvent<T>`；也可传入 Lambda。此重载只处理交付，不生成文本 Start/Complete、不执行回答策略。可运行示例见 [GovernanceExamplesController](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/GovernanceExamplesController.java)，其事件名同样引用业务及默认协议常量。无需 SSE 适配时，业务直接返回原生 Flux；框架不自动拦截 Controller 返回值。

## 心跳与生命周期

```yaml
agent:
  sse:
    heartbeat-interval: 2s
```

默认每 2 秒发送 `:keep-alive` 注释，不包含业务 data。配置 `0s` 禁用心跳，负值启动失败。此属性由 Web 模块提供，不属于执行器配置。

每次下游订阅只订阅一次业务源；重新订阅会重新执行，适配器不缓存、不重放、不自动重试。每次订阅的错误 ID 和心跳结束信号独立。

业务源完成、错误映射结束或下游取消时，心跳随之停止。取消传递给业务源，不转换成错误事件。心跳在 AgentRequestExecutor 之外生成，不刷新模型空闲超时，也不延长总执行期限。慢消费者可丢弃多余心跳；业务数据继续遵循 Reactor 背压及 Web 容器交付语义。

适配器不保证撤销下游副作用或终止不可中断操作；治理结束也不等于全部网络字节已交付。执行器负责执行观测，Web 模块不重复创建执行日志、指标或执行 ID。

## 示例与验证

demo 的 `/api/agent/stream` 使用默认适配，`/api/examples/text/custom-stream` 使用业务 mapper 和 `ready/content/finished/problem` 协议，治理示例复用任意 Flux 适配入口。源代码见 [demo 文档](../agent-platform-demo-app/README.md) 与 [HTTP 请求集合](../agent-platform-demo-app/examples.http)。

模块测试使用虚拟时间验证心跳终止、空闲超时隔离、背压、取消、重复订阅和映射失败；demo 的 HTTP 测试验证默认/自定义协议、失败证据、执行终态及断连取消。运行仓库根目录的 `mvn verify`。
