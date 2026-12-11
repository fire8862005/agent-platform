---
title: "MCP 服务适配"
description: "作为独立业务 MCP 服务的认证与凭据委托边界，把固定业务 API 提供给 Agent。"
weight: 90
---

![MCP 服务适配架构](/images/architecture/mcp-adapter.svg)
{.architecture-light}

![MCP 服务适配架构](/images/architecture/mcp-adapter-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

服务端适配边界先认证 MCP 请求，再绑定请求内委托。业务工具固定 API 与参数，在真正调用时解析业务凭据，凭据不进入模型 Schema。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  R[MCP 入站请求] --> A{认证与资源匹配通过？}
  A -->|否| E[拒绝请求]
  A -->|是| D[绑定请求内 BusinessDelegation]
  D --> T[固定业务工具接收参数]
  T --> C[延迟解析 BusinessCredentials]
  C --> B[可信凭据 broker]
  B --> H[对固定 API 应用凭据]
  H --> Q{业务 ACL 与接口调用成功？}
  Q -->|否| F[受控错误]
  Q -->|是| O[公开字段投影后返回]
~~~

### 调用时序：组件怎样交接

下面展示生产 broker 接线。本机 local 模式用短期委托文件替代 broker，仅适合 loopback 联调；两种模式都不能让模型指定任意目标或请求头。

~~~mermaid
sequenceDiagram
  autonumber
  participant C as MCP 客户端
  participant A as Adapter 认证边界
  participant T as 固定业务工具
  participant B as 凭据 broker
  participant S as 业务 API
  C->>A: MCP Bearer 与 tools/call
  A->>A: 校验主体、resource 与入站请求
  A->>T: 参数 + ToolContext 请求内委托
  T->>B: 按可信主体请求业务凭据
  B-->>T: 当前用户凭据与有效期
  T->>S: 固定 API + 受限参数 + 凭据
  S->>S: 接口权限与数据 ACL
  S-->>T: 业务数据或拒绝
  T-->>C: 公开投影或安全错误
~~~

MCP token 认证的是适配入口，业务凭据用于下游 API，两者用途不同。入站认证成功不代表工具可绕过下游数据权限。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **认证入站 MCP 请求**：校验资源与受信任请求主体，入口为 `McpRequestAuthenticator`。
2. **绑定请求内委托**：保留可信主体与凭据有效期，入口为 `BusinessDelegation`。
3. **按需解析业务凭据**：在工具实际执行时解析并应用，入口为 `BusinessCredentials`。

## 应用需要提供

- issuer、audience、资源标识和可信凭据 broker。
- 固定业务工具、下游授权和超时配置。

## 能力边界

模块独立于 Agent 执行核心；业务系统继续校验接口权限、数据范围与审计规则。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-mcp-adapter`。

| 依赖 | 类型 |
| --- | --- |
| `spring-ai-starter-mcp-server-webmvc` | 外部库或业务样例 |
| `spring-boot-starter-security-oauth2-resource-server` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [McpRequestAuthenticator](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/McpRequestAuthenticator.java) | 认证入站 MCP 请求 |
| [BusinessDelegation](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessDelegation.java) | 绑定请求内委托 |
| [BusinessCredentials](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java) | 按需解析业务凭据 |
| [HttpBusinessCredentialResolver](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/HttpBusinessCredentialResolver.java) | 生产凭据桥接 |
| [LocalDelegationStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/LocalDelegationStore.java) | 本机联调 |

## 接入与配置

这是可选模块，供独立 MCP 服务把普通业务 HTTP API 接给 Agent。不依赖 Agent 核心，不包含 RuoYi 登录、`clientid`、业务 URI、角色表或响应信封；业务系统无需引入 AI 依赖。MCP 协议、Provider 与 JWT 校验复用官方实现。

Agent 侧可使用独立的 [MCP 客户端模块](/docs/architecture/modules/mcp-client/)。两侧依赖、可信用户绑定、按次执行和本机/生产接入的统一口径见 [MCP 接入范式](/docs/architecture/request-lifecycle/#mcp-%E6%8E%A5%E5%85%A5)。

| 位置 | 职责 |
| --- | --- |
| Agent 应用 | 认证终端用户，取得面向 MCP 的用户 token，选择对应 Client/Provider，隔离会话 |
| 本模块 | 默认认证或桥接业务认证，绑定请求内委托，提供凭据有效期与请求头约束 |
| 业务工具/API client | 固定业务操作、参数与输出白名单、组合调用、业务成功语义 |
| 业务系统 | 最终接口权限、数据范围、租户、幂等与审计 |

依赖 `org.dw:quick-start-boot-mcp-adapter`，在适配应用配置类显式添加 `@ImportAutoConfiguration(McpAdapterConfiguration.class)`。模块自身配置需显式导入；依赖中的 Spring Security 仍可能触发 Spring Boot 自身的安全自动配置，自定义认证应用的处理见下节。使用无状态 WebMVC MCP 服务：

```yaml
spring:
  ai:
    mcp:
      server:
        type: SYNC
        protocol: STATELESS
        streamable-http:
          mcp-endpoint: /mcp
agent:
  platform:
    mcp:
      adapter:
        resource: orders-api
        allowed-headers: [Authorization]
```

业务工具从原生 `ToolContext` 获取委托，在固定目标的客户端上逐请求使用：

```java
var credentials = BusinessCredentials.from(context);
var result = ordersClient.get().uri("/orders/{id}", orderId)
    .headers(credentials::applyTo).retrieve().body(Order.class);
```

`ToolContext` 是服务端执行上下文，不进入模型 Schema。平台在其中放入请求内的延迟委托，工具调用 `BusinessCredentials.from(context)` 时才解析业务凭据；不要序列化整个上下文。凭据不进入模型工具参数、返回值、元数据或日志。不要暴露任意 URL/header 工具。业务客户端限制目标、禁用重定向并设置超时；输出字段及业务信封由业务适配代码处理。

### 本机联调

显式配置 `mode: local`、`delegations-file`，HTTP 仅绑定 loopback。文件由可信操作员维护，不能交由终端用户修改。格式：

```json
[
  {
    "tokenHash": "SHA-256 of independently generated MCP token",
    "subject": "authenticated-business-user",
    "resource": "orders-api",
    "headers": {"Authorization": "Bearer business-access-token"},
    "expiresAt": "2030-01-01T00:00:00Z"
  }
]
```

实际有效期应很短；RuoYi 脚本最多 15 分钟。文件放在源码外，收紧 ACL，原子替换更新。每个 HTTP 请求重新读取；未知、撤销、过期、资源错配或损坏记录均拒绝。MCP token 与业务 token 分离。删除记录在下一请求生效，不取消已开始的执行。

可直接运行 [RuoYi 本机样例](/docs/samples/ruoyi-mcp-adapter/)，其登录脚本与工具只是本模块的一种接入。

### 生产接入

配置 `mode: production`，不装配本机文件 introspector，不读取或回退本机委托文件：

```yaml
agent:
  platform:
    mcp:
      adapter:
        mode: production
        issuer: ${MCP_ISSUER}
        audience: ${MCP_AUDIENCE}
        broker-uri: ${MCP_CREDENTIAL_BROKER_URI}
        broker-token: ${MCP_CREDENTIAL_BROKER_TOKEN}
```

1. 企业 IdP 签发面向适配服务 audience 的 JWT，包含 `iss / sub / aud / exp` 和 `scope: mcp.invoke`。默认 decoder 从 HTTPS issuer 做标准发现、获取公钥，校验签名、issuer、audience、时间和主体。缺少 scope 返回 403；无效 token 返回 401。JWT 撤销遵循企业短期 token 策略，不提供逐 token 实时撤销。
2. 每个请求绑定已验证的 Authentication；执行工具时才查询凭据服务。默认实现以独立服务凭据调用固定 HTTPS broker，3 秒连接超时、5 秒读取超时、禁止重定向、不缓存业务凭据。模型和 `_meta` 不能指定主体、资源或凭据目标。
3. broker 根据服务身份、企业用户授权关系提供业务 token，业务系统再次授权。broker 必须限制服务可访问的 resource，验证用户授权、账号关联、租户和 scope；不得按任意 subject 无条件签发管理员凭据。租户关系从可信企业身份及账号映射解析，不能由模型补充。

默认 broker 协议，`broker-uri` 是完整端点：

```http
POST /delegations/resolve
Authorization: Bearer <adapter service credential>
Content-Type: application/json

{"issuer":"https://identity.example","subject":"enterprise-user-id","resource":"orders-api"}
```

成功必须是 HTTP 2xx：

```json
{
  "issuer": "https://identity.example",
  "subject": "enterprise-user-id",
  "resource": "orders-api",
  "headers": {"Authorization": "Bearer delegated-business-token"},
  "expiresAt": "2030-01-01T00:00:00Z"
}
```

三个身份字段必须与请求完全相同。header 必须是配置白名单内的字符串，禁止 Host、Cookie、转发头等字段。缺失、过期、错配、非 2xx、解析失败均成为工具错误，不透出原始响应或凭据，不回退其他用户/服务账号。业务 token 到期/刷新、授权撤回由 broker 与业务身份设施处理；模块不保存用户密码。

默认 HTTP resolver 为每次委托生成随机 `delegationId`，记录 `agent.mcp.delegation.start/end`。结束日志包含 `stage / outcome / durationMs / durationNs`，失败另含 `category / httpStatus / errorType / rootCauseType`；不记录用户、issuer、resource、URL、headers、响应正文或原始异常。阶段为 `IDENTITY / REQUEST / RESPONSE / CREDENTIALS`；`REQUEST` 包含 HTTP 等待和 JSON 解析。

失败分类包括 `HTTP / TIMEOUT / NETWORK / TLS / CANCELLED / IDENTITY / EXPIRED / INVALID_RESPONSE / INVALID_CREDENTIALS`。分类读取有类型的异常，cause 最多遍历 16 层并防循环；HTTP 状态来自结构化字段，不从消息猜测。未识别的错误按当前阶段归类，不将分类作为重试或授权依据。对外仍是无原始 cause 的通用拒绝信息，附 `delegationId` 供定位；此编号独立于 Agent 的 `executionId`，不是跨服务 trace。应用自带 resolver 的诊断由其实现负责。

已有 Vault、OAuth token exchange 或企业凭据 SDK 时，可注册 `BusinessCredentialResolver` Bean 替代默认 HTTP 实现，无需修改本模块或配置 broker。此接口是 Spring Security 默认路径的扩展，参数仍为 `Authentication`；实现须从传入的已认证主体解析固定资源并校验授权/有效期。已有 `JwtDecoder` 也可注册，需保留签名和 `McpAdapterConfiguration.jwtValidator(issuer, audience)` 等效验证。其他认证框架使用下节的请求认证桥接。

部署显式选择 production profile，配置 HTTPS 入口并从 Secret 注入服务凭据；Agent 按用户提供 MCP token。本模块服务受控应用接入，不提供 OAuth 授权服务器、自动登录 UI 或公网 MCP OAuth 发现端点。企业尚无 broker 时，需要实现上述契约或接现有凭据 SDK；仅填写 URL 不能建立业务授权关系。

### 使用 Sa-Token、Shiro 或已有认证入口

原业务服务使用哪种认证框架不影响独立适配部署；RuoYi 本身使用 Sa-Token。仅当 MCP 适配服务要复用已有认证入口时，选择 `mode: custom`，提供一个 `McpRequestAuthenticator` Bean。它不依赖 Spring Security 的认证类型：

```java
Supplier<BusinessCredentials> authenticate(HttpServletRequest request);
```

认证器在每个 MCP HTTP 请求进入协议处理前执行。它必须确认当前用户已认证、未过期/撤销，并有权调用 MCP；未登录/失效返回 401，无调用权限返回 403，由业务原有 Filter/Interceptor 或异常处理完成。仅存在 `Principal` 不等于已授权。可信主体和租户来自已有认证框架，不能从模型、工具参数、`_meta` 或未验证的请求头读取。

装配形态如下，其中 `sessions` 和 `vault` 是应用既有服务，不是本模块新增的 API：

```java
@Bean
McpRequestAuthenticator mcpAuthentication(VerifiedSessions sessions,
        BusinessVault vault, McpAdapterProperties properties) {
    return request -> {
        var caller = sessions.requireMcpCaller(request); // 完成登录及调用授权，取得不可变身份快照
        return () -> vault.resolve(caller, properties.resource(), properties.allowedHeaders());
    };
}
```

返回函数必须绑定本次已验证身份，并返回有效 `BusinessCredentials`；固定资源、账号与租户映射、凭据有效期及允许请求头由业务实现核验。`BusinessCredentials` 构造和 `applyTo` 的既有约束继续生效。不要返回 null、回退管理员，或把请求对象、原始用户 token 写进工具参数。返回函数可能稍后在其他线程执行，应捕获可信身份快照，不要在函数内调用 `StpUtil`、Shiro `SecurityUtils` 等依赖线程上下文的 API。

配置：

```yaml
agent:
  platform:
    mcp:
      adapter:
        mode: custom
        resource: orders-api
        allowed-headers: [Authorization]
```

自定义认证器存在时，本模块的整组 Spring Security 默认实现退让，不创建默认安全链、JWT decoder、本机文件库或默认 broker resolver。`custom` 不要求伪造 issuer/audience/broker 或本机文件；缺少认证器时启动失败。原 `local / production` 仍保留原校验及默认行为，原有 `BusinessCredentialResolver` 无需迁移。不要同时用两套配置声明 MCP 入口的认证所有权。

模块目前仍包含 Spring Security 默认路径的依赖；本次没有拆分更多 Maven 制品。**模块退让不等于关闭 Spring Boot 自己的安全自动配置。** 完全由 Sa-Token/Shiro 接管的应用，应按自己的启动配置排除 Boot 的 `SecurityAutoConfiguration`、`SecurityFilterAutoConfiguration`、`UserDetailsServiceAutoConfiguration` 和 `OAuth2ResourceServerAutoConfiguration`，避免额外出现 Basic 登录或 OAuth2 安全链；不要为此创建 `permitAll` 的假安全链。已使用 Spring Security 自定义安全链的应用保留自己的链即可。可运行的排除配置和 Servlet 原生认证桥接见 [自定义认证集成测试](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-adapter/src/test/java/quick/start/boot/agentplatform/mcp/McpCustomAuthenticationTest.java)。

工具代码继续使用 `BusinessCredentials.from(context)`，无需认识认证框架。自定义认证器和凭据服务负责自己的安全诊断、网络预算及授权策略；默认 HTTP resolver 的诊断不会自动包住业务实现。本入口不自动实现 Sa-Token/Shiro 登录，不建立新的角色表或会话缓存。

### 验证范围

生产测试使用真实 RSA 签名 JWT、HTTP MCP Server/Client、生产校验器和凭据 HTTP 协议替身，验证非 RuoYi 的 orders 工具、伪造元数据、双用户并发与失败拒绝。企业 IdP 发现、公钥轮换、真实 broker 和部署 TLS 仍需环境验收；协议测试不冒充企业实网验收。

自定义认证测试使用 Servlet Filter 与普通 `Principal`，验证不创建默认安全组件、按请求认证、延迟取凭据、伪造元数据无效、双用户并发及撤销/权限拒绝。它证明中立 SPI 和 HTTP 调用链可用；未将协议替身称为已验证全部 Sa-Token/Shiro 版本。


## 继续阅读

- [MCP 客户端与适配](/docs/scenarios/09-mcp-client-and-adapter/)
- [MDS MCP 部署](/docs/reference/mds-mcp-deployment/)
