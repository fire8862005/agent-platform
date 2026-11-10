# 通用业务 MCP 适配边界

这是可选模块，供独立 MCP 服务把普通业务 HTTP API 接给 Agent。不依赖 Agent 核心，不包含 RuoYi 登录、`clientid`、业务 URI、角色表或响应信封；业务系统无需引入 AI 依赖。MCP 协议、Provider 与 JWT 校验复用官方实现。

Agent 侧可使用独立的 [MCP 客户端模块](../agent-platform-mcp-client/README.md)。两侧依赖、可信用户绑定、按次执行和本机/生产接入的统一口径见 [MCP 接入范式](../docs/mcp-integration.md)。

| 位置 | 职责 |
| --- | --- |
| Agent 应用 | 认证终端用户，取得面向 MCP 的用户 token，选择对应 Client/Provider，隔离会话 |
| 本模块 | 认证 MCP 请求，绑定可信主体，解析独立业务凭据，限制可注入请求头 |
| 业务工具/API client | 固定业务操作、参数与输出白名单、组合调用、业务成功语义 |
| 业务系统 | 最终接口权限、数据范围、租户、幂等与审计 |

依赖 `org.dw:quick-start-boot-mcp-adapter`，在适配应用配置类显式添加 `@ImportAutoConfiguration(McpAdapterConfiguration.class)`。仅引入依赖不会接管其他应用的安全链。使用无状态 WebMVC MCP 服务：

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

`ToolContext` 不进入模型 Schema。凭据不进入工具参数、返回值、元数据或日志。不要暴露任意 URL/header 工具。业务客户端限制目标、禁用重定向并设置超时；输出字段及业务信封由业务适配代码处理。

## 本机联调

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

可直接运行 [RuoYi 本机样例](../samples/ruoyi-mcp-adapter/README.md)，其登录脚本与工具只是本模块的一种接入。

## 生产接入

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

已有 Vault、OAuth token exchange 或企业凭据 SDK 时，可注册 `BusinessCredentialResolver` Bean 替代默认 HTTP 实现，无需修改本模块或配置 broker。实现仍须从传入的已认证主体解析固定资源并校验授权/有效期。已有 `JwtDecoder` 也可注册，需保留签名和 `McpAdapterConfiguration.jwtValidator(issuer, audience)` 等效验证。

部署显式选择 production profile，配置 HTTPS 入口并从 Secret 注入服务凭据；Agent 按用户提供 MCP token。本模块服务受控应用接入，不提供 OAuth 授权服务器、自动登录 UI 或公网 MCP OAuth 发现端点。企业尚无 broker 时，需要实现上述契约或接现有凭据 SDK；仅填写 URL 不能建立业务授权关系。

## 验证范围

生产测试使用真实 RSA 签名 JWT、HTTP MCP Server/Client、生产校验器和凭据 HTTP 协议替身，验证非 RuoYi 的 orders 工具、伪造元数据、双用户并发与失败拒绝。企业 IdP 发现、公钥轮换、真实 broker 和部署 TLS 仍需环境验收；协议测试不冒充企业实网验收。
