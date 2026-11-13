# Spring AI 能力与平台扩展边界

Spring AI 不只有 Tool 和 RAG。平台为 Agent 请求提供执行治理，业务继续组合 Spring AI 原生 API，不为每项能力新增平台接口。

| 能力 | 业务接入方式 | 平台提供的增强 |
| --- | --- | --- |
| ChatModel / ChatClient、模型选项 | 自行配置 Client、模型和请求 | `AgentRequestExecutor.call/stream` 保留原生返回类型 |
| Tool / MCP 工具 | 原生 callback/provider；按需使用 resolver | 请求内 `wrap/selectTools`、实际执行日志与工具证据 |
| ChatMemory / Advisor | 原生 Advisor 和会话参数 | 执行上下文供业务策略读取；记忆存储和保存顺序由应用选择 |
| RAG、Embedding / VectorStore | 原生 RAG Advisor、DocumentRetriever、查询转换、重排和增强器 | 可选 `RetrievalEvidenceQueryAugmenter` 适配器把来源映射到 `RetrievalSource`，并接入统一交付与失败快照 |
| 结构化输出、多模态 | 原生 messages、media、entity、ChatResponse | 通用执行器保留类型，不强制转为文本 |
| 模型观测、重试与 HTTP 配置 | Spring AI 和客户端配置 | Agent 执行级日志、超时、取消与可选生命周期 |

不使用工具、检索或数据库时，无须配置这些组件。业务需要任务持久化、准入和清理时，可选实现 `AgentExecutionLifecycle<T>`；平台不定义业务表或会话权限规则。

`AgentRequestExecutor` 是原生请求和文本入口共同使用的治理组件。默认文本服务、`AgentClientFactory` 创建的服务复用注入的执行器，业务提供执行器 Bean 后不会被 factory 内部另建实例绕过。共享的是治理配置；Agent 专属 resolver 绑定到本次上下文，executionId、来源轨迹及生命周期实例在每次调用或订阅时独立创建。

## 统一来源记录

`EvidenceTrace` 按执行收集 `EvidenceRecord`，当前包含 `ToolEvidence` 和 `RetrievalSource`。JSON 的统一字段为 `evidence`，每条记录的 `kind` 区分 `TOOL_RESULT` 与 `RETRIEVAL_SOURCE`，不保留旧 `tools` 交付字段。`toolEvidence()`、`retrievalSources()` 方便业务按类型制定规则。

工具记录来自实际装饰回调。检索记录由应用显式调用 `record(RetrievalSource)` 或选择 `RetrievalEvidenceQueryAugmenter` 采集；默认安装 RAG Advisor 不会自动产生证据。适配器在查询增强成功后映射交给增强器的文档，因此业务仍需提供 `Document -> RetrievalSource` 映射。`retriever` 和 `sourceId` 必填，文档、分块、知识库 ID 和 score 按业务实际情况填写；metadata 应采用允许公开的字段白名单。平台不保存检索正文、不自动脱敏 metadata，也不把分数解释为通用可信度。

成功来源表示工具正常返回或检索来源已取得，不能证明模型引用了它、回答受到它支持或完成了事实核验。检索为空时不制造成功记录。已取得来源后模型失败，异常仍携带该来源快照，来源成功不改变整体执行失败。

## 原生 RAG 接入

最小示例见 `DemoRagConfiguration` 与 `RagExamplesController`。demo 通过 Spring AI `RetrievalAugmentationAdvisor` 组合本地 `DocumentRetriever` 与 `ContextualQueryAugmenter`，不引入数据库、Embedding 服务或通用检索路由层。

```java
var augmenter = ContextualQueryAugmenter.builder().allowEmptyContext(true).build();
var rag = RetrievalAugmentationAdvisor.builder()
    .documentRetriever(businessRetriever)
    .documentPostProcessors(businessReranker)
    .queryAugmenter(new RetrievalEvidenceQueryAugmenter(augmenter, this::toPublicSource))
    .build();
```

`spring-ai-rag` 在平台模块中是可选依赖；使用该适配器的应用需显式引入它。`businessRetriever`、`businessReranker` 和 `toPublicSource` 由业务提供。简单检索省略重排即可。适配器记录合并、过滤和重排后交给查询增强器的文档，避免将全部候选结果当作回答来源；它仍不等于“模型实际引用清单”。多路查询的转换器/扩展器需要保留 `Query.context()`，不要依赖 ThreadLocal 传递本次 execution。

普通 ChatClient 的上下文装配也可以复用：`AgentContextSupport.configure(client, budget, sources...)` 统一安装 `ToolCallingAdvisor`、`ContextAssemblyAdvisor` 与最终 `ContextBudgetAdvisor`，避免应用手动维护顺序。持久化任务状态仍由 task-state 的 `TaskAgentSupport.configure` 在该入口上扩展；不需要任务状态的法律顾问或客服 Agent 不必依赖 task-state。

文本入口自动将执行上下文放入 Advisor 参数。原生请求需显式传递：

```java
return executor.call(execution -> client.prompt()
    .user(message)
    .advisors(rag)
    .advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution))
    .call().chatResponse());
```

流式请求使用 `executor.stream`，在执行函数内配置同样的 Advisor 参数。适配器在查询增强器成功返回后、模型生成前写入来源，因此严格策略可在第一段正文发布前看到来源；按响应片段重复记录会产生重复项，应避免。检索、模型和生命周期均在平台执行边界内，各外部客户端仍需配置自身超时。

平台默认不因无来源而拦截。可选 `StrictEvidencePolicy` 要求至少一个成功工具结果或检索来源；实时天气、余额等场景仍应实现业务策略，明确要求对应工具、知识库或分数，不能让任意检索文档满足实时数据要求。

## 保持最小扩展

当前保留原生请求配置、执行上下文、来源采集、文本结果策略及生命周期这些已有入口即可。不新增平台 Advisor 基类、RAG 配置 DSL、检索器 SPI、分类器或入库流水线。复杂检索继续组合 Spring AI 的 `DocumentRetriever` 等组件；文档解析、切分、索引更新、权限过滤和知识库生命周期由业务或专门服务负责。有重复实现和明确共性后，再增加可选适配组件。
