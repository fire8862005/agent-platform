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
| 需要 STDIO、特殊 TLS 或非 Bearer 认证，仍使用同步 Client | 提供 `McpClientFactory` Bean，复用同一个客户端模块的发现、治理和回收 | 沿用原协议与授权规则 |
| 需要 Async Client 或独立的原生 Provider 装配 | 直接配置官方 SDK/Provider，再接 `AgentDefinition.tools(...)` 或 resolver | 沿用原协议与授权规则 |

原生 Provider 入口仍可复用执行期限、工具预算、证据和流式交付；连接身份与资源所有权由应用显式管理，可复用 `AgentRequestPreparer`、`AgentPreparationContext.register(...)`。不要求所有原生 API 都经过平台二次封装。

## Agent 侧固定四步

引入客户端模块，不需要依赖服务端适配模块：

```xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-mcp-client</artifactId>
  <version>0.1.0-SNAPSHOT</version>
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

托管调用失败另记 `agent.mcp.tool.failed`，用同一个 `executionId` 关联 `connection / tool / reason` 及可用的安全异常分类。远端 `isError=true` 记为 `REMOTE_ERROR`，调用或参数错误为 `CLIENT_ERROR`，结果序列化错误为 `RESULT_ERROR`；原始正文和异常链不进入此日志或对外异常，失败 evidence 保持原语义。当前 Spring AI 官方回调会预先输出错误正文，因此托管入口只在工具调用这一处使用 SDK 错误边界，保留官方发现、Schema 和成功 `content` JSON 语义。没有全局禁用官方日志，也没有扩展为全部 API 的装饰层。直接装配原生 Provider、自定义组件、SDK 底层 wire 日志及成功结果需应用自己的策略。

默认服务端 HTTP broker 的委托日志为 `agent.mcp.delegation.start/end`，结束记录阶段、结果、耗时和安全失败分类，区分 HTTP 拒绝、超时/网络/TLS、身份错配、过期凭据及无效响应/请求头。对外通用错误附随机 `delegationId`，可搜索服务端日志；日志不记录主体、凭据、目标地址或响应内容。此编号与 Agent `executionId` 独立，不表示已实现跨服务 trace，也不会通过不可信 `_meta` 建立身份关联。自定义 `BusinessCredentialResolver` 负责自己的安全诊断。

## 准备阶段的性能排查

用同一个 `executionId` 检索 `agent.mcp.stage.start`、`agent.mcp.stage.end`、`agent.mcp.connection.failed`、`agent.tool.start/end` 和 `agent.execution.end`。`stage.end` 包含 `connection / stage / outcome / durationMs / durationNs`，成功和失败都有计时；`agent.mcp.tools.discovered` 记录允许暴露的 `toolCount`。

| 阶段 | 含义 |
| --- | --- |
| `CREATE` | 调用工厂、取得本次独占 Client，并登记关闭所有权 |
| `CREDENTIAL` | 默认工厂解析与检查短期 Bearer 凭据，是 `CREATE` 的子阶段 |
| `INITIALIZE` | 原生协议初始化与网络握手 |
| `DISCOVER` | 官方 Provider 发现工具、应用工具和元数据白名单 |

默认链路中 `CREATE` 已包含 `CREDENTIAL`，不要将两者相加；创建本身的开销可结合父子耗时判断。自定义工厂内部的特殊认证由业务实现观测，公共层仍记录整个 `CREATE`。耗时用单调时钟，纳秒字段便于保留不足 1ms 的动作。

例如工具调用只有 20ms，而 `INITIALIZE` 反复为 800ms，可定位重复握手成本；`CREDENTIAL` 很慢则先检查凭据服务。只有 start 而没有 end 时，说明该阶段尚未返回，应结合平台的超时/取消终止记录判断。外部实现忽略中断时无法保证及时结束计时；本轮不引入连接池、凭据缓存或重试。新增日志不输出身份、凭据、地址或请求正文。

## 以工厂扩展特殊接入

扩展点是一个 Spring `McpClientFactory` Bean：

```java
McpSyncClient create(String connection, ExecutionMetadata caller, AgentPreparationContext context);
```

在 Bean 的 lambda 或实现类中直接使用官方 SDK 创建 transport 和 `McpClient.sync(transport)`，按 `caller` 获取企业认证材料，并用 `context.remaining()` 限制等待。返回未初始化的 Client，不调用 `initialize()`。可运行的工厂装配示例见 [工厂接入测试](../agent-platform-mcp-client/src/test/java/quick/start/boot/agentplatform/mcp/client/McpClientFactoryTest.java)，其中自定义请求头只用于协议测试，不构成生产身份校验。

注册自定义 Bean 后，默认工厂退让，不再要求 `McpTokenResolver` 或 HTTP `base-url`；公共层继续要求合法连接名、正超时、非空工具白名单并严格绑定已知字段。特殊传输、认证、地址、命令、证书和凭据的校验由自定义工厂负责，专属参数使用应用自己的 `@ConfigurationProperties`，不要塞入公共配置前缀。建议把公共 `transport / authentication` 写为实际采用的方式；这些字段不会自动实现新协议，自定义工厂需校验自己的支持范围。

工厂合约：

- 每次调用创建独占 Client；不得返回全局单例、缓存的已初始化 Client 或跨用户会话。公共层拒绝 null 和已初始化的返回值，已移交的 Client 仍会关闭。
- 返回后公共层立即登记资源，再初始化、发现并交给平台治理；完成、异常、取消或期限均关闭。取消后才返回的 Client 也会被关闭，不继续初始化。
- 若创建过程中已分配资源但尚未返回就失败，工厂自行释放，或立即用 `context.register(...)` 登记。公共层无法回收从未取得或登记的资源。
- 所有网络等待都需遵守剩余期限与中断；必要时用 `context.onTermination(...)` 取消创建中的原生 I/O。不要在普通 ToolContext 或 `_meta` 中传认证凭据，不以用户输入选择任意进程命令或目标地址。

多个连接仍通过同一个工厂的 `connection` 参数选择。若部分连接沿用默认方式，可对这部分连接构造 `DefaultMcpClientFactory` 并委托它，其构造参数只包含要使用默认方式的连接；无需再引入注册中心。已有 `McpAgentTools(properties, McpTokenResolver)` 和六参数 `Connection` 构造保留，现有默认接入代码可继续使用。

这个扩展只负责原生同步 Client 的创建，不装饰全部 SDK API，也不提供内置 OAuth/STDIO/Async 配置驱动。业务系统仍决定用户权限；自定义认证的真实性、受众与租户绑定需由业务接入实现验证。

## 普通 HTTP 服务的适配规范

业务服务保持原有框架和依赖，独立适配应用完成：

1. 显式导入 `McpAdapterConfiguration`，固定业务资源标识与出站地址。
2. 本机使用私有短期委托文件；生产校验企业 JWT 的签名、issuer、audience、有效期、主体和 `mcp.invoke` scope，再由受信 broker 按主体取得业务凭据。完整配置和 broker 契约见 [适配模块说明](../agent-platform-mcp-adapter/README.md)。
3. 工具按 `OrderTools`、`UserTools` 等业务域划分，用 `@Tool` 和官方 `MethodToolCallbackProvider` 发布。共享业务 API Client，统一认证、超时、响应信封与错误脱敏。Client 使用 `BusinessCredentials.from(toolContext)`，不保存全局用户 token。
4. 多 URI 组合保持一个明确的业务操作，固定输入输出，显式处理总预算和部分失败。不要把任意 URI、HTTP method 或凭据暴露给模型；不默认重试写操作。

框架不生成“全部接口自动变工具”的万能网关，也不复制角色表或定义新的用户权限体系。

原业务服务采用 Sa-Token/Shiro 不影响 HTTP 接入。如果 MCP 适配服务自身要复用这些认证入口，使用 `mode: custom` 与 `McpRequestAuthenticator` Bean：每个 HTTP 请求由业务完成认证和 MCP 调用授权，再返回捕获可信身份快照的延迟凭据解析函数。工具仍使用 `BusinessCredentials.from(context)`；不必把原生身份包装为 Spring `Authentication`。详细合约、Spring Boot 默认安全自动配置的处理和示例见 [适配模块自定义认证说明](../agent-platform-mcp-adapter/README.md#使用-sa-tokenshiro-或已有认证入口)。

自定义入口替换本模块整组默认认证与委托装配；原 `BusinessCredentialResolver(Authentication)` 继续服务 Spring Security 路径。没有增加统一用户/角色模型，也不自动实现各认证框架的登录。业务负责认证、固定资源及租户授权、凭据服务与安全诊断；不要在延迟解析函数中重新读取认证 ThreadLocal。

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
