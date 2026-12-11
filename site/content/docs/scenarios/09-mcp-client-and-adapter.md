---
title: "09 · MCP 客户端与适配"
description: "可信连接、主体凭据、工具发现与独立业务适配。"
weight: 90
---

本指南严格依据 `agent-platform-mcp-client`、`agent-platform-mcp-adapter` 和 `samples/ruoyi-mcp-adapter` 中的真实代码与配置项，说明如何接入已有 MCP 服务或将普通 HTTP 业务系统封装为受控 MCP 服务。

## 1. 客户端接入：连接已有 MCP 服务

### 步骤 1：依赖与真实配置项（见 [agent-platform-mcp-client/README.md](/docs/architecture/modules/mcp-client/)）

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-spring-ai</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-agent-mcp-client</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
~~~

~~~yaml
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
~~~

### 步骤 2：实现 `McpTokenResolver` SPI

业务应用必须注册一个 `McpTokenResolver` Bean（接口定义见 [McpTokenResolver.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpTokenResolver.java)），按 `(connection, caller)` 向企业认证中心或受托凭据服务换取短期 token，并返回 `new McpAccessToken(accessToken, expiresAt)`：

~~~java
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.mcp.client.McpAccessToken;
import quick.start.boot.agentplatform.mcp.client.McpTokenResolver;

// SPI 签名（由业务应用实现并注册为 Spring Bean）：
public interface McpTokenResolver {
    McpAccessToken resolve(String connection, ExecutionMetadata caller);
}
~~~

### 步骤 3：绑定 `McpAgentTools.resolve` 与 `McpAgentTools.prepare`

~~~java
import java.util.Map;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import quick.start.boot.agentplatform.mcp.client.McpAgentTools;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequest;

@Bean
AgentClient orders(AgentClientFactory factory, ChatClient.Builder builder, McpAgentTools mcp) {
    return factory.builder("orders", builder)
        .toolResolver(mcp::resolve)
        .build();
}

// 请求侧（subjectId / tenantId 来自服务端认证上下文）：
var request = AgentRequest.builder(question)
    .agentId("orders")
    .subjectId(authenticatedSubject)
    .tenantId(authenticatedTenant)
    .prepare(mcp.prepare("business"))
    .toolContext(Map.of("requestRef", traceReference))
    .build();
var answer = runtime.answer(request);
~~~

## 2. 服务端适配：将既有 HTTP 业务封装为独立 MCP 服务

当目标系统不是 MCP 服务时，引入 `org.dw:quick-start-boot-mcp-adapter:0.2.0-SNAPSHOT` 单独部署适配服务。仓库真实样例见 [RuoyiDepartmentTools.java](https://github.com/fire8862005/agent-platform/blob/main/samples/ruoyi-mcp-adapter/src/main/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiDepartmentTools.java)：

~~~java
// RuoyiDepartmentTools 中的真实只读工具边界：
@Tool(name = "ruoyi_get_department", description = "按部门 ID 查询 RuoYi 部门详情，保留业务服务的数据权限检查；只读")
public Department getDepartment(@ToolParam(description = "部门 ID，必须为正整数") long deptId, ToolContext context) {
    if (deptId <= 0) {
        throw new IllegalArgumentException("deptId must be positive");
    }
    return department(client.get(BusinessCredentials.from(context), "/system/dept/{deptId}", deptId));
}
~~~

- 通过 `BusinessCredentials.from(context)` 读取适配层按当前入站主体换取的业务凭据（生产侧默认使用 `HttpBusinessCredentialResolver` 对接企业 Credential Broker，详参 [agent-platform-mcp-adapter/README.md](/docs/architecture/modules/mcp-adapter/) 与 [samples/ruoyi-mcp-adapter/README.md](/docs/samples/ruoyi-mcp-adapter/)）。
- 仅返回白名单投影字段（如 `Department(deptId, parentId, deptName, status)`），不把 `phone`、`email` 等敏感字段自动暴露给模型。

## 3. 安全与边界清单

- `tools` 白名单必填且非空；远端工具名 `find_order` 暴露给模型时自动加前缀 `business__find_order`。
- 每次执行独立建连并在结束/异常/取消时关闭；若已有自定义 `AgentRequestPreparer`，必须在同一个 preparer 内组合 `mcp.prepare(...)`，不要连续调用 `.prepare(...)` 互相覆盖。
- 客户端与服务端错误日志均脱敏收敛（`McpFailureDetails` / `DelegationFailureDetails`），不输出原始 token、请求正文或下游响应体。

## 4. 当前代码能力边界与不足

- **默认工厂仅支持同步 Streamable HTTP + Bearer**：`DefaultMcpClientFactory` 不支持 `McpAsyncClient`，也不直接支持 SSE / stdio / mTLS；如需其他传输或认证方式，必须自定义实现 `McpClientFactory` Bean。
- **不内置 OAuth2 Token Exchange 实现**：框架仅定义 `McpTokenResolver` 接口，具体向企业 IdP / STS 换票的 HTTP 协议与超时处理需业务应用自行实现。
- **无内置多用户连接池**：默认按每次执行创建和关闭连接，高频调用场景如需主体隔离连接池需业务自行评估与管理凭据轮换。
- **远端业务错误正文不可穿透**：受限于 `ManagedMcpToolCallback` 的脱敏边界，远端返回 `isError=true` 时对外仅收敛为 `REMOTE_ERROR`，不把下游详细业务错误文案直接透出给模型。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 09`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-mcp-client,agent-platform-mcp-adapter,samples/ruoyi-mcp-adapter -am test
~~~

- 参考文档：[agent-platform-mcp-client/README.md](/docs/architecture/modules/mcp-client/)、[agent-platform-mcp-adapter/README.md](/docs/architecture/modules/mcp-adapter/)、[samples/ruoyi-mcp-adapter/README.md](/docs/samples/ruoyi-mcp-adapter/)
- 参考源码：[McpAgentTools.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpAgentTools.java)、[DefaultMcpClientFactory.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/DefaultMcpClientFactory.java)、[RuoyiDepartmentTools.java](https://github.com/fire8862005/agent-platform/blob/main/samples/ruoyi-mcp-adapter/src/main/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiDepartmentTools.java)
