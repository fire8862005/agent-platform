---
title: "01 · 单轮与结构化"
description: "文本问答、结构化 DTO、原生响应与图片输入。"
weight: 10
---

本指南依据 `agent-platform-spring-ai` 与 `agent-platform-app` 中的真实实现，说明如何创建单轮文本问答、结构化 DTO 输出、原生 `ChatResponse` 读取、多模态图片输入以及切换模型的 Agent。

## 1. Maven 依赖与真实配置项

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-spring-ai</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-model-ollama</artifactId>
  <version>2.0.2</version>
</dependency>
~~~

`AgentProperties`（[AgentProperties.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentProperties.java)）真实绑定的配置前缀为 `agent`，默认配置项如下：

~~~yaml
spring:
  ai:
    ollama:
      base-url: http://127.0.0.1:11434
      chat:
        options:
          model: qwen3:1.7b
agent:
  max-message-length: 2000        # 默认 2000
  max-output-length: 32000        # 默认 32000（注意：键名是 max-output-length）
  system-prompt: ""               # 默认空
  execution-timeout: 3m           # 默认 3m
  stream-idle-timeout: 60s        # 默认 60s
  registry-lookup-timeout: 60s    # 默认 60s
~~~

## 2. 端到端接线（依据仓库真实 API）

### 步骤 1：通过 `AgentClientFactory.builder(...)` 注册 `AgentClient`

固定单助手直接注入 `AgentClient`；多助手时每个 `AgentClient` Bean 自动汇总到 `AgentRegistry`，由 `AgentRuntime` 按 `agentId` 路由（如需同时保留默认 `AgentClient` 注入，在其中一个 Bean 上加 `@Primary`）：

~~~java
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;

@Configuration
public class BasicAgentConfiguration {

    @Bean
    @Primary
    AgentClient helpFast(AgentClientFactory factory, ChatClient.Builder builder) {
        return factory.builder("help-fast", builder.clone()
                .defaultSystem("你是帮助助手")
                .defaultOptions(OllamaChatOptions.builder().model("qwen3:1.7b")))
            .build();
    }

    @Bean
    AgentClient helpDetailed(AgentClientFactory factory, ChatClient.Builder builder) {
        return factory.builder("help-detailed", builder.clone()
                .defaultSystem("你是帮助助手")
                .defaultOptions(OllamaChatOptions.builder().model("qwen3:4b")))
            .build();
    }

}
~~~

### 步骤 2：四种真实调用入口

以下四种入口均直接对应 [AgentClient.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java)、[AgentRuntime.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRuntime.java) 与 [NativeAgentService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java) 中的真实方法：

~~~java
import java.time.Duration;
import org.springframework.ai.chat.client.ChatClientResponse;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentExecutionLimits;
import quick.start.boot.agentplatform.springai.AgentExecutionPolicy;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRuntime;

// 1) 文本问答（返回 AgentClient.Answer，走长度限制与 EvidencePolicy）
AgentClient.Answer answer = agentClient.answer(AgentRequest.of("请介绍你能提供什么帮助"));

// 2) 结构化 DTO（参考 NativeAgentService.Summary；一次转换，不自动重试）
var summaryRequest = AgentRequest.builder("概括这段说明")
    .agentId("help-fast")
    .executionPolicy(AgentExecutionPolicy.builder()
        .executionTimeout(Duration.ofSeconds(20))
        .limits(new AgentExecutionLimits(4, 0, 1))
        .build())
    .build();
NativeAgentService.Summary summary = runtime.entity(summaryRequest, NativeAgentService.Summary.class);

// 3) 原生响应（获取 ChatResponse、Model Metadata、Usage）
ChatClientResponse raw = agentClient.chatResponse(AgentRequest.of("请介绍你能提供什么帮助"));

// 4) 多模态视觉输入（AgentRequest.withImage 仅接受已校验的 PNG/JPEG 字节）
AgentRequest imageRequest = AgentRequest.builder("描述图片中的内容")
    .agentId("help-detailed")
    .build()
    .withImage(pngOrJpegBytes);
AgentClient.Answer visionAnswer = runtime.answer(imageRequest);
~~~

> 如果你希望直接用原生 `ChatClient` 并仅叠加平台的超时/证据/观测治理，也可以像 [NativeAgentService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java#L55-L75) 那样注入 `AgentRequestExecutor` 调用 `executor.call(execution -> ...)` 或 `executor.stream(execution -> ...)`。

### 步骤 3：切换模型厂商（Ollama → OpenAI）

1. 将依赖替换为 `org.springframework.ai:spring-ai-starter-model-openai:2.0.2`。
2. 配置 `spring.ai.model.chat=openai` 与 `spring.ai.openai.*`（环境变量提供 `OPENAI_API_KEY`），并将 `OllamaChatOptions` 换为通用 `ChatOptions` 或 `OpenAiChatOptions`。

## 3. 安全与边界清单

- `entity(...)` 只转换一次，反序列化失败抛出异常但不自动重试；应用必须对返回的 DTO 字段做业务合法性校验。
- `AgentExecutionPolicy` 只能收紧定义级和全局超时/预算，不能放宽。
- `AgentRequest.withImage(bytes)` 校验魔数和体积，返回不可变新请求，不修改原请求或输入字节数组。

## 4. 当前代码能力边界与不足

- **支持执行前路由，不内置 provider 故障切换**：`AgentRuntime` 在顶层注册表查找前调用 `AgentRoutePolicy`，默认保持请求的 `agentId`，应用可据可信上下文或分类结果选择已注册的定义及其模型。子调用按委派工具声明的目标执行，不重复顶层路由；固定 `AgentClient` 不经过该策略。同一请求失败后在多个 provider 间自动降级或重试仍由应用决定，见[路由接入](/docs/start/quickstart/#业务-agent-请求路由)。
- **缺少多模态 Token 估算器**：仓库仅实现了文本估算器 `TextPromptTokenEstimator`；若带图请求启用 `ContextBudgetAdvisor`，需业务侧自行提供支持图片的 `ToLongFunction<Prompt>` 估算器。
- **多模态媒体类型有限**：`RequestImage` 当前仅支持 PNG/JPEG，未内置音频、视频或 PDF 附件封装。
- **无成本核算与预算告警**：`AgentExecutionMetrics` 只记录耗时、终态、工具数和 provider 明确返回的 token，不内置价格表、计费周期或费用告警。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 01`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-spring-ai -am -Dtest=AgentRequestImageTest,AgentExecutionMetricsTest "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -B -ntp -pl agent-platform-app -am -Dtest=AgentRuntimeTest,AgentAutoConfigurationTest "-Dsurefire.failIfNoSpecifiedTests=false" test
~~~

- 参考实现：[AgentAutoConfiguration.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentAutoConfiguration.java)、[NativeAgentService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java)、[RuntimeExamplesController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/RuntimeExamplesController.java)
