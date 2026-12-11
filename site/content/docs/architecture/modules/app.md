---
title: "示例应用装配"
description: "用可运行的 Spring Boot 应用展示执行、工具、RAG、SSE 和任务能力如何组合。"
weight: 100
---

![示例应用装配架构](/images/architecture/app.svg)
{.architecture-light}

![示例应用装配架构](/images/architecture/app-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

Bean 装配发生在启动阶段，Controller 接收请求发生在运行阶段。模型、Prompt、工具、上下文与策略通过 AgentClientFactory.builder(...) 一次性构建为 AgentClient；每轮请求由应用提供消息和可信上下文，可直接调用固定 AgentClient，也可选择 AgentRuntime 路由。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  subgraph BOOT[启动装配]
    C[配置与 ChatClient.Builder] --> A[AgentClientFactory.builder 构建 AgentClient]
    A --> R[自动注册为 AgentRegistry 供可选 AgentRuntime 使用]
  end
  subgraph RUN[运行请求]
    H[Controller 接收消息并认证授权] --> Q[应用按需准备上下文/历史参数]
    Q --> I[构造 AgentRequest]
    I --> X{调用方式}
    X -->|固定助手| E[AgentClient]
    X -->|按 ID 路由| Y[AgentRuntime]
    Y --> E
    E --> P[公开 DTO 或 SSE mapper]
    P --> O[交付调用方]
  end
  A --> E
  R --> Y
~~~

### 调用时序：组件怎样交接

图示最小聊天入口。检索、会话、任务和 MCP 在相应业务需要时显式挂接，Demo 本身不为所有入口提供生产登录与权限配置。

~~~mermaid
sequenceDiagram
  autonumber
  participant B as 调用方
  participant C as Controller / 应用
  participant R as 可选 AgentRuntime
  participant P as RoutePolicy / Registry
  participant A as AgentClient
  participant X as ChatClient / 执行器
  participant W as 应用 Web 投影
  B->>C: 请求与消息
  C->>C: 认证授权、校验并构造 AgentRequest
  alt 直接调用固定助手
    C->>A: answer / answerStream
  else 按 ID 使用 Runtime
    C->>R: 请求与 agentId
    R->>P: 可选顶层路由与注册表查找
    P-->>R: 已注册 AgentClient
    R->>A: 直接调用对应 Client
  end
  A->>X: 执行已装配的模型、工具、上下文与可选自动历史
  X-->>A: 响应或流
  A-->>C: Answer / AgentStreamEvent
  C->>W: 应用选择公开投影与交付协议
  W-->>B: JSON 或 SSE
~~~

app 展示装配方式，独立样例保留自己的领域流程。共享模块不反向依赖 Controller，也不会自动接管业务登录、审批或交易规则。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **接收应用请求**：确定请求入口和公开协议，入口为 `AgentChatController`。
2. **装配定义与策略**：模型、Prompt、工具与业务规则，入口为 `DemoConfiguration`。
3. **调用执行并交付**：按需求连接 web 与可选机制，入口为 `AgentClient / AgentRuntime`。

## 应用需要提供

- 运行配置、模型连接和各样例需要的服务。
- 应用登录授权、领域工具和公开结果字段。

## 能力边界

app 展示装配方式；独立业务样例位于 samples/，核心模块不反向依赖示例应用。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-demo-app`。

| 依赖 | 类型 |
| --- | --- |
| `postgresql` | 外部库或业务样例 |
| `spring-boot-starter-jdbc` | 外部库或业务样例 |
| [quick-start-boot-agent-mcp-client](/docs/architecture/modules/mcp-client/) | 平台模块 |
| `spring-boot-configuration-processor` | 外部库或业务样例 |
| `spring-boot-starter-actuator` | 外部库或业务样例 |
| `spring-ai-starter-model-ollama` | 外部库或业务样例 |
| `spring-ai-rag` | 外部库或业务样例 |
| [quick-start-boot-web](/docs/architecture/modules/web/) | 平台模块 |
| `quick-start-boot-agent-booking-sample` | 外部库或业务样例 |
| `quick-start-boot-tool-local-sample` | 外部库或业务样例 |
| `quick-start-boot-tool-remote-sample` | 外部库或业务样例 |
| `spring-boot-starter-webmvc` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [AgentChatController](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentChatController.java) | 接收应用请求 |
| [DemoConfiguration](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/config/DemoConfiguration.java) | 装配定义与策略 |
| [RuntimeExamplesController](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/RuntimeExamplesController.java) | 专项示例入口 |
| [RagExamplesController](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/RagExamplesController.java) | 知识与工具示例 |
| [BookingAssistantService](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) | 任务业务示例 |

## 接入与配置

demo 是业务应用，示例控制器、业务协议定制、工具分组、审核策略和会话管理在此模块中。框架核心提供执行增强，业务直接使用 Spring AI 原生 API；可选 `agent-platform-web` 提供默认 SSE 交付、心跳、错误转换与订阅生命周期处理。

首次接入见 [API 快速上手及推荐顺序](/docs/start/quickstart/#5-%E6%8C%89%E9%9C%80%E8%BF%90%E8%A1%8C%E7%A4%BA%E4%BE%8B)。启用 `runtime-examples,strict-evidence` 可运行三个 Agent：`customer` 仅使用本地工具并显式绑定严格策略，`assistant` 无工具且使用通用策略，`coordinator` 只能委派 `customer`；不需要远程样例服务或数据库。

### 启动与请求

默认 Web 预订入口需要先按[数据库管理](/docs/reference/database/)初始化公共 PG 和 `.local/database.properties`。在仓库根目录使用 JDK 25，并显式加载公共连接配置；Maven 的应用工作目录不一定是仓库根目录，因此配置路径先解析为绝对路径：

```powershell
$databaseDefaults = (Resolve-Path ./config/database.properties).Path.Replace('\', '/')
$databasePrivate = (Resolve-Path ./.local/database.properties).Path.Replace('\', '/')
$env:SPRING_CONFIG_ADDITIONAL_LOCATION = "file:$databaseDefaults,file:$databasePrivate"
python scripts/legacy-server.py
# 在另一个终端先设置上述三个配置变量，再运行；使用本机 Ollama 或通过环境变量指定模型地址和名称
mvn -pl agent-platform-app -am install -DskipTests
mvn -f agent-platform-app/pom.xml spring-boot:run
```

不需要模型的示例包括直接工具调用及 `/api/examples/governance/*`；它们仍使用统一执行器。远程工具需要 Python 样例服务。原生响应、结构化结果、文本及会话示例需要模型在线。工具调用是否发生由模型决定，确定性测试使用 Ollama 协议替身验证完整工具循环。

在 IDEA HTTP Client 打开 [examples.http](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/examples.http)，逐项执行请求。PowerShell 也可以调用：

```powershell
$body = @{message = '简单解释什么是 Agent'} | ConvertTo-Json
Invoke-RestMethod http://127.0.0.1:18180/api/examples/native/response -Method Post -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
curl.exe -N http://127.0.0.1:18180/api/examples/governance/ticks
```

`Ctrl+C` 停止流请求。选择一个可选场景启动：

```powershell
mvn -f agent-platform-app/pom.xml spring-boot:run '-Dspring-boot.run.profiles=grouped-tools,strict-evidence'
```

### 对话式订票助手

服务启动后打开 <http://127.0.0.1:18180/>。页面只有自然语言输入；右侧任务信息只读展示服务端快照。可通过“预算改成 2200 元”等表达触发订票约束补丁，模糊或不合法的补丁会由助手继续澄清。任务状态、run 与事件保存在公共 PG 的 `agent_task` schema；航空模拟器的报价与幂等订单保存在 `booking_demo`，不涉及真实交易。

页面使用 `GET /api/booking/task` 读取快照、`POST /api/booking/stream` 发送 `{"interactionId":"<快照里的 pendingInteractionId>","message":"..."}`，并从 `GET /api/booking/events` 携带 `Last-Event-ID` 回放任务摘要。过期交互返回 `INTERACTION_STALE`，页面保留草稿并刷新，不会自动重发。没有字段写入 API；身份和任务 owner 固定为单一的本地演示主体，因此该接口不适合暴露到不可信网络或作为生产认证方案。Agent 流与任务事件分别使用短请求和事件游标；事件负载不保存用户消息正文。模型对话记忆保存在进程内，进程重启后任务快照与事件保留，正在执行中的模型调用不会自动恢复。

断开 SSE 不会回滚订票工具已完成的写入。只要本轮还有本地同步工具未退出，任务就保持 `RUNNING`，不能开始下一轮。工具退出后，如方案有变更，先记 `TASK_STATE_UPDATED`，再记 `INPUT_REQUESTED`；客户端以快照中的新交互 ID 继续提交。该策略不保证跨进程或远端异步操作停止。

订票字段由业务通过 task-state 的 `TaskStatePatchProposalValidator.FieldDefinition` 显式注册；字段描述、澄清问题、normalizer 和 patchFactory 都由业务提供，框架不自动发现字段，也不维护订票字段词典。补丁提议拒绝通过稳定 `code`（如 `INVALID_PROPOSAL`、`EVIDENCE_NOT_FOUND`）分类，`reason` 仅供说明。订票 SSE 使用业务实现的 `AgentSseEventMapper` 按错误码转换失败文案：页面只显示业务 `notice`，原始 evidence 仍保留在服务端执行结果和日志中。

这个场景使用 BookingRunFlow 的明确状态转换，不接入 LiteFlow 或通用工作流引擎。只有需要定时唤醒、跨服务重试/补偿、租约或长时间自动推进时，才评估完整工作流运行时；代码优先的持久长流程优先评估 Temporal，需要 BPMN 和人工任务运营时评估 Flowable/Camunda。LiteFlow 适合可动态配置的业务规则链，不承担持久化任务恢复。

### 能力与入口

| 框架能力 | 示例入口 / 实现 | 检查方式 |
| --- | --- | --- |
| 缺失时默认装配 | 平台默认空工具；demo 自己声明 resolver 绑定两个样例 provider | 无证据正文放行；自动配置测试验证无模型时也能装配 executor |
| 同步文本便捷组合 | `POST /api/agent` | 返回公开答复、来源状态和执行 ID，不发送原始工具证据 |
| Runtime 按 ID 路由 | `runtime-examples` + `POST /api/examples/runtime/{agentId}`、`/{agentId}/stream` | customer/assistant 的工具与文本策略独立，流式复用默认 SSE |
| Runtime 原生托管 | `runtime-examples` + `POST /api/examples/runtime/{agentId}/native`、`/{agentId}/native/stream` | 保留 ChatResponse；仍托管工具，不应用文本 EvidencePolicy，原生流不生成 start/complete |
| Runtime 子 Agent 委派 | `runtime-examples` + `POST /api/examples/runtime/coordinator`；CustomerAgentDelegationTool | 固定委派 customer，再由子 Agent 查询本地工具；子模型摘要不视为父执行的事实证据，父回答仍为 NO_SOURCE |
| 并行子 Agent 与跨轮 scope | `ParallelAgentExample` / `ParallelExampleTest`，离线运行 | 每轮最多两个子调用，累计两轮，共享工具/子调用预算及截止时间；边界由 ParallelAgentTest、ExecutionScopeTest 验证 |
| MCP 通用接入 | `mcp-example` + `POST /api/examples/mcp` 或 `/stream` | 公共客户端模块按执行准备连接；可信单操作者配置与工具白名单，参见 [统一指南](/docs/architecture/request-lifecycle/#mcp-%E6%8E%A5%E5%85%A5) |
| 受治理准备与动态工具 | `PreparedAgentExample` / `PreparationExampleTest`，离线 Java 示例 | 可信准备权限同时约束资料可见性与工具暴露，resolver 读取本轮上下文；问题措辞不授予权限 |
| 准备治理及八入口一致性 | `PreparationContractTest` / `PreparationGovernanceTest` | 固定阶段、每订阅独立、共享期限、实际资源取消、阻塞/迟到生命周期、配置复制与工具门禁 |
| 业务生命周期 | `runtime-examples` + `POST /api/examples/runtime/{agentId}/lifecycle`、`/{agentId}/lifecycle/stream`；DemoAnswerLifecycle | 每次执行独立实例，demo.task.* 展示启动、结果、成功、失败、取消与清理；customer/unknown 演示失败 |
| 原生 RAG Advisor 与统一来源 | `POST /api/examples/rag`、`/api/examples/rag/stream` | 首次请求通过 EmbeddingModel 建立内存演示索引；原生向量检索命中后返回 RETRIEVAL_SOURCE_AVAILABLE |
| 文本流、最终策略与交付错误 | `POST /api/agent/stream` | start/delta/complete/error，失败不发送 complete；心跳位于执行器之外 |
| 自定义 SSE 协议 | `POST /api/examples/text/custom-stream`；DemoSseEventMapper | ready/content/finished/problem，业务 DTO 使用 requestId/value；复用同一心跳和取消处理 |
| 任意 Flux 的 SSE 交付 | `/api/examples/governance/idle`、`/ticks` | 泛型映射保留业务 tick/error 协议，由 AgentSseSupport 管理交付生命周期 |
| 完整原生响应与结果自定义 | `POST /api/examples/native/response` | 业务的 ExecutionResult 包含原生 ChatResponse，保留 metadata/usage |
| 原生结构化输出 | `POST /api/examples/native/entity` | `.entity(Summary.class)`，响应 value 为 title/summary DTO |
| 托管结构化输出 | `runtime-examples` + `POST /api/examples/runtime/{agentId}/entity` | `runtime.entity(request, Summary.class)`，复用定义、准备、工具治理与类型化生命周期 |
| 原生响应流 | `POST /api/examples/native/stream` | `Flux<ChatResponse>` 直接交付；不补文本协议事件，不做证据过滤 |
| demo 工具选择 | `POST /api/examples/tools/selected` | demo 显式绑定本地和远程 provider；返回实际执行的证据，选中集合查看 select 日志 |
| 工具分组与 context 选择 | `grouped-tools` + `/api/examples/tools/selected` | body 中 toolGroup=local/remote；未知或缺失组为空集合 |
| 显式工具组兼容入口 | `custom-routing` + 同上入口 | 与 `grouped-tools` 共用可信 `toolGroup`；缺失或未知组为空集合，问题前缀不参与选择 |
| 单 callback 装饰 | `POST /api/examples/tools/callback` | 仅本地工具，不使用 resolver；观察证据及工具日志 |
| provider 装饰 | `POST /api/examples/tools/provider` | 仅远程工具，不使用 resolver；观察证据及工具日志 |
| 无模型的原生工具执行 | `GET /api/tools/local-customer/C1001`、`/remote-customer/C1001` | executionId、value、evidence；本地 unknown 或远程 missing 返回 500 和失败证据 |
| 请求级 system/options/history/Advisor | `POST /api/examples/text/configured`；NativeAgentService | 原生 RequestSpec 配置；模型请求使用 0.1 温度、256 token 上限及显式历史 |
| Client 默认配置及业务覆盖 | `custom-client`；DemoClientConfiguration | Builder defaultSystem/defaultOptions；请求级配置仍按原生语义覆盖 |
| 原生会话记忆 | `/api/examples/text/configured` | 显式提供 conversationId 和 memoryConversationId；更换关联 ID 仍可共享记忆，更换记忆 ID 则隔离；仅此入口安装记忆 Advisor |
| 默认回答策略 | 默认 profile + `/api/agent` | 无成功工具或检索来源仍返回正文，标记 NO_SOURCE |
| 严格证据策略 | `strict-evidence` + `/api/agent` 或 `/stream` | 无成功证据时 BLOCKED，流式不发送无证据正文 |
| 自定义结果与流式策略 | `review-policy` + 文本入口 | 示例统一拦截最终回答且不发送 delta，展示 evaluate/allowStream 组合 |
| 业务主动标记 blocked | `GET /api/examples/governance/blocked` | 返回业务自定义 value；agent.execution outcome=blocked |
| 失败快照与 HTTP 错误处理 | `GET /api/examples/governance/failure` | 工具先成功，后续执行失败；500 ProblemDetail 含相同 ID 和成功证据 |
| 同步执行总期限 | `short-timeouts` + `GET /api/examples/governance/delay` | 约 1.5 秒超时；默认 3m 期限下约 5 秒完成 |
| 流式空闲超时 | `short-timeouts` + `GET /api/examples/governance/idle` | 首个 tick 后约 500ms 输出 error，outcome=timed_out |
| 流式总时长 | `short-timeouts` + `GET /api/examples/governance/ticks` | 每 100ms 输出，约 1.5 秒超时，持续信号不刷新总期限 |
| Runtime 定义查询独立超时 | AgentTimeoutPolicyTest | 本地替身验证同步/流式查询受 registry-lookup-timeout 限制，查询失败不启动模型，不受流空闲期限干扰 |
| 订阅取消 | `/api/examples/governance/ticks` 或文本 SSE | 提前断开连接，观察 outcome=cancelled，不生成成功结果 |
| 文本输入及输出长度 | `short-limits` + 文本入口 | 输入超过 20 为 400；模型输出超过 40 code unit 则执行失败，原生响应入口不受此限制 |
| 原生工具异常传播 / 恢复 | 默认 / `tool-recovery` + 原生工具入口 | 默认 true 终止；false 时 Spring AI 可继续生成，工具失败与整体状态独立 |
| 生命周期、工具选择和工具调用日志 | 所有增强入口 | executionId 串联；toolCallId 区分每次工具调用，不记录业务正文 |
| 原生观测与框架指标 | `/actuator/metrics` | agent.execution、gen_ai.client.operation、spring.ai.tool；工具与模型指标取决于实际调用 |

Spring AI 原生多模态、特定模型 options、手动工具循环等仍直接在执行函数中编写；框架不维护逐项适配 API。常用接入路径提供 HTTP 示例；独立查询超时、预算耗尽、重复订阅等边界通过自动化测试演示。

### 可选 profile

| profile | 配置 |
| --- | --- |
| 无 | 框架默认 Client 和回答策略；demo resolver 显式绑定两个样例 provider，并配置业务模型和工具异常传播 |
| `runtime-examples` | 显式注册 customer/assistant/coordinator，开放文本、SSE、原生同步/流、生命周期与子 Agent 委派示例 |
| `mcp-example` | 配置 SAMPLE_MCP_BASE_URL、SAMPLE_MCP_TOKEN、MCP_SUBJECT_ID、MCP_TOKEN_EXPIRES_AT；loopback 单操作者入口，每次执行连接可信 MCP，默认不启用 |
| `strict-evidence` | StrictEvidencePolicy 与工具事实查询 system prompt |
| `review-policy` | 业务自定义最终审核及流式过滤示例 |
| `grouped-tools` | 按 toolGroup 选择 local/remote 组 |
| `custom-routing` | `grouped-tools` 的兼容别名，共用显式上下文选择 |
| `custom-client` | 声明业务 ChatClient Bean，默认 Client 自动退让 |
| `short-timeouts` | 同步/流式总期限 1500ms、流式空闲 500ms、定义查询 1s |
| `short-limits` | 文本输入 20、输出 40 code unit |
| `tool-recovery` | Spring AI throw-exception-on-error=false |

`strict-evidence` 与 `review-policy` 分别提供一个策略，二选一；`grouped-tools` 与 `custom-routing` 共享同一个 resolver，可以同时启用。其余可组合。`short-timeouts` 用于确定性的治理入口；模型冷启动通常超过这些时间，不适合日常聊天。

### 请求与错误边界

普通问题请求：

```json
{"message":"查询客户 C1001"}
```

默认 `/api/agent` 和 `/api/agent/stream` 不接收工具上下文。专用工具分组示例中的 `toolGroup` 仅用于场景选择，不是身份、租户或授权。生产入口应在服务端根据可信认证主体和业务 ACL 构造所需上下文。

配置及会话请求：

```json
{
  "message": "继续解释",
  "conversationId": "demo-a",
  "memoryConversationId": "memory-a",
  "history": [{"user": "我关注交付", "assistant": "已了解"}]
}
```

记忆仅保存在进程内。此入口要求两个 ID 显式提供；conversationId 只关联执行，memoryConversationId 决定记忆分区，可根据业务需要使用同一值。示例未接认证，ID 的归属和可信历史由实际业务实现；普通文本/原生入口不会自动共享记忆，避免默认会话串线。

同步执行失败统一为 HTTP 500，ProblemDetail 带 executionId 和已有 evidence。参数校验为 HTTP 400。默认文本和治理 SSE 将异常转换为 `error` 事件，自定义文本 SSE 使用业务协议的 `problem` 事件；两者都不会在失败后追加成功完成事件。原生响应流保留原生 onError，HTTP 头已发送后可能以连接结束交付，不承诺附加 JSON 错误事件。协议和生命周期说明统一见 [SSE 模块文档](/docs/architecture/modules/web/)。

默认 Controller 只需 `return sse.adapt(agent.answerStream(...));`。文本核心返回 Start/Delta/Complete 三种事件，业务通过类型匹配消费；SSE 的默认事件名和 payload 由 Web 模块提供。自定义示例只实现 AgentSseEventMapper 并传给适配器，既可改变事件名和 DTO，也可定制错误公开字段，无需复制流处理代码。

包按职责区分：`quick.start.boot.agentplatform.web` 保留通用适配器和映射接口，默认 payload、mapper、事件名及文案位于 `quick.start.boot.agentplatform.web.defaultprotocol`。`AgentChatController` 使用默认 payload；`DemoSseEventMapper`、`DemoSseEventNames` 和 `DemoSseMessages` 继续由 demo 业务包维护，自定义接口通过通用 mapper 接口接入。

`agent.sse.heartbeat-interval` 默认 `2s`，设为 `0s` 禁用。每次订阅只订阅一次上游，完成、失败和客户端取消均停止心跳，慢消费者可丢弃多余心跳。心跳不会刷新执行器的空闲超时，也不会改变其 failed/timed_out/cancelled 终态。配置和原理见 [SSE 模块文档](/docs/architecture/modules/web/)。

AgentRequest 聊天入口由 ManagedToolsAdvisor 将最终工具限制为 resolver 选中集合；通用 executor 示例只为本次 wrap/selectTools 的工具记录平台证据及日志。toolCallId 仅属于日志，不写入业务 ToolContext，也不等于模型工具调用 ID。

超时/取消会终止本次治理边界，但不保证回滚或停止下游操作；晚完成的工具仍可能写出 end 日志。每次订阅有独立执行 ID。模型、工具结果和证据未自动持久化，外部日志存储和分布式追踪由部署设施接入。

### 验证

```powershell
mvn verify
```

AgentFlowTest 用本地 Ollama 协议替身验证原生响应、entity、stream、两种工具包装、工具循环、独立记忆 ID、默认和自定义 SSE，以及 Runtime 原生流、父子完整工具循环、同步/流式生命周期与失败清理；DemoProfilesTest 验证默认装配、显式分组、兼容 profile、Client 和策略；DemoGovernanceTest 验证实际 HTTP 错误、超时和断连取消；DemoRecoveryAndLimitsTest 验证工具失败后原生恢复、文本长度限制以及原生入口不受文本长度影响。Web 模块以虚拟时间验证心跳清理、取消、背压、映射失败和单次订阅。其他核心测试覆盖证据、重复订阅、并发工具日志配对和原生观测传播，无需真实模型在线。

AgentBindingTest 使用 factory 创建两个独立 Agent，验证 Client 的 system/options、工具、ToolContext、证据与策略隔离，并覆盖无工具 Agent。AgentLifecycleTest 验证无需数据库或记忆的结构化结果、原生空流、每次订阅独立实例、部分启动失败清理、结果提交失败、二次异常保留、取消与超时。应用生命周期是可选扩展，具体接口和失败边界见 [Spring AI 模块文档](/docs/architecture/modules/spring-ai/#%E5%8F%AF%E9%80%89%E7%9A%84%E8%AF%B7%E6%B1%82%E7%BA%A7%E7%94%9F%E5%91%BD%E5%91%A8%E6%9C%9F)。

RAG 演示需要可用的 embedding 模型，可用 Spring 配置项 `spring.ai.ollama.embedding.model` 指定本机已安装的模型。索引延迟到首次 RAG 请求创建，embedding 失败会显式失败，不退回关键词匹配。该内存示例不承担持久化、多租户 ACL 或真实模型质量保证；持久化接入见 [场景 05](/docs/scenarios/05-rag-knowledge-qa/)。


## 继续阅读

- [快速开始](/docs/start/quickstart/)
- [场景总目录](/docs/reference/scenario-matrix/)
