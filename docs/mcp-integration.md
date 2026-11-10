# 统一 MCP 接入范式

业务方按“可信连接配置 → 认证用户 → 目标 MCP token → 执行准备 → 原生工具 → 平台治理”接入。框架负责复用技术边界，业务系统继续判定当前用户的接口权限和数据范围。

```mermaid
flowchart LR
    User[已认证用户] --> Agent[Agent 应用]
    Agent -->|McpTokenResolver| IdP[企业身份与凭据服务]
    Agent -->|McpAgentTools.prepare| MCP[Streamable HTTP MCP 服务]
    MCP --> API[原业务 API 与权限系统]
```

## 选择接入方式

| 当前系统 | Agent 侧 | 服务侧 |
| --- | --- | --- |
| 已有 MCP 服务 | 使用 `quick-start-boot-mcp-client` | 保持既有认证、工具 Schema 和业务授权 |
| 普通 HTTP 业务系统 | 同一个客户端模块 | 独立适配应用使用 `quick-start-boot-mcp-adapter`，按业务域发布工具 |
| 需要 STDIO、特殊 TLS、Async Client 或非 Bearer 协议 | 直接配置官方 SDK/Provider，再接 `AgentDefinition.tools(...)` 或 resolver | 沿用原协议与授权规则 |

第三种仍可复用执行期限、工具预算、证据和流式交付；连接身份与资源所有权由应用显式管理，可复用 `AgentRequestPreparer`、`AgentPreparationContext.register(...)`。不要求所有原生 API 都经过平台二次封装。

## Agent 侧固定四步

引入客户端模块，不需要依赖服务端适配模块：

```xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-mcp-client</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

第一步，部署配置指定连接与最大工具集合。公网连接要求 HTTPS；HTTP 仅允许本机 loopback，不跟随重定向。连接名以字母开头，最多 32 位，由字母、数字、`_`、`-` 组成，不含 `__`。`base-url` 只写 origin，路径放 `endpoint`。

```yaml
agent:
  platform:
    mcp:
      client:
        enabled: true
        connections:
          business:
            base-url: https://mcp.example.com
            endpoint: /mcp
            connect-timeout: 5s
            request-timeout: 10s
            tools: [find_order, get_order]
            metadata-keys: [requestRef]
```

`tools` 必填且非空，匹配远端原始工具名；不会自动暴露新发布的工具。向模型提供的名称为 `business__find_order`，远端调用仍使用 `find_order`。不同连接自动分开命名，Schema 和调用使用官方 Provider。远端名称与前缀的总长度还需符合所用模型供应商限制。

第二步，实现一个 `McpTokenResolver` Bean，按 `connection`、`caller.tenantId()`、`caller.subjectId()` 从企业 token exchange、受托凭据服务或既有 SDK 获取**面向目标 MCP audience 的短期凭据**，返回 `new McpAccessToken(accessToken, expiresAt)`。没有授权、获取失败、撤销或到期均失败，不回退匿名或管理员。resolver 必须设置自己的网络超时并遵守中断；每次执行重新调用，不在模块内跨用户缓存。一次执行中的 token 到期后拒绝后续出站请求；应用可在执行前主动刷新，不在可能产生副作用的工具调用中自动刷新重试。

第三步，把本次准备的工具显式绑定到 Agent：

```java
@Bean
AgentDefinition orders(ChatClient.Builder builder, McpAgentTools mcp) {
    return AgentDefinition.builder("orders", builder.build())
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

## 凭据与元数据边界

`metadata-keys` 默认为空；只有显式允许的字符串且长度不超过 512 才进入 MCP `_meta`。不要把 Authorization、访问 token、平台执行对象或整个 ToolContext 加入白名单。`_meta` 仅用于关联信息，不能作为用户身份来源。

客户端 token 用于 MCP 入口认证；业务 token 由服务端委托获得，两者用途、audience 和校验不同。`McpAccessToken.toString()` 脱敏。连接准备失败的 `McpConnectionException` 提供连接名、阶段、安全分类、可用的结构化 HTTP 状态，以及外层和根异常类型；不保留原始 cause、正文、headers 或协议 data。

排查时以交付错误的 `executionId` 搜索 `agent.mcp.connection.failed` 和 `agent.execution.end`。前者字段为 `executionId / connection / stage / category / httpStatus / errorType / rootCauseType`，每个连接准备失败记录一次。分类只读取有类型的异常，cause 遍历最多 16 层并防循环。`CREDENTIAL` 表示未进一步识别的凭据阶段失败，不能据此断言密码错误；`HTTP` 可结合状态码区分拒绝或服务故障。当前 SDK 部分 HTTP 错误只有消息，没有状态字段，此时 `httpStatus=null`，分类可能为 `TRANSPORT` 或 `UNKNOWN`，不会解析消息猜测。业务凭据解析器使用 Spring `RestClient` 时可直接保留其有类型的异常，让模块安全提取状态与原因类型。

平台继续提供 executionId、失败状态和工具 evidence；诊断分类不改变取消、期限、授权或重试策略。服务端须返回脱敏错误与必要业务结果，不要开启会输出 Authorization 或完整敏感正文的协议日志。

## 普通 HTTP 服务的适配规范

业务服务保持原有框架和依赖，独立适配应用完成：

1. 显式导入 `McpAdapterConfiguration`，固定业务资源标识与出站地址。
2. 本机使用私有短期委托文件；生产校验企业 JWT 的签名、issuer、audience、有效期、主体和 `mcp.invoke` scope，再由受信 broker 按主体取得业务凭据。完整配置和 broker 契约见 [适配模块说明](../agent-platform-mcp-adapter/README.md)。
3. 工具按 `OrderTools`、`UserTools` 等业务域划分，用 `@Tool` 和官方 `MethodToolCallbackProvider` 发布。共享业务 API Client，统一认证、超时、响应信封与错误脱敏。Client 使用 `BusinessCredentials.from(toolContext)`，不保存全局用户 token。
4. 多 URI 组合保持一个明确的业务操作，固定输入输出，显式处理总预算和部分失败。不要把任意 URI、HTTP method 或凭据暴露给模型；不默认重试写操作。

框架不生成“全部接口自动变工具”的万能网关，也不复制角色表或定义新的用户权限体系。

## 本机与生产两条链路

本机完整操作见 [RuoYi sample](../samples/ruoyi-mcp-adapter/README.md)。登录脚本向当前终端设置 `SAMPLE_MCP_TOKEN / MCP_SUBJECT_ID / MCP_TENANT_ID / MCP_TOKEN_EXPIRES_AT`，demo 用同一公共模块按次创建连接。`mcp-example` 只监听 loopback，`POST /api/examples/mcp` 和 `/stream` 只接受问题，固定操作者来自服务端配置；它不是多用户登录示范。

生产应用以企业认证入口替换本机固定操作者，以企业 resolver 替换 demo 的环境变量 resolver；客户端模块的配置、准备、发现、治理、回收方式相同。使用托管 Secret、TLS 和独立用户委托，确认 broker 验证服务及用户授权关系、租户映射。企业 IdP 发现、公钥轮换和实际 broker 需环境验收，协议测试不等于生产实网验收。

## 验收口径

- 工具只来自配置白名单，多 MCP 同名工具可区分；原 Schema 和业务参数完整保留。
- 同一 Agent 双用户/双租户并发，身份及响应不串；伪造 `_meta` 和 toolContext 不切换用户。
- 权限拒绝产生失败 evidence；未授权凭据、初始化或发现失败不进入模型，也不回退其他身份。
- 每次执行/订阅重新取凭据；完成、异常、期限和取消关闭连接；部分准备失败回收已打开资源。
- 取消停止本地等待并发起协议清理，不保证撤销远端已开始的副作用。SDK 异步发送 DELETE，凭据过期、网络断开等情况下远端还需自己的会话过期机制。

对应测试为 [客户端模块测试](../agent-platform-mcp-client/src/test/java/quick/start/boot/agentplatform/mcp/client/McpAgentToolsTest.java)、[RuoYi 契约与权限测试](../samples/ruoyi-mcp-adapter/src/test/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiMcpAdapterTest.java) 和真实服务联调测试。模型选择能力需另外连接实际模型评估。
