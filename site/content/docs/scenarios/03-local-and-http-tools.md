---
title: "03 · 本地与 HTTP 工具"
description: "受控业务工具、HTTP 接入、参数与权限边界。"
weight: 30
---

本指南依据 `samples/local-sample`、`samples/remote-sample`、`agent-platform-spring-ai` 和 `agent-platform-app` 中的真实代码，说明如何把本地 Java 方法或既有 REST API 封装为受管工具，并按服务端上下文分组暴露。

示例的 `grouped-tools` 与兼容 profile `custom-routing` 均复用 `AgentToolGroupResolver.byContext`。工具组由服务端可信上下文显式选择；缺失或未知组返回空集合，不按问题中的“本地”“远程”猜测。选择工具组本身不替代身份授权。

## 1. Maven 依赖

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-spring-ai</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
~~~

适配既有 HTTP 系统时增加 `org.springframework.boot:spring-boot-starter-restclient`。

## 2. 端到端接线（依据仓库真实实现）

### 步骤 1：声明本地工具或既有 HTTP 工具

- **本地业务工具**（见 [LocalCustomerTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local/LocalCustomerTool.java)）：

~~~java
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

public final class LocalCustomerTool {

    @Tool(name = LocalToolCatalog.CUSTOMER_QUERY, description = "查询本地客户摘要，只返回演示字段")
    public CustomerSummary queryCustomer(@ToolParam(description = "客户编号") String customerId) {
        if (!"C1001".equals(customerId)) {
            throw new IllegalArgumentException("演示库中不存在该客户，仅支持 C1001");
        }
        return new CustomerSummary(customerId, "ACTIVE", "张三（本地演示数据）");
    }

    public record CustomerSummary(String customerId, String status, String name) {
    }

}
~~~

- **既有 HTTP 系统工具**（见 [RemoteCustomerClient.java](https://github.com/fire8862005/agent-platform/blob/main/samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote/RemoteCustomerClient.java)）：使用 `RestClient` 发起受控路径请求，显式校验 HTTP 错误和返回结构，不把任意 URL 或上游错误正文直接透传给模型。

- 通过 Spring AI `ToolCallbacks.from(...)` 转为 `ToolCallbackProvider`（见 [LocalToolConfiguration.java](https://github.com/fire8862005/agent-platform/blob/main/samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local/LocalToolConfiguration.java) 与 [RemoteToolConfiguration.java](https://github.com/fire8862005/agent-platform/blob/main/samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote/RemoteToolConfiguration.java)）。

### 步骤 2：用 `GuardedToolCallback` 限制输入输出大小与投影结果

[GuardedToolCallback.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/tool/GuardedToolCallback.java) 封装任意 `ToolCallback`，在调用委托前执行大小检查与 `authorize(input, ToolContext)`，在调用后执行输出限长与 `projection` 脱敏：

~~~java
import org.springframework.ai.tool.ToolCallback;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;

// 参考 GuardedToolCallbackTest.java 中的真实构造方式：
// 1. Limits(maxInputLength, maxOutputLength) 限制输入与输出字符数
// 2. authorize(input, context) 在调用委托工具前校验服务端注入的 ToolContext
// 3. projection(rawOutput) 对返回文本做脱敏/裁剪投影
ToolCallback guarded = new GuardedToolCallback(
        delegateCallback,
        new GuardedToolCallback.Policy(
                new GuardedToolCallback.Limits(1024, 2048),
                (input, context) -> {
                    if (!Boolean.TRUE.equals(context.getContext().get("allowed"))) {
                        throw new SecurityException("not authorized");
                    }
                },
                rawOutput -> "masked"));
~~~

### 步骤 3：用 `AgentToolGroupRegistry` + `AgentToolGroupResolver` 按组裁剪工具

见 [AgentToolGroupRegistry.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentToolGroupRegistry.java) 与 [AgentToolGroupResolver.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentToolGroupResolver.java)：

~~~java
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentToolGroupRegistry;
import quick.start.boot.agentplatform.springai.AgentToolGroupResolver;

// 1. 按工具组名注册 ToolCallback 或 ToolCallbackProvider
var registry = AgentToolGroupRegistry.builder()
    .providerGroup("local", localCustomerTools)
    .providerGroup("remote", remoteCustomerTools)
    .build();

// 2. 通过 AgentClientFactory.builder 构建 AgentClient：根据服务端注入的 toolContext["toolGroup"] 选择工具组
AgentClient customerHelper = factory.builder("customer-helper", chatClientBuilder)
    .toolResolver(AgentToolGroupResolver.byContext(registry, "toolGroup"))
    .build();
~~~

请求时由服务端可信逻辑决定 `toolGroup`（严禁信任客户端请求体自报的高权限分组）：

~~~java
var request = AgentRequest.builder(question)
    .agentId("customer-helper")
    .toolContext(java.util.Map.of("toolGroup", "local"))
    .build();
var answer = runtime.answer(request);
~~~

> 若在原生 `ChatClient` 路径下使用平台治理，也可参考 [NativeAgentService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java#L77-L110) 的 `execution.selectTools(...)`、`execution.wrap(callback)` 与 `execution.wrap(provider)`。

## 3. 安全与边界清单

- `toolGroup` 只负责缩小模型可见工具集合，**不能替代**工具方法内部和下游业务接口的真实鉴权。
- 平台会自动为 `toolResolver` 选出的工具包装 `EvidenceToolCallback`，校验活跃状态、`maxToolCalls` 预算并记录 `ToolEvidence`。
- 若工具通过返回特定文本/JSON 而非抛异常表示业务失败，应用可注册一个线程安全的 `ToolResultPolicy` Bean，由 `AgentAutoConfiguration` 注入共享 `AgentRequestExecutor`；手工装配时通过执行器构造参数传入。它作用于该执行器承接的工具，`AgentClientFactory.Builder` 没有此配置项；按工具解释协议可在策略中使用 `tool.getToolDefinition().name()` 分派。默认策略只表示回调正常返回，抛出的工具异常始终记为失败。

## 4. 当前代码能力边界与不足

- **不内置 RBAC/ABAC 鉴权框架**：`AgentToolGroupRegistry` 只维护静态组名映射，按用户角色/数据范围判定组别与单记录 ACL 需业务侧自写。
- **工具副作用不可自动回滚**：`GuardedToolCallback.checkOutput` 触发超长异常或工具执行中途超时，无法撤回已经发往外部系统的写操作；有副作用的写操作请改用 [场景 07](/docs/scenarios/07-task-state-approval-recovery/) 的 `TaskOperationExecutor`。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 03`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl samples/local-sample,samples/remote-sample -am test
mvn -B -ntp -pl agent-platform-spring-ai -am -Dtest=AgentToolGroupResolverTest,GuardedToolCallbackTest "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -B -ntp -pl agent-platform-app -am -Dtest=SupportConversationHttpExampleTest,AgentExecutionPolicyTest "-Dsurefire.failIfNoSpecifiedTests=false" test
~~~

- 参考实现：[LocalCustomerTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local/LocalCustomerTool.java)、[RemoteCustomerClient.java](https://github.com/fire8862005/agent-platform/blob/main/samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote/RemoteCustomerClient.java)、[GuardedToolCallback.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/tool/GuardedToolCallback.java)、[AgentToolGroupRegistry.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentToolGroupRegistry.java)
