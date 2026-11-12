# 每次模型调用的上下文预算

`ContextBudgetAdvisor` 是显式启用的 Spring AI Advisor；不会由 starter 自动挂载。它在调用模型前检查完整 Prompt，包括记忆、检索片段、工具定义及上一轮工具结果。

```java
var budget = new ContextBudget(32_768, 2_048, 2_048);
var client = ChatClient.builder(chatModel)
    .defaultOptions(ToolCallingChatOptions.builder().maxTokens(2_048).build())
    .defaultAdvisors(
        ToolCallAdvisor.builder().build(),
        new ContextBudgetAdvisor(budget,
            new TextPromptTokenEstimator(new JTokkitTokenCountEstimator())))
    .build();
```

`windowTokens - reservedOutputTokens - safetyMarginTokens` 是输入上限。输出必须显式设置正数 `maxTokens`，且不能超过预留值。阈值相等允许调用，超过则抛出异常；流式错误可能被上游原生 Advisor 包装，应检查异常链。

## 顺序与工具循环

- 记忆、RAG、工具循环及任何修改 Prompt 的 Advisor，其 order 必须小于预算 Advisor 的 `DEFAULT_ORDER`。之后只允许执行模型调用和不修改输入的观察逻辑。
- 有工具时必须通过原生 `ToolCallAdvisor` 驱动循环，使每轮再次经过预算检查。组件拒绝开启模型内部工具执行的配置。手工关闭内部执行时，调用方需自行保证后续每轮都经过此检查。
- 文本估算器要求先把 `toolNames` 解析成 `toolCallbacks`，才能计入工具描述及 JSON Schema。默认不接受多模态输入；可传入模型专用的 `ToLongFunction<Prompt>`。
- 单工具输入/结果可显式包装 `GuardedToolCallback`，设置字符上限、调用前授权及结果投影；默认不会启用。它检查已经分配的字符串，HTTP/MCP 适配器仍应限制读取量。预算 Advisor 检查多条工具结果、记忆和检索片段相加后的总输入。

## 能保证与不能保证的事

默认采用超限拒绝，不自动摘要或删消息，保留系统约束及工具调用/响应配对。应用可按场景减少 topK、限制工具返回字段或生成有来源的历史摘要，再发起新请求。

`ContextSectionSource` 默认视为必需内容。`optional(...)` 只表示加载器可以返回 `Optional.empty()`；当它有值时仍必需。若该段即使加载成功也允许在预算超限时省略，再显式设置优先级；数值越低越先被省略：

```java
var recentHint = ContextSectionSource.optional("recent-hint", () -> loadRecentHint())
    .omittableUnderBudget(10);
```

Advisor 会先估算完整 Prompt；仅当超限时，按优先级逐段移除这些明确标记的段并重新估算。必需段、聊天历史、RAG 文档和工具消息不会被该策略自动删改；移除所有可省略段后仍超限则继续拒绝模型调用。三参数构造器可接收 `Consumer<ContextBudgetDecision>`，获取初始/最终估算、输入上限、已省略段 ID 和准入结果，记录不含正文，适合接入应用的日志或指标。回调可能并发触发，应用应提供线程安全实现；估算和观察回调由调用方配置，框架不会默认启用省略策略。

JTokkit 的 tokenizer 和消息开销只能近似估算，需按模型选择 tokenizer、预留余量，并用服务端实际 usage 校准。模型提供商可能注入额外内容；这里不能给出精确计费或绝对不超窗口的保证。它控制单次模型上下文，不控制多轮累计费用，也不防止工具结果在检查前已占用内存。工具副作用可能已经发生，预算错误不能触发无条件重试。

行为验证见 `ContextBudgetTest` 和 `TextPromptTokenEstimatorTest`，覆盖同步/流式、原生记忆与 RAG、第二轮工具结果、边界、输出预留及不支持输入。
