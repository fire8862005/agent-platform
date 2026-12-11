---
title: "上下文配置与排查"
description: "上下文来源、预算、历史裁剪的完整接线与检查项。"
weight: 32
---

先读[上下文、记忆与预算的业务解释](/docs/concepts/context-management/)，再用本页配置当前接口。下面的代码是配置片段，需要应用提供模型与相应依赖。

## 组合接入

`ContextSectionSource.of(id, supplier)` 加载非空文本；`optional(id, supplier)` 接受 `Optional<String>`；`fromContext(id, loader)` 从当前可信工具上下文加载。三种来源默认都不可因预算删除；只有显式设置 `omittableUnderBudget(priority)` 才允许省略整个段。

`TextPromptTokenEstimator` 计入消息文本与开销、工具调用的 ID/类型/名称/参数、工具响应的 ID/名称/数据，以及工具名称、描述和输入 Schema。不能只数用户文本。默认文本估算不支持媒体，遇到多模态输入会拒绝，需替换为模型专用估算器。

自定义 `ContextOverflowReducer` 必须保留原当前 `UserMessage` 对象；必要规则和工具消息配对由策略维护。近期轮次裁剪器保留所有系统消息、首个用户消息之前的前置消息及所选近期轮次，不会修改历史存储或自动生成摘要。

下面是普通文本 Agent 的配置片段，依赖应用已经提供的 `ChatModel` 与 `AgentClientFactory`。它安装预算和可选段，并保留最近轮次裁剪入口；它不会自行读取会话历史。模型 starter 和 `AgentClient` 的装配见[快速开始](/docs/start/quickstart/)。

~~~java
import java.util.Optional;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;
import quick.start.boot.agentplatform.springai.context.RecentTurnsContextOverflowReducer;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;

@Configuration
public class ContextConfiguration {

    @Bean
    AgentClient groundedAgent(AgentClientFactory factory, ChatModel model) {
        var budget = ContextBudgetAdvisor.withOverflowReducer(
                new ContextBudget(8192, 1024, 512),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()),
                new RecentTurnsContextOverflowReducer(6));

        var rules = ContextSectionSource.of("required-rules",
                () -> "只依据已核实的资料或工具结果回答；无依据时说明限制。");
        var hint = ContextSectionSource.optional("supplemental-hint",
                () -> Optional.of("可在答案末尾附上后续操作建议。"))
            .omittableUnderBudget(10);

        return factory.builder("grounded",
                ChatClient.builder(model)
                    .defaultOptions(ToolCallingChatOptions.builder()
                        .maxTokens(1024)))
            .context(budget, rules, hint)
            .build();
    }
}
~~~

需要动态内容时，可用下面的来源代替固定辅助段。这里的 `app.context.supplement` 是示例自定义键，必须由服务端在每次执行的 `toolContext` 中填入已经授权和投影过的文本：

~~~java
var supplement = ContextSectionSource.fromContext(
        "request-supplement",
        context -> Optional.ofNullable(
                (String) context.get("app.context.supplement")))
    .omittableUnderBudget(10);
~~~

`context -> ...` 是传给框架的函数，不会在声明时执行。`ContextAssemblyAdvisor` 每次装配时调用它，并把本次调用可用的工具上下文 Map 作为参数传进来，所以 `context` 才会有值；键没有设置时返回 `Optional.empty()`，本轮不追加这个段。这个 Map 是服务端执行上下文，不是 `HttpServletRequest`，也不是模型自己生成的变量。

跨请求记忆从以下两条路线选一条：

| 需求 | 接线方式 |
| --- | --- |
| 只需轻量多轮追问 | `AgentConversations` 包装应用提供的 `ChatMemory`，使用其 `request(...)` 构造请求；不要再重复挂相同记忆 Advisor |
| 需要持久历史、分页和版本提交 | 在 `factory.builder(...)` 上通过 `.apply(ConversationSupport.history(store, namespace, recentTurns))` 挂载自动历史；不再给同一路径重复注入 `ChatMemory`（构建期与请求期都会拒绝冲突） |

`MessageWindowChatMemory.maxMessages(20)` 按消息配置窗口；`ConversationSupport(..., 6)` 按已提交轮次读取；`RecentTurnsContextOverflowReducer(6)` 按含当前轮的用户轮次裁剪。三个数字的含义不同。详细接线见[多轮与历史](/docs/scenarios/04-conversations-and-history/)和[会话与历史](/docs/concepts/conversations/)。

如果使用任务状态模块，把 `tasks.stateSource()` 直接传给 `factory.builder(id, builder).context(budget, tasks.stateSource(), extraSources...)`，在一次声明中完成受管工具循环、任务状态、其他来源与预算的装配。

## 观察预算与裁剪

`ContextBudgetAdvisor.withDecisionObserver` 返回带观察器的 Advisor 副本，可用于收集 `ContextBudgetDecision`。记得使用返回值：

~~~java
var observedBudget = budget.withDecisionObserver(decision -> {
    long before = decision.initialEstimatedInputTokens();
    long after = decision.finalEstimatedInputTokens();
    int limit = decision.inputLimit();
    var omitted = decision.omittedSectionIds();
    boolean accepted = decision.accepted();
    // 按应用指标接口记录这些数值和段 ID，避免记录上下文正文。
});
// 将 observedBudget 传给 configure，而非原来的 budget。
~~~

决策只包含初始/最终估算、上限、被省略段 ID 和接受状态，不携带 Prompt 正文，也没有“删除了哪些历史轮次”的明细。是否调用缩减器可结合框架调试日志中的 `reducerInvoked` 排查。来源装配失败、缺少 `maxTokens` 或估算器异常发生在决策生成之前，不能假设每种失败都一定触发观察器。

最终超限的正常预算决策会先报告 `accepted=false`，再拒绝调用。对外应投影成易懂的缩小范围提示，避免直接暴露内部异常、段正文或凭据。真实 Token 用量继续以模型返回的 usage 为依据。

## 接入检查

| 场景 | 应确认的结果 |
| --- | --- |
| 正常短请求 | 不删任何段、不触发 reducer，预算通过 |
| 可选辅助段导致超限 | 按非负优先级从低到高删除，足够后停止；必要规则保留 |
| 多轮历史导致超限 | 按完整轮次保留最近窗口；当前问题与必要工具交换不丢 |
| 当前轮本身太大 | 裁剪一次后仍超限则拒绝；引导缩小查询、分页或重新投影 |
| 工具回填使 Prompt 变大 | 下一次模型调用前再次估算，不能只检查首轮 |
| RAG 证据被省略 | 仍遵守证据不足的澄清/阻断策略，不凭空生成业务结论 |
| 历史仍需用户查阅 | 模型输入裁剪不删除持久历史；保留期和删除另行执行 |
| 不同租户或主体并发 | 每次加载来源都使用本次可信上下文，不捕获上个请求的数据 |
| 摘要源内容更正或删除 | 相关摘要失效，按新版本重建或停止使用 |
| 多模态消息 | 使用目标模型专用估算器，不能直接套文本估算 |

## 对照阅读与源码

- [会话与历史](/docs/concepts/conversations/)：持久化近期窗口、版本提交和 SSE 完成时机。
- [多轮与历史](/docs/scenarios/04-conversations-and-history/)：轻量记忆与应用专用历史接线。
- [RAG 知识问答](/docs/scenarios/05-rag-knowledge-qa/)：授权检索、证据与引用。
- [任务、审批与恢复](/docs/scenarios/07-task-state-approval-recovery/)：任务状态及外部操作协议。
- [执行与信任边界](/docs/architecture/request-lifecycle/)：工具循环与调用边界。
- [上下文实现包](https://github.com/fire8862005/agent-platform/tree/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/context)、[预算与裁剪回归](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/context/ContextBudgetAdvisorTest.java)：当前接口与异常路径。
