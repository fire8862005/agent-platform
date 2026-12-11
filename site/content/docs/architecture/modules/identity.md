---
title: "可信身份"
description: "从可信 OIDC 登录态建立业务身份，并按浏览器会话隔离下游会话租约。"
weight: 20
---

![可信身份架构](/images/architecture/identity.svg)
{.architecture-light}

![可信身份架构](/images/architecture/identity-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

应用先完成 OIDC 认证，再传入可信 OidcUser。OidcBusinessSessions 在 Servlet 会话互斥区内比较身份，避免复用其他登录主体的租约。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  U[可信 OidcUser 与 HttpSession] --> R[解析 issuer、subject、账号]
  R --> B{已有租约绑定？}
  B -->|没有| N[创建新租约]
  B -->|有| S{身份相同？}
  S -->|是| L[返回当前租约]
  S -->|否| X[移除旧绑定并撤销旧租约]
  X --> N
  N --> W[绑定到当前浏览器会话]
  W --> L
~~~

### 调用时序：组件怎样交接

图示 getOrCreate 的身份切换分支。租约有效期、过期续取和下游撤销由应用签发实现及调用方管理，此缓存机制不自动刷新所有 token。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 应用
  participant S as BusinessSessions
  participant R as IdentityResolver
  participant H as HttpSession
  participant I as SessionIssuer
  A->>S: getOrCreate(principal, session)
  S->>R: resolve(principal)
  R-->>S: AgentIdentity
  S->>H: 互斥读取绑定
  opt 已绑定其他身份
    S->>H: 移除旧绑定
    S->>I: revoke(旧身份, 旧租约)
  end
  opt 没有可复用绑定
    S->>I: create(当前身份)
    I-->>S: 新租约
    S->>H: 保存绑定
  end
  S-->>A: 当前会话租约
~~~

身份解析不接受模型自报的用户字段。会话隔离解决“凭据属于谁”，接口与对象是否可访问仍由应用和业务系统授权。

<!-- ARCHITECTURE_LOGIC_END -->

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

模块使用当前仓库的 Java 25、Spring Boot 4.1.2 基线。应用配置 OIDC 登录、令牌验证、过滤器链及 CSRF/CORS；模块接收已经认证的主体。

在仓库根目录安装当前 SNAPSHOT 与前置依赖后，可供其他本机 Maven 项目使用；这不表示已发布到公共或企业制品库：

~~~powershell
mvn -B -ntp -pl agent-platform-identity,agent-platform-core -am -DskipTests install
~~~

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-identity</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
~~~

需要结构化查询结果时，再依赖同版本 `org.dw:quick-start-boot-core`。

## 身份与会话接线

下面是应用已提供 `businessGateway` 和可序列化 `BusinessLease` 类型后的配置片段：

~~~java
var identities = new OidcAgentIdentityResolver(
        URI.create(configuredIssuer), "userId");
BusinessSessionIssuer<BusinessLease> issuer = new BusinessSessionIssuer<>() {
    @Override
    public BusinessLease create(AgentIdentity identity) {
        return businessGateway.issueSession(identity);
    }

    @Override
    public void revoke(AgentIdentity identity, BusinessLease lease) {
        businessGateway.revokeSession(identity, lease);
    }
};
var sessions = new OidcBusinessSessions<>("orders", identities, issuer);
~~~

已认证请求使用 `sessions.getOrCreate(oidcUser, httpSession)`。租约及身份绑定写入 Servlet session，因此租约必须可序列化。身份变化时先撤销旧租约；登出时先调用 `sessions.revoke(httpSession)`，再清除本地会话并按应用策略退出 IdP。

下游会话有效期、刷新和撤销失败处置由应用提供；MDS 适配见 `samples/mds-assistant` 中的 `MdsSessions`。账号映射和签名密钥属于业务配置。

## 依赖明细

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
