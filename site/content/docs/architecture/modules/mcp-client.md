---
title: "MCP 客户端"
description: "在每次 Agent 执行中建立隔离的 MCP 连接，发现并筛选工具，结束后回收资源。"
weight: 80
---

![MCP 客户端架构](/images/architecture/mcp-client.svg)
{.architecture-light}

![MCP 客户端架构](/images/architecture/mcp-client-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

MCP 连接在每次执行的 prepare 阶段创建。连接名与目标由可信应用选择，凭据来自当前用户；发现工具后执行白名单筛选，结束时回收本轮资源。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  P[prepare：可信连接名] --> C[创建本轮独立 Client]
  C --> T[默认工厂解析当前用户 token]
  T --> I[initialize 握手]
  I --> D[发现工具与 Schema]
  D --> W[白名单筛选、命名和元数据约束]
  W --> M[包装为受管工具供本轮使用]
  M --> F[执行结束、失败或取消]
  F --> X[关闭本轮 Client]
  C -->|部分准备失败| X
  I -->|失败| X
  D -->|失败| X
~~~

### 调用时序：组件怎样交接

图示默认 Bearer / Streamable HTTP 工厂。工具调用经 ManagedMcpToolCallback 和本轮 Client；Client 在 AgentPreparationContext 注册，由执行器正常完成或 abort 时统一回收，McpAgentTools 不单独接收结束回调。

~~~mermaid
sequenceDiagram
  autonumber
  participant E as AgentRequestExecutor
  participant P as McpAgentTools
  participant F as ClientFactory / TokenResolver
  participant C as 本轮 MCP Client
  participant S as MCP 服务
  participant R as AgentPreparationContext
  participant T as ManagedMcpToolCallback
  E->>P: prepare(connectionName)
  P->>F: 创建 Client 并按默认工厂解析当前用户 token
  F-->>P: 独立 Client
  P->>R: register(Client::close)
  P->>C: initialize
  C->>S: initialize / tools/list
  S-->>C: 工具定义与 Schema
  C-->>P: 发现结果
  P-->>E: 白名单筛选后的 ManagedMcpToolCallback
  opt 模型选择工具
    E->>T: callback（含本轮 ToolContext）
    T->>C: 转换并发送本轮可信元数据
    C->>S: tools/call
    S-->>C: 内容或受控错误
    C-->>T: 调用结果
    T-->>E: 受管工具结果与证据
  end
  alt 正常完成
    E->>R: completeResources()
  else 准备失败、执行失败或取消
    E->>R: abort(...)
  end
  R->>C: close 本轮 Client
  C->>S: SDK 关闭会话
~~~

客户端筛选不替代服务端授权。关闭请求不撤销已经发生的远端副作用，业务操作也不会因连接失败而自动重试。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **解析本次用户凭据**：按连接与可信调用身份取短期 token，入口为 `McpTokenResolver`。
2. **连接并发现工具**：使用受信任目标和官方 Provider，入口为 `McpAgentTools`。
3. **包装为受管工具**：限定工具名、元数据与错误边界，入口为 `ManagedMcpToolCallback`。

## 应用需要提供

- 可信服务地址、连接配置和工具白名单。
- 当前用户短期 MCP token 解析及等待上限。

## 能力边界

客户端筛选不替代服务端授权；凭据和连接按执行隔离，不使用跨用户 Client 缓存。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-agent-mcp-client`。

| 依赖 | 类型 |
| --- | --- |
| [quick-start-boot-spring-ai](/docs/architecture/modules/spring-ai/) | 平台模块 |
| `spring-ai-mcp` | 外部库或业务样例 |
| `spring-web` | 外部库或业务样例 |
| `spring-boot-configuration-processor` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [McpTokenResolver](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpTokenResolver.java) | 解析本次用户凭据 |
| [McpAgentTools](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpAgentTools.java) | 连接并发现工具 |
| [ManagedMcpToolCallback](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/ManagedMcpToolCallback.java) | 包装为受管工具 |
| [McpClientFactory](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpClientFactory.java) | 连接工厂 |
| [McpAccessToken](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpAccessToken.java) | 凭据与元数据 |

## 接入与配置

可选制品 `org.dw:quick-start-boot-agent-mcp-client`，包名 `quick.start.boot.agentplatform.mcp.client`。统一连接配置、每次执行的身份凭据、工具范围、元数据和资源生命周期；默认接入 Streamable HTTP/Bearer，也可用工厂扩展原生同步 Client 的创建。底层仍使用官方 MCP Java SDK 与 Spring AI `SyncMcpToolCallbackProvider`。

整体链路和信任边界见 [架构文档](/docs/architecture/request-lifecycle/#mcp-%E6%8E%A5%E5%85%A5)。普通 HTTP 业务系统的服务端边界见 [MCP 适配模块](/docs/architecture/modules/mcp-adapter/)。两个模块可分别使用，客户端不依赖适配模块或 RuoYi。

### 配置与装配

引入客户端模块，不需要依赖服务端适配模块：

```xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-agent-mcp-client</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
```

第一步，部署配置指定连接与最大工具集合。默认工厂要求公网连接使用 HTTPS，HTTP 仅允许本机 loopback，不跟随重定向。连接名以字母开头，最多 32 位，由字母、数字、`_`、`-` 组成，不含 `__`。默认 HTTP 接入的 `base-url` 只写 origin，路径放 `endpoint`。

```yaml
agent:
  platform:
    mcp:
      client:
        enabled: true
        connections:
          business:
            transport: streamable-http
            authentication: bearer
            base-url: https://mcp.example.com
            endpoint: /mcp
            connect-timeout: 5s
            request-timeout: 10s
            tools: [find_order, get_order]
            metadata-keys: [requestRef]
```

`tools` 必填且非空，匹配远端原始工具名；不会自动暴露新发布的工具。向模型提供的名称为 `business__find_order`，远端调用仍使用 `find_order`。不同连接自动分开命名，Schema 和发现复用官方 Provider，托管调用通过原生 SDK 并收敛错误。远端名称与前缀的总长度还需符合所用模型供应商限制。

`transport / authentication` 可省略，默认分别为 `streamable-http / bearer`。默认工厂不支持其他值时启动失败，错误说明支持范围和 `McpClientFactory` 扩展入口；未知字段（包括拼写错误）也会启动失败，不会静默回退默认方式。

第二步，实现一个 `McpTokenResolver` Bean，按 `connection`、`caller.tenantId()`、`caller.subjectId()` 从企业 token exchange、受托凭据服务或既有 SDK 获取**面向目标 MCP audience 的短期凭据**，返回 `new McpAccessToken(accessToken, expiresAt)`。没有授权、获取失败、撤销或到期均失败，不回退匿名或管理员。resolver 必须设置自己的网络超时并遵守中断；每次执行重新调用，不在模块内跨用户缓存。一次执行中的 token 到期后拒绝后续出站请求；应用可在执行前主动刷新，不在可能产生副作用的工具调用中自动刷新重试。

第三步，把本次准备的工具显式绑定到 Agent：

```java
@Bean
AgentClient orders(AgentClientFactory factory, ChatClient.Builder builder, McpAgentTools mcp) {
    return factory.builder("orders", builder)
        .toolResolver(mcp::resolve)
        .build();
}
```

`McpAgentTools` 不注册为全局 `AgentToolResolver`，不会替换其他 Agent 的默认工具。若需叠加业务工具筛选或组合本地工具，在这个 resolver 中组合 `mcp.resolve(input)`；业务最终授权仍在 MCP 服务和业务 API 执行。

第四步，认证入口取得可信主体后构建请求；身份不从模型参数、请求正文或普通 `toolContext` 读取：

```java
// authenticatedSubject / authenticatedTenant 来自服务端已验证的登录上下文。
var request = AgentRequest.builder(question)
    .agentId("orders")
    .subjectId(authenticatedSubject)
    .tenantId(authenticatedTenant)
    .prepare(mcp.prepare("business"))
    .toolContext(Map.of("requestRef", traceReference))
    .build();
var answer = runtime.answer(request);
// 同一 request 也可使用 runtime.answerStream(request)。
```

`ExecutionMetadata` 是执行关联信息，设置 `subjectId` 本身不等于完成认证。多租户应用必须同时验证主体所属租户，并在 resolver 中绑定目标 audience 与委托关系。异步准备阶段可能运行在其他线程，resolver 应使用传入的可信 metadata 或应用显式捕获的认证材料，不依赖未传播的 ThreadLocal。

准备器是每次执行/订阅调用，连接不会在启动时创建；同一个请求对象重复执行或重复订阅也不会复用前次凭据和会话。缺少准备阶段会明确失败。多个连接使用 `mcp.prepare("business", "knowledge")`；任何一个连接失败都终止本次准备，并关闭此前已打开的连接。若已有自定义准备器，应在**同一个**准备器内组合工作并保留 MCP 返回的 `toolContext`，不要连续调用 builder 的 `.prepare(...)` 误以为自动叠加。

### 连接与诊断

| 入口 | 职责 |
| --- | --- |
| `agent.platform.mcp.client` | 可信连接地址、超时、工具和元数据白名单，`enabled=true` 显式启用 |
| `McpTokenResolver` | 按连接名及可信执行主体获取短期 MCP token，业务应用实现 |
| `McpAccessToken` | Bearer 格式与到期校验，诊断脱敏 |
| `McpClientFactory` | Spring Bean 扩展入口，按连接和可信主体创建本次执行独占、未初始化的原生 `McpSyncClient` |
| `DefaultMcpClientFactory` | 默认 Streamable HTTP/Bearer 实现；启动时校验支持范围和地址安全 |
| `McpAgentTools.prepare("business")` | 每次执行或订阅创建独立连接、初始化、发现工具、登记关闭所有权 |
| `McpAgentTools.resolve` | 将本次准备的工具交给平台治理，托管调用错误在 SDK 调用边界收敛，显式绑定 Agent |
| `McpConnectionException` | 连接名、阶段、安全失败分类、可用的结构化 HTTP 状态、外层及根异常类型，不包含原响应或 token |

每次执行独立连接，正常结束、异常、超时或取消时调用 SDK 关闭，不共享跨用户会话、不缓存 token、不自动重试业务操作。SDK 异步发出会话 DELETE；远端副作用和会话过期策略由服务端负责。高频服务可评估原生 SDK 的主体隔离池，但需自己承担凭据轮换和回收责任，不把固定凭据 Client 当成多用户默认入口。

`transport` 默认 `streamable-http`，`authentication` 默认 `bearer`。默认工厂对其他值在启动时明确报错，并提示提供 `McpClientFactory` Bean；未知配置字段也会绑定失败，避免把拼写错误当成默认配置继续运行。自定义工厂不强制提供 HTTP URL 或 `McpTokenResolver`，认证、传输与其专属配置由工厂负责；工具白名单、命名、元数据边界、初始化、发现和回收继续由公共层执行。此入口只接受同步 Client，不是全套协议实现或 Async Client 适配器。

每阶段记录 `agent.mcp.stage.start/end`，包含 `executionId / connection / stage`；结束记录还包含 `outcome / durationMs / durationNs`。阶段为 `CREATE / CREDENTIAL / INITIALIZE / DISCOVER`；默认工厂在 `CREATE` 内执行 `CREDENTIAL`，两者耗时重叠，不能相加。自定义工厂只有公共的创建、初始化、发现阶段，不虚构凭据子阶段。成功发现另记 `agent.mcp.tools.discovered` 的白名单内 `toolCount`。用执行标识关联平台终止和工具调用日志，可区分慢在取凭据、建连握手、发现还是实际业务工具调用。

开始后尚未出现结束的阶段可定位正在等待的准备动作；若外部实现一直忽略中断并不返回，只有开始日志和平台期限/取消结果，不保证立即出现结束日志。耗时使用单调时钟，日志不包含 token、用户、租户、地址、参数或原始异常内容。`CREATE` 计时包含工厂调用及移交资源的本地检查，不包含后续 `INITIALIZE`。

准备失败记录 `agent.mcp.connection.failed`，携带与平台终止日志相同的 `executionId`、`connection / stage / category / httpStatus / errorType / rootCauseType`。分类为 `CREDENTIAL / HTTP / TIMEOUT / NETWORK / TLS / CANCELLED / PROTOCOL / TRANSPORT / UNKNOWN`，以有类型的 cause 为依据，最多遍历 16 层并防循环。无法识别的凭据阶段失败归为 `CREDENTIAL`，其他阶段为 `UNKNOWN`；分类仅用于排查，不改变执行结果或触发重试。

`httpStatus` 只从 Spring `RestClientResponseException` 的状态字段提取，客户端模块显式依赖 `spring-web` 以支持常用凭据 HTTP Client 的异常；不启用 Web 服务。当前 MCP SDK 部分 HTTP 拒绝仅提供异常消息，此时状态保持 `null`，不把消息中的“401/403”等文字当成可信字段。不会保留原始 cause、正文、headers 或协议错误 data；`rootCauseType` 在超深链中表示有界遍历到的最后一个类型。

测试使用真实 HTTP JSON-RPC 服务替身和平台执行器，运行 `mvn -pl agent-platform-mcp-client -am test`。包含用户/租户并发隔离、重复订阅、证据、取消、期限、部分准备失败、元数据和装配边界。

托管工具调用继续使用官方 Provider 的发现结果、工具名、Schema 和 metadata 定义；实际调用由局部错误边界使用原生 SDK `callTool` 执行。原因是当前 Spring AI 官方回调会在抛出异常前记录远端错误正文或原始异常，外层 catch 无法收回已经写出的日志。此边界只接管工具调用，不装饰全部 SDK API，也不修改全局日志级别。

失败记录 `agent.mcp.tool.failed`，包含 `executionId / connection / tool / reason / category / httpStatus / errorType / rootCauseType`。`reason` 为 `REMOTE_ERROR`（远端 `isError=true`，不读取正文）、`CLIENT_ERROR`（参数解析、调用失败或缺失结果）、`RESULT_ERROR`（成功结果序列化失败）。有原始异常时复用连接错误的安全分类；远端业务错误没有这些结构化原因，相关字段为 null。对外异常只含执行、连接、工具与原因，不保留原始异常链；平台仍记录失败 evidence。成功仍返回官方回调语义的 `content` JSON，不新增结果格式。

该边界仅适用于 `McpAgentTools` 托管入口；直接使用原生 Provider 不自动获得此错误收敛。SDK transport、HTTP wire、业务自定义工厂及成功业务结果中的敏感内容不在这个错误边界的治理范围，需使用对应组件的日志和输出策略。


## 继续阅读

- [MCP 客户端与适配](/docs/scenarios/09-mcp-client-and-adapter/)
- [本地与 HTTP 工具](/docs/scenarios/03-local-and-http-tools/)
