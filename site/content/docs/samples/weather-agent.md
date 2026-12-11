---
title: 天气助手：从一句话到一次工具调用
description: 用“上海明天要带伞吗”理解自然语言、业务参数、Java 工具和实时数据怎样配合。
weight: 5
linkTitle: 天气助手教学
---

> 用户：上海明天出门要带伞吗？

如果这是普通 HTTP 接口，你可能会接收城市代码和日期，调用天气服务，返回预报。改成聊天入口后，业务查询仍然存在，只是前面多了一步：从自然语言中确定地点和日期。

> [!NOTE] 这是一篇接入教学
> 当前仓库没有天气助手实现、供应商客户端或天气 HTTP 端点。下面的类型用于说明怎样在自己的应用中接线。想立即运行同类工具，可以从[本地客户查询](/docs/samples/local-sample/)开始。

## 回答之前，先把问题问清楚

“上海”是地点，“明天”是相对日期，“要带伞吗”需要依据预报解释。模型可以理解这几个部分，却不能凭自身知识提供实时天气。应用必须取得明确查询参数，再从天气服务拿事实。

先把第一版限制为“明确城市代码 + YYYY-MM-DD 日期”，会容易得多。用户只说“明天会下雨吗”，就先问城市；同名地区需要选择具体地点；日期超出供应商预报范围，则说明能查到哪一天。这些澄清让后面的调用有明确依据。

相对日期需要当前时间和时区。业务支持“明天”“后天”时，应提供用户确认的时区和转换规则，并校验结果；不应让服务器默认时区悄悄决定用户的日期。后续问“那后天呢”，也需要恢复已确认地点，重新计算日期后再查询。

## 先写你熟悉的业务服务

让天气客户端返回一份有界 DTO，明确地点、日期、单位和数据时间。模型随后组织回答时，也能知道这些数值对应什么。

~~~java
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public record WeatherForecast(
    String cityCode,
    LocalDate date,
    ZoneId zone,
    String summary,
    int minCelsius,
    int maxCelsius,
    Instant updatedAt,
    String source
) {}
~~~

接着定义业务入口。实现可以使用 Boot 的 `RestClient.Builder` 调供应商接口；API Key 从服务端配置注入。服务负责确认城市代码存在、日期在预报范围内，以及响应地点、日期和温度单位正确。

~~~java
import java.time.LocalDate;

public interface WeatherService {
    // 实现负责检查城市代码、预报日期范围、网络超时和下游响应。
    WeatherForecast forecast(String cityCode, LocalDate date);
}
~~~

到这里，仍然是一段普通后端代码。可以先直接调用它并核对返回值；模型接进来后，复用的也是同一份服务。

## 把方法介绍给模型

模型无法看到你的所有 Java 方法。你需要把允许调用的那个方法注册成工具，为它提供名称、用途和参数说明。下面的 `@Tool` 就在做这件事：

~~~java
import java.time.LocalDate;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

public final class WeatherTool {
    private final WeatherService weather;

    public WeatherTool(WeatherService weather) {
        this.weather = weather;
    }

    @Tool(name = "weather_forecast",
          description = "按明确城市代码和 YYYY-MM-DD 日期查询天气预报")
    public WeatherForecast forecast(
            @ToolParam(description = "应用已确认的供应商城市代码") String cityCode,
            @ToolParam(description = "明确的预报日期，格式 YYYY-MM-DD") String date) {
        if (cityCode == null || cityCode.isBlank() || date == null || date.isBlank()) {
            throw new IllegalArgumentException("cityCode and date are required");
        }
        return weather.forecast(cityCode, LocalDate.parse(date));
    }
}
~~~

模型看到工具说明后，可能返回一次 `weather_forecast` 调用提议。Spring AI 执行已注册回调，把工具结果放回模型上下文，再继续生成回答。这是 **Tool Calling** 的基本过程。

~~~mermaid
flowchart TD
  Q[用户问题] --> M[模型提出工具名与参数]
  M --> T[Java 回调校验并调用天气服务]
  T --> W[供应商返回预报]
  W --> R[结果进入下一轮模型输入]
  R --> A[组织天气说明]
~~~

工具描述帮助模型理解何时使用方法，代码负责检查是否允许执行。示例中的 `LocalDate.parse` 只检查日期格式，业务服务仍须检查范围；用户原话和模型参数都不应决定任意后端 URL 或认证凭据。

## 让 Agent 带上这个工具

沿用[快速开始](/docs/start/quickstart/)的依赖和模型 Bean，通过 `AgentClientFactory.builder(...)` 把工具绑定到固定助手：

~~~java
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;

@Configuration(proxyBeanMethods = false)
class WeatherConfiguration {
    @Bean
    AgentClient weatherAgent(AgentClientFactory factory, ChatClient.Builder builder, WeatherService weather) {
        return factory.builder("weather",
                builder.clone().defaultSystem("你是天气查询助手。先确认城市和日期；只依据工具结果说明天气，缺少数据时明确说明。"))
            .tools(ToolCallbackProvider.from(new WeatherTool(weather)))
            .build();
    }
}
~~~

这个 `AgentClient` 说明角色、提供工具并直接执行请求，同时会自动注册进 `AgentRegistry`。你仍需要实现并注册 `WeatherService`，提供模型配置和 Controller。应用已有多个 `AgentClient` Bean 时，应显式指定限定符或使用 `AgentRuntime` 路由，避免依赖默认 Bean 的歧义。

模型可能不调用工具，也可能多轮调用。如果产品要求每次天气回答都必须有实时预报，应用还应固定查询流程或检查本轮结果；只写一句“必须查工具”的提示词，不能替代业务执行规则。想看固定检索的例子，可以继续读[客服助手](/docs/samples/customer-support-agent/)。

## 最后检查它真的查了什么

先用固定的供应商返回值测试 `WeatherService`：非法城市、无数据、越界日期、响应标识不一致和超时都应有明确反馈。空响应不能被解释成晴天。再用预设模型验证工具提议、回调执行和结果回传，最后接真实模型与真实 API。

真实问题集可以围绕开头那句话逐步变化：“明天带伞吗”“不要查上海，查杭州”“那后天呢”。逐项核对实际调用参数、供应商响应和最终回答；页面上同时展示地点、日期、更新时间与来源，用户才容易判断数据是否仍适用。

本页没有可直接执行的天气启动命令。下一步可以跑[本地客户工具](/docs/samples/local-sample/)，对照同一条调用链；已有 HTTP 服务时，再看[远程客户适配](/docs/samples/remote-sample/)。
