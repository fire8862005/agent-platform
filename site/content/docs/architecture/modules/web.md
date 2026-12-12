---
title: "HTTP 与 SSE 交付"
description: "将已有执行结果与事件流转换为公开 HTTP/SSE 负载，集中处理错误、心跳和任务游标。"
weight: 70
---

![HTTP 与 SSE 交付架构](/images/architecture/web.svg)
{.architecture-light}

![HTTP 与 SSE 交付架构](/images/architecture/web-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

HTTP Controller 选择已有执行 Publisher，Web 模块负责公开投影与传输。认证、业务成功条件和可恢复任务的授权由应用提供。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  C[应用创建执行 Publisher] --> S[HTTP 订阅适配流]
  S --> U[订阅上游]
  U --> E{信号类型}
  E -->|执行事件| M[mapper 投影公开字段]
  E -->|异常| F[安全错误映射]
  E -->|正常结束| T[结束交付并停止心跳]
  M --> O[SSE 发送]
  F --> O
  H[独立心跳计时器] --> O
  O -->|客户端断开| X[取消订阅并清理]
  X --> T
~~~

### 调用时序：组件怎样交接

心跳发生在执行器外，不刷新模型空闲超时。SseSupport 只订阅、映射、心跳与传播取消；不做会话读取、CAS 或提交前 Complete 暂存。重复订阅冷 Publisher 可能再次执行 Agent，不等同于按游标补发持久任务事件。

~~~mermaid
sequenceDiagram
  autonumber
  participant B as 浏览器
  participant C as Controller
  participant S as AgentSseSupport
  participant E as 上游执行 Publisher
  B->>C: 请求事件流
  C->>S: adapt(source, mapper)
  C-->>B: 返回 SSE Publisher
  B->>S: 建立订阅
  S->>E: 订阅上游
  loop 执行期间
    E-->>S: Start / Delta / Complete（若上游发出）
    Note over E: Complete 是否已在执行器内通过历史提交与终结清理，由上游 Client 装配决定
    S-->>B: mapper 投影后的事件
    opt 心跳已启用
      S-->>B: keep-alive 注释
    end
  end
  alt 上游异常
    E-->>S: onError
    S-->>B: 安全错误事件
  else 客户端断开
    B-->>S: 取消订阅
    S->>E: 传播取消
  end
  Note over S,E: SseSupport 不负责持久化；结束时停止心跳
~~~

成功 Complete 的业务含义由上游定义。挂载 ConversationSupport.scoped(...).history() 后由执行器先完成提交再交付终态；多调用编排可通过 ConversationSupport.execute 显式提交；MDS 的结果事件是应用自己的协议。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **接收已有执行结果**：上游执行由应用明确创建，入口为 `AgentStreamEvent`。
2. **投影公开字段**：通过 mapper 限制输出与错误信息，入口为 `AgentPublicAnswer`。
3. **适配 HTTP / SSE**：订阅上游、映射事件并发送心跳，入口为 `AgentSseSupport`。

## 应用需要提供

- 应用控制器、公开 DTO 和已有执行 Publisher。
- 任务归属授权、事件映射、心跳与断连策略。

## 能力边界

适配器订阅上游；上游是冷流时重新订阅可能再次执行。认证与业务终态由应用负责。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-web`。

| 依赖 | 类型 |
| --- | --- |
| [quick-start-boot-spring-ai](/docs/architecture/modules/spring-ai/) | 平台模块 |
| [quick-start-boot-agent-task-state](/docs/architecture/modules/task-state/) | 平台模块 |
| `spring-web` | 外部库或业务样例 |
| `spring-boot-autoconfigure` | 外部库或业务样例 |
| `spring-boot-configuration-processor` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [AgentPublicAnswer](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/AgentPublicAnswer.java) | 投影公开字段 |
| [AgentSseSupport](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/AgentSseSupport.java) | 适配 HTTP / SSE |
| [AgentSseEventMapper](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/AgentSseEventMapper.java) | 负载与事件映射 |
| [AgentHttpExceptionHandler](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/AgentHttpExceptionHandler.java) | HTTP 错误边界 |
| [TaskRunSseSupport](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/TaskRunSseSupport.java) | 持久任务交付 |

## 接入与配置

`agent-platform-web` 提供默认 SSE 协议、错误转换、心跳和订阅生命周期处理。它依赖 Spring Web 的 `ServerSentEvent`，不引入 Web 服务器 starter、不创建 Controller，也不修改原生 ChatClient 或通用执行器的返回类型。HTTP 应用自行选择 Spring MVC 或 WebFlux。

### 包与职责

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

### 可恢复任务交互的 HTTP 辅助

依赖 `agent-platform-task-state` 的应用可选用 `TaskOwnerResolver`、`TaskAccessAuthorizer` 和 `TaskRunSseSupport`：前者只定义从 HTTP `Principal` 映射到 `TaskKey` 的扩展点，第二个在映射后接入现有任务 ACL，二者都不执行登录、JWT 验证或授权策略；后者校验 `Last-Event-ID`/`after` 游标，并把应用提供的安全事件投影包装成带游标 ID 的 SSE。应用必须从可信认证上下文构造 owner，并自行白名单映射事件内容；辅助类不会暴露存储中的原始 payload，也不创建路由、调度或重连循环。认证与授权边界见 [请求、身份和信任边界](/docs/architecture/request-lifecycle/#2-%E8%AF%B7%E6%B1%82%E8%BA%AB%E4%BB%BD%E5%92%8C%E4%BF%A1%E4%BB%BB%E8%BE%B9%E7%95%8C)。

`TaskRunStore` 负责跨进程保存任务运行状态和事件；Controller 决定何时读取、续传以及是否重新启动 Agent。应用仍负责认证、任务 ACL、领域校验和事件保留策略。

### 默认接入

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

文本入口返回 `Flux<AgentStreamEvent>`。普通内容和需要用户动作的交互是两类不同事件：

| 核心事件 | 默认 SSE event | data |
| --- | --- | --- |
| `Start(executionId)` | `start` | executionId、notice |
| `Delta(executionId, text, format)` | `delta` | executionId、text、format |
| `Complete(result)` | `complete` | executionId、仅含 answer/executionId 的结果投影 |
| `InteractionRequested(executionId, interactionId, kind, prompt, format)` | `interaction` | executionId、format、交互 ID/类型/提示 |
| 上游错误信号 | `error` | executionId、通用 notice；不序列化原始 evidence |

默认事件名和安全提示集中在 `AgentSseEventNames`、`AgentSseMessages` 中，业务不需要复制这些常量。自定义协议的事件名和文案由业务模块自行定义，例如 demo 的 `DemoSseEventNames` 与 `DemoSseMessages`；它们只代表业务线协议，不会改变核心 `AgentStreamEvent` 类型。

`Delta` 和 `InteractionRequested` 带有 `AgentContentFormat`。默认值是 `PLAIN_TEXT`，前端应按纯文本处理；只有业务明确返回 `MARKDOWN` 时才使用安全 Markdown 渲染器。格式元数据由协议传递，框架不决定模型文案是否使用 Markdown；交互的提示、类型和何时进入等待状态仍由业务 Agent 决定。

文本流的正常阶段由类型明确表达。执行错误继续通过 Reactor onError 传播；Web 适配器负责将其转换为一次 error 事件，不追加 complete。SSE 序列随后正常结束，客户端仍应把 error 当作业务失败。执行器在转换前已经记录 failed/timed_out，交付完成不会修改该终态。

默认错误映射从 AgentExecutionException 读取执行 ID；其他错误使用本次订阅已看到的事件 ID，尚未收到事件时为 null。原始 evidence 继续保留在服务端异常和执行结果中，但默认 payload 及业务 SSE DTO 不应序列化 evidence、原始 cause、异常消息或堆栈。业务 mapper 可把证据转换为用户提示。适配器不会虚构执行 ID，不负责生成或持久化证据。

调用 `answerStream` 时同步抛出的参数校验异常发生在适配前，仍由应用的 HTTP 异常处理器交付，例如 demo 返回 HTTP 400。响应写出后的 IO 错误及网络断开由 Web 容器处理；适配器只能传播上游取消，不能保证错误事件已送达客户端。

### 业务定制

自定义事件名称、payload 类型或错误文案时，实现 `AgentSseEventMapper<T>`。`map(event)` 负责正常事件的协议映射，`mapError(error, executionId)` 负责失败事件的格式和允许公开的内容。

可运行实现见 [DemoSseEventMapper](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventMapper.java)：它将 Start、Delta、InteractionRequested、Complete 映射为 `ready / content / interaction / finished`，错误映射为 `problem`，业务 DTO 使用 `requestId / value`。事件名和文案分别维护在 [DemoSseEventNames](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventNames.java) 与 [DemoSseMessages](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseMessages.java)，mapper 引用常量，不重复编写协议字符串。Controller 注入业务 mapper 后组合调用：

```java
return sse.adapt(agent.answerStream(AgentRequest.builder(message).toolContext(context).build()), businessMapper);
```

mapper 可注册为业务 Bean 注入 Controller，也可复用无状态实例。它只处理协议映射，不需要复制心跳、单次订阅和取消处理；不要在 mapper 内订阅、重试或重新调用 Agent。自定义错误映射负责决定可公开字段，避免直接返回异常对象。

任意原生 Flux 也能复用交付机制，业务提供两个映射函数：

```java
return sse.adapt(responses, businessProtocol::mapResponse, businessProtocol::mapError);
```

`businessProtocol` 是业务自己的映射对象，两个方法分别接收上游元素和 Throwable，并返回相同 payload 类型的 `ServerSentEvent<T>`；也可传入 Lambda。此重载只处理交付，不生成文本 Start/Complete、不执行回答策略。可运行示例见 [GovernanceExamplesController](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/GovernanceExamplesController.java)，其事件名同样引用业务及默认协议常量。无需 SSE 适配时，业务直接返回原生 Flux；框架不自动拦截 Controller 返回值。

### 心跳与生命周期

```yaml
agent:
  sse:
    heartbeat-interval: 2s
```

默认每 2 秒发送 `:keep-alive` 注释，不包含业务 data。配置 `0s` 禁用心跳，负值启动失败。此属性由 Web 模块提供，不属于执行器配置。

每次下游订阅只订阅一次业务源；重新订阅会重新执行，适配器不缓存、不重放、不自动重试。每次订阅的错误 ID 和心跳结束信号独立。

业务源完成、错误映射结束或下游取消时，心跳随之停止。取消传递给业务源，不转换成错误事件。心跳在 AgentRequestExecutor 之外生成，不刷新模型空闲超时，也不延长总执行期限。慢消费者可丢弃多余心跳；业务数据继续遵循 Reactor 背压及 Web 容器交付语义。

适配器不保证撤销下游副作用或终止不可中断操作；治理结束也不等于全部网络字节已交付。执行器负责执行观测，Web 模块不重复创建执行日志、指标或执行 ID。

### 示例与验证

demo 的 `/api/agent/stream` 使用默认适配，`/api/examples/text/custom-stream` 使用业务 mapper 和 `ready/content/finished/problem` 协议，治理示例复用任意 Flux 适配入口。源代码见 [demo 文档](/docs/architecture/modules/app/) 与 [HTTP 请求集合](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/examples.http)。

模块测试使用虚拟时间验证心跳终止、空闲超时隔离、背压、取消、重复订阅和映射失败；demo 的 HTTP 测试验证默认/自定义协议、失败证据、执行终态及断连取消。运行仓库根目录的 `mvn verify`。


## 继续阅读

- [HTTP 与 SSE](/docs/scenarios/02-http-sse-delivery/)
- [任务、审批与恢复](/docs/scenarios/07-task-state-approval-recovery/)
