---
title: "可信身份"
description: "从可信 OIDC 登录态建立业务身份，并按浏览器会话隔离下游会话租约。"
weight: 20
---

![可信身份架构](/images/architecture/identity.svg)
{.architecture-light}

![可信身份架构](/images/architecture/identity-dark.svg)
{.architecture-dark}

## 主流程

1. **接收可信主身份**：由应用完成登录与 OIDC 校验，入口为 `OidcUser`。
2. **解析业务身份**：验证 issuer、subject 与账号字段，入口为 `OidcAgentIdentityResolver`。
3. **管理下游租约**：按会话缓存、过期和撤销，入口为 `OidcBusinessSessions`。

## 应用需要提供

- 受信任的 OIDC issuer、账号 claim 和认证主体。
- 下游会话签发、有效期与撤销实现。

## 能力边界

业务账号映射和资源 ACL 由应用与下游系统实施；身份字段不取自模型参数。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-identity`。

| 依赖 | 类型 |
| --- | --- |
| `spring-security-oauth2-core` | 外部库或业务样例 |
| `jakarta.servlet-api` | 外部库或业务样例 |
| `spring-web` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [OidcAgentIdentityResolver](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-identity/src/main/java/quick/start/boot/agentplatform/identity/oidc/OidcAgentIdentityResolver.java) | 解析业务身份 |
| [OidcBusinessSessions](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-identity/src/main/java/quick/start/boot/agentplatform/identity/session/OidcBusinessSessions.java) | 管理下游租约 |
| [AgentIdentity](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-identity/src/main/java/quick/start/boot/agentplatform/identity/AgentIdentity.java) | 身份值对象 |
| [BusinessIdentityResolver](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-identity/src/main/java/quick/start/boot/agentplatform/identity/BusinessIdentityResolver.java) | 业务映射接口 |
| [BusinessSessionIssuer](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-identity/src/main/java/quick/start/boot/agentplatform/identity/session/BusinessSessionIssuer.java) | 会话签发接口 |

## 继续阅读

- [身份与结果投影](/docs/concepts/identity/)
- [MCP 客户端与适配](/docs/scenarios/09-mcp-client-and-adapter/)
