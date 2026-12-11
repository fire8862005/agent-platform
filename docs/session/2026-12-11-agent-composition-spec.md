# Agent 组合入口收敛 Spec

设计定稿：2026-12-11。状态（2026-12-12）：已实施，本地整体验收与独立复核通过；提交记录见 Git，未验证部署或上线。

> R1–R9 的设计决策见第 14 节；G0–G7 与 C01–C15 的实际状态只在[验收总表](../validation/agent-composition-refactor/README.md)维护，最新执行证据见[独立复核](../validation/agent-composition-refactor/review-recheck-2026-12-12.md)。设计意见关闭与实现验收分别取证。

本文保留重构前的问题、定稿契约与验收要求，不再作为待实施任务单。重构前类名、行号及“拟议”描述属于设计时快照；当前实现以源码和[知识库接入说明](../../site/content/docs/start/agent-development.md)为准，不保留两套公开推荐接法。

## 1. 背景：业务想配置一个助手，却要理解多层装配

用户希望构建一个能按需组合能力的助手：选择模型，设置上下文和预算，接入权限约束下的 RAG 或工具，按需保存历史，然后同步回答或流式返回。

以退款咨询为例，业务意图只有一句话：

> 查询当前用户可见的退款政策，带最近两轮历史，控制输入大小，回答时附来源，并在校验通过后保存本轮问答。

重构前的接入要求依次理解 `ChatClient.Builder`、`AgentContextSupport`、Advisor、`AgentDefinition`、`AgentClientFactory.create`、`AgentClient`、`AgentRequest` 和 `ConversationSupport`。有些步骤发生在创建助手时，有些发生在每次调用时，示例中又通过嵌套回调连接。业务使用者很难判断“这个能力应当配在哪里”。

用户提出的核心问题成立：模型请求最终汇合到 `ChatClient.ChatClientRequestSpec`，但框架在它周围暴露的必经装配步骤过多。仅改文档或再增加一层门面，不能消除这些步骤背后的重复决策。

同时，整次业务问答包含模型请求前后的处理。历史版本提交、取消、资源释放、工具退出和业务结果校验，不能全部缩成给 request spec 设置属性。

设计前提：这是全新框架。直接调整不合理契约，同步修改调用方、测试和站点，不保留旧 API 兼容入口。

## 2. 重构前源码事实与痛点

以下路径相对仓库根目录，行号与事实描述为设计时的重构前快照，不能用于定位重构后的方法。

| 当前事实 | 源码依据 | 对业务接入的影响 |
| --- | --- | --- |
| `AgentDefinition` 已经持有建好的 `ChatClient`，再附带 ID、工具、证据和执行策略 | `AgentDefinition.java`（16、35 行，已在步骤 5 删除） | 创建一个助手，要在 Spring AI Builder 之外再完成一份定义 |
| `factory.create` 只把定义与执行器、配置绑定成 `AgentClient` | [AgentClientFactory.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClientFactory.java)，18–19 行 | 公共入口又多一个创建动作，但并未在这里统一安装能力 |
| 真正的模型请求从 `definition.client().prompt()` 开始 | [PreparedRequestAssembly.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/PreparedRequestAssembly.java)，20–43 行 | 配置来源分散在 Client 默认项、本次 configure 和 preparation 中 |
| 同步与流式入口分别调用 `.call().content()` 和 `.stream().content()` | [AgentClient.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java)，44–53、72–96 行 | `AgentClient` 已有可保留的统一调用基础，无需再造同等门面 |
| `AgentContextSupport.configure` 一起安装工具循环、上下文装配和预算 Advisor | `AgentContextSupport.java`（14–19 行，已在步骤 5 删除） | 使用者要额外记住组合方法和安装关系 |
| `ConversationSupport` 先读快照，调用 Agent，再按快照版本写入 | [ConversationSupport.java](../../agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationSupport.java)，47–55、80–94 行 | 每次业务调用要在 Agent 外另包一层历史接线 |
| 流式历史在正常结束并提交后才交付 `Complete` | 同上，67–76、97–117 行 | 简化不能丢掉保存失败与成功事件之间的约束 |
| 客服样例同时手动组合以上入口，并单独校验引用 | [PersistentSupportConversation.java](../../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java)，37–77 行 | 能力可组合，但使用成本集中暴露给业务方 |
| 自动配置和路由仍使用定义、注册表及工厂 | [AgentAutoConfiguration.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentAutoConfiguration.java)，95–123 行；[AgentRuntime.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRuntime.java)，115–123 行 | 删除公共类型前必须处理路由和自动配置，不能只改样例 |

归纳为四个问题：

1. **创建入口分散。** 一个助手的配置横跨原生 Builder、Support、Definition 和 Factory。
2. **长期配置与本次数据混杂。** 同样的准备、上下文或结果处理，需要在每次请求中重新接线。
3. **能力组合暴露实现顺序。** 业务需要知道哪些通过 Advisor 安装，哪些通过外层回调包围。
4. **同一职责容易重复安装。** 默认 Advisor、本次 preparation 和 helper 都可能贡献配置；当前按实例去重不能判断两个不同实例是否重复管理同一份历史或预算。

## 3. 目标与范围

### 3.1 目标

普通业务接入只需掌握两个主要对象：

- `AgentClient`：创建一次，声明助手的稳定能力，可复用。
- `AgentRequest`：每次创建，传入问题、可信身份、会话定位和本次调用参数。

创建时使用一个 Builder，调用时统一使用现有同步、流式和结构化入口。普通使用者不再亲手创建 Definition，不再在每轮调用外包一层 ConversationSupport。

Spring AI 的模型选项、提示词和 Advisor 继续复用原生类型。框架只负责自身能力的组装约束与执行治理，避免复制一套 Spring AI API。

### 3.2 实施范围与独立领域

本次实施范围包括 Builder 收敛、可选会话安装、自动配置与路由调整、样例迁移和文档更新；分步执行与验证结果见验收总表。

以下工作保持独立：知识导入与发布、业务权限系统、长期记忆算法、模型自动切换、任务审批恢复、MDS 查询编排。入口简化不自动增加这些能力，也不改变其领域规则。

### 3.3 能力不减少是实施硬约束

本方案优化装配和调用体验，不以减少现有能力换取示例简短。“保持独立”表示不强行塞进聊天 Builder，已有模块与接入能力仍然保留；当前没有的能力也不因本方案而被宣称已有。

这次调整包含内部配置归属、自动配置、路由接线和会话执行扩展，不能按“只改方法名”验收。对外允许破坏旧 API 的形态，对内必须证明现有合理行为仍可表达并被执行。已有错误设计和重复入口可以删除，但其承载的有效能力必须先有明确去向。

| 已有能力 | 方案中的承接位置与验收要求 |
| --- | --- |
| 文本同步、文本流、原生响应及原生响应流 | 保留 AgentClient 对应入口和同一套执行治理 |
| 结构化 DTO、泛型结果、严格自定义转换器 | 保留现有 entity 表达能力；转换失败仍进入失败路径 |
| PNG/JPEG 输入和展示格式声明 | 保留 AgentRequest 的图片输入与 contentFormat，补消息实际传递测试 |
| 本次 configure、prepare、可信工具上下文及按次 context factory | 保留请求级扩展能力，与构建时默认配置的顺序必须由测试固定 |
| 工具白名单、动态 resolver、工具循环、工具预算与结果治理 | 由统一运行配置和既有执行机制承接，不因删除 helper 而遗漏安装 |
| 上下文来源、预算、可省略段和显式超限 reducer | 复用已有组件和规则，覆盖工具循环内最终输入检查 |
| 原生 ChatMemory 及身份隔离的记忆读取、清空 | 保留 AgentConversations 或其明确的等价接法；不能仅保留 memoryConversationId 字段就认为完整承接 |
| 历史窗口、分页、删除、版本与 generation 隔离 | ConversationHistoryStore 继续承接；自动历史安装不取代历史管理接口 |
| 自定义快照编排、任意结果投影、空投影跳过保存 | 必须保留明确的高级组合方式，见下文补充约束；默认 Answer 历史安装不足以覆盖这些能力 |
| RAG 检索、后处理、来源与引用；知识切片和版本发布 | 继续使用现役 RAG 与知识模块；授权、空证据和发布 CAS 规则不因入口改造而放宽 |
| 执行生命周期、取消、超时、准备资源释放、观测与指标 | 继续由执行基础设施承接，验证回调顺序、失败与取消行为 |
| 动态助手解析、按可信请求选择变体、受限子调用与有界协作 | Registry、Runtime 与现役协作机制承接，不退化为只支持静态 Client Bean |
| 业务查询目录与固定依赖计划、身份和下游凭据 | 保持独立领域机制，验证现有样例和权限边界 |
| MCP 发现、按执行取凭据、工具选择与连接释放 | 保留 prepare 与 resolver 的组合能力；完成、失败、取消均验证资源释放 |
| HTTP/SSE、任务状态、租约、审批、回放与恢复 | 继续使用现役 Web 与 task-state 模块，保留 toolsDrained 的准确含义 |

**明确决策：自动历史只服务文本 Answer；保留一个精简的顶层历史入口 `ConversationSupport.execute` 和快照转请求 helper `request`。** 它们用于非 Answer 结果与业务编排，不再提供第二套普通文本 answer/answerStream 包装。

- 自动历史安装支持 `answer`、`answerStream`、`streamExecution`，允许提供 `Function<Answer, Optional<String>>` 保存投影。
- `entity`、`chatResponse`、`chatResponseStream` 使用没有自动历史的 Client；需要保存时由顶层 `execute` 的 `Function<R, Optional<String>>` 决定保存文本。非终结的原生响应流不能直接作为 `execute` 的结果提交，必须先正常完成并形成认可的聚合结果。
- 跨多个模型或非模型业务函数仍可取得一次 Snapshot、编排业务、按同一版本提交一次。保留现役 `execute(Key, UUID, String, Function<Snapshot,R>, Function<R,Optional<String>>)`，不另造 run 同义入口。空投影跳过保存。
- 顶层 `execute` 与内部 Client 的自动历史禁止重复承担同一轮保存；显式顶层编排使用无自动历史的内部 Client。历史管理的 create/recent/history/find/delete 继续由 Store 提供。

本节定义能力保留要求；是否完成由验收总表的 C01–C15 及实际行为证据判断，设计成立本身不代表验证通过。

## 4. 总体决策：保留调用对象，减少必经装配对象

### 4.1 一条普通创建路径与支持边界

```text
配置原生 ChatClient.Builder
    → factory.builder(id, nativeBuilder)
    → 声明工具、上下文与可选历史
    → build 得到 AgentClient
    → 使用 AgentRequest 调用
```

演进现有 Factory 与 Client，不另造 Assistant/Facade。目标 Builder 首先调用 Spring AI 2.0.2 公开的 `ChatClient.Builder.clone()` 取得独立容器配置，在该副本上安装组件，最终只构建一次正式 Client；构建后通过一次未执行的 `client.prompt()` 检查默认 Advisor。`prompt()` 不发起模型调用。

`clone()` 存在于 2.0.2 接口，但不代表深复制任意 Advisor、模型或 loader：这些策略对象可共享且必须可并发复用；请求可变状态仍按次创建。测试优先使用真实 Spring AI Builder 和可控 ChatModel，不用未配置的 Builder mock。自定义 Builder 必须返回非空、不同实例且配置容器隔离的 clone；自动装配只存在 ChatClient 时，其 `mutate()` 也必须返回有效 Builder，不能遇到 null 就静默跳过治理。

受管装配需要检查的 Advisor、消息槽均限定使用 `DefaultChatClient.DefaultChatClientRequestSpec` 的公开方法，与当前 PreparedRequestAssembly 的适配范围一致。自定义实现若不能提供这些可检视槽，在 build 时明确报不支持受管组合；不得反射访问 protected/private 字段、包私有 options/model，也不得仅因 mock 不完整而增加生产降级分支。低层原生执行入口继续供已有高级集成使用，不宣称任意 Spring AI 实现都可自动安装所有平台能力。

### 4.2 公开类型的去向（最终决策）

| 当前入口 | 目标处理 |
| --- | --- |
| `AgentClientFactory.create(AgentDefinition)` | 改为 `builder(...).build()`，迁完后删除旧入口 |
| `AgentDefinition` | 删除独立公开定义模型；Client 内持有不可变运行配置，Registry 直接注册完整 AgentClient，见第 8 节 |
| `AgentClient`、`AgentRequest` | 保留主要对象；Client 增加 `String id()`；Request 增加 `UUID turnId` 透传 |
| `AgentContextSupport.configure` | 安装集中到 `Builder.context(ContextBudgetAdvisor, ContextSectionSource...)`，迁完后删除 helper |
| `TaskAgentSupport.configure` | 改为提供 `ContextSectionSource stateSource()`，与其他来源一起传给一次 context，见 6.3 节 |
| `ConversationSupport.answer/answerStream` | 普通文本问答由构建时安装的历史扩展承接，迁完后删除重复包装 |
| `ConversationSupport.execute/request` | 保留高级顶层编排与快照转请求，不增加同义入口；不在普通入门路径使用 |
| `AgentRequestExecutor`、请求组装 | 保留基础设施；新增的文本历史窄扩展挂在 Executor 内部，见第 7 节 |
| `AgentRuntime`、Registry | Registry 改为返回完整 Client；复用同一 Client 的能力与受限子调用，不再重建缺少扩展的定义 |
| `AgentStreamExecution` | 保留事件与 toolsDrained 独立信号，明确与历史提交的顺序 |
| Web SSE | 留在 Web 模块，不把 HTTP 对象放进 Client |

Builder 只负责配置与安装，Executor 负责执行，会话模块负责持久化，业务负责领域结果与公开 DTO。

## 5. 拟议 API：用退款咨询说明

本节保留定稿时的目标 API 与退款样例，现已由实现、编译和行为测试承接。`ChatClient`、模型选项与 Advisor 基于本地 Spring AI 2.0.2；实际接法以知识库和源码为准。

### 5.1 创建一次

```java
AgentClient support = factory.builder(
        "support-persistent-policy",
        ChatClient.builder(model)
            .defaultSystem("根据授权可见的退款政策回答，结论必须标注来源。")
            .defaultOptions(modelOptions))
    .context(budget)
    .advisors(authorizedRagAdvisor)
    .evidencePolicy(verifiedCitationPolicy)
    .apply(ConversationSupport.history(historyStore, "customer-support", 2))
    .build();
```

- `modelOptions` 为 `ChatOptions.Builder<?>` 或对应供应商 Builder；`budget` 为现役 `ContextBudgetAdvisor`，不是只有数值的 ContextBudget。输出参数与预算冲突在请求期检查，不能在 build 期宣称检查最终 maxTokens。
- `authorizedRagAdvisor` 在本次执行中取得可信身份，不捕获创建时的用户。RAG 仍使用原生 Advisor；工具仍使用显式 resolver。
- 历史配置函数的拟议签名为 `static Consumer<AgentClientFactory.Builder> history(ConversationHistoryStore store, String namespace, int recentTurns)`；另有同名重载增加 `Function<AgentClient.Answer, Optional<String>> projection`。默认仅保存非空且未 BLOCKED 的 Answer；自定义投影也不能绕过 BLOCKED/空回答保护。
- namespace 必须显式给出，与 Store 的 `create/recent/history/find/delete` 使用同一四元 Key。它来自业务静态配置，不从 agentId 推断，也不直接接受请求体覆盖。多个助手可以共享同一业务 namespace。
- `.apply(...)` 是构建期 Consumer，不是运行时插件引擎。没有安装 history 时，conversationId 只做执行关联。
- 拟议 `Builder.evidencePolicy(EvidencePolicy)` 将 `verifiedCitationPolicy` 固定在 Client 的不可变配置中。该业务策略在 Executor 内对最终回答校验引用，失败直接抛异常；直接调用、流式和 Runtime 路由均执行同一策略，不要求传生命周期。公开层只做无状态 Answer → Reply 脱敏投影，见 9.1 节。

### 5.2 每次调用、Key 与 turnId

```java
UUID turnId = UUID.randomUUID();
AgentRequest request = AgentRequest.builder("我上周买的商品还能退吗？")
    .tenantId(caller.tenantId())
    .subjectId(caller.subjectId())
    .conversationId(conversationId)
    .turnId(turnId)
    .build();

AgentClient.Answer answer = support.answer(request);
// 选择流式时用 support.answerStream(request)，不要连续执行并保存同一轮。
```

退款引用校验已由构建时的证据策略承接，以上直接调用即受约束；业务公开返回值使用 9.1 节的无状态投影。caller 来自服务端认证，会话归属先校验。自动历史从静态 namespace 与本次 metadata 派生 `new Key(namespace, tenantId, subjectId, conversationId)`；安装本身不自动创建会话。

拟议 `AgentRequest.Builder.turnId(UUID)` 和 `AgentRequest.turnId(): UUID` 新增请求透传字段，不增加数据库字段。copy/bind/routeTo/materializeContext 必须保留该值；未安装历史时可以不提供。内部子调用不默认继承顶层 turnId 来自动保存；目标 Client 若安装自动历史，必须显式提供该子轮所需字段，否则在模型前拒绝。

**现役提交规则保持：同一 Key、同一 generation 中重复 turnId，一律抛 ConversationHistoryStore.Conflict，内容相同也不返回既有结果。** CAS 冲突和重复主键均不得静默成功。不确定是否已提交时，先使用 `store.find(key, observedGeneration, turnId)` 对账；同一业务轮次重试保留该 ID 以避免多写，不能把重试理解为保证幂等成功或保证不重复调用模型。新业务轮次使用新 UUID。

需要 SSE 时使用 Web 适配器；需要受管工具退出信号时使用 `streamExecution(request)`。自动历史校验和重复订阅规则见 7.2、7.4 节。

### 5.3 最小助手

```java
AgentClient assistant = factory.builder("simple", chatClientBuilder).build();
AgentClient.Answer answer = assistant.answer(AgentRequest.of("解释一下退款流程"));
```

没有安装 RAG、历史或裁剪就不执行这些动作。禁止扫描容器后隐式安装所有能力。

## 6. 能力组合与校验边界

### 6.1 build 期和请求期各检查什么（R1 决策）

| 时点 | 明确检查 | 不作出的保证 |
| --- | --- | --- |
| build 前，平台 Builder 自有配置 | ID、参数非空、namespace/窗口合法性；context/history 重复安装；来源 ID 重复；本 Builder 声明的冲突 | 不读取原生 Builder 隐藏 options，不知道未来 configure/prepare 会加入什么 |
| build 后，一次 `prompt()` 的公开槽检查 | `getAdvisors()` 中外部默认项与平台安装项合并后的已知重复预算/上下文/工具循环、自动历史与 MemoryAdvisor 冲突、已知顺序违规 | 不调用 call/stream 探测配置；不触发模型；此时没有自动注册的 ToolCallingAdvisor，不按“未发现”判缺失 |
| 每次请求组装完成，进入 Advisor 链前 | configure、prepare、默认 Advisor 合并后的已知重复与顺序；动态 MessageChatMemoryAdvisor 与自动历史冲突；要求的受管组件未被删改 | 不能提前保证未知自定义 Advisor 在链中不会继续改写请求 |
| 最终预算 Advisor，每次模型调用前 | 已由 Spring AI 合并的 Prompt options、maxTokens 合法且不超 reservedOutputTokens；完整输入与显式裁剪后再计数 | 不将 build 期校验冒充最终 maxTokens 校验；不通过反射求值自定义供应商内部配置 |

实现使用 DefaultChatClientRequestSpec 的公开 getter，不反射侵入 Spring AI。重复安装先报错，不用按实例去重掩盖同一职责的重复配置。对纯追加的普通业务 Advisor 保留原生组合，不宣称可推断任意自定义实现的全部行为。

自动历史与任何已知 `MemoryAdvisor` 同时安装均拒绝，避免无法证明的双重读写；仅设置 memoryConversationId 不等于安装记忆，因此字段本身不触发冲突。`AgentConversations.request` 动态追加 MemoryAdvisor 的冲突只能在请求组装时发现。自定义 Advisor 若内部再次加入历史，应用负责遵守单一历史写入契约，框架不能靠反射发现它。

### 6.2 context 签名与 Ordered 顺序（R8 决策）

```java
AgentClientFactory.Builder context(
    ContextBudgetAdvisor budget, ContextSectionSource... sources);
AgentClientFactory.Builder advisors(Advisor... advisors);
AgentClientFactory.Builder apply(Consumer<AgentClientFactory.Builder> customizer);
```

context 只调用一次，直接接收已配置 estimator、decisionObserver、可选 overflowReducer 的现役 ContextBudgetAdvisor。sources 可以为空；需要多种来源时一次传全。保留模型选项和普通 Advisor 在原生 Builder 上配置的能力；平台 advisors 同样是追加普通 Advisor，不改变 getOrder，也不根据链式书写顺序编排。context 是平台受管工具循环/上下文/预算的唯一安装入口，不在两个 Builder 分别重复配置这些内置职责。

.context 即使没有工具也安装现役组合的 ToolCallingAdvisor、ManagedToolLoopAdvisor、ContextAssemblyAdvisor 和预算；没有可调用工具时工具循环不执行工具，但无论初次请求还是后续工具轮次都采用统一装配。Planner 可以继续仅通过原生 ContextBudgetAdvisor 做预算；只有需要统一来源装配或工具循环时才选择 context，不强迫所有业务安装全部组合。

请求方向按 Ordered 数值从小到大执行，响应反向回卷。固定并测试以下关系：

| 组件 | 现役顺序/目标约束 |
| --- | --- |
| ManagedToolsAdvisor | Integer.MIN_VALUE + 100，先安装本轮受管工具 |
| ToolCallingAdvisor | Ordered.HIGHEST_PRECEDENCE + 300（2.0.2 DEFAULT_ORDER） |
| ManagedToolLoopAdvisor | ToolCallingAdvisor.DEFAULT_ORDER + 1 |
| 原生记忆、RAG 和其他会修改最终消息的业务 Advisor | 在需要每轮参与时置于工具循环之后、ContextAssemblyAdvisor 之前；RetrievalAugmentationAdvisor 默认 0，符合该区间 |
| ContextAssemblyAdvisor | Integer.MAX_VALUE - 150 |
| ContextBudgetAdvisor | Integer.MAX_VALUE - 100，最后检查完整业务输入 |

.context 管理的 ToolCallingAdvisor 使用上述默认顺序，不隐式接管自定义 ToolAdvisor 的替代实现；已知双循环或不满足关系时明确失败，需业务改用清晰的高级原生装配路径。只有一份原生工具循环：2.0.2 在 call/stream 构建链时仅当没有 ToolAdvisor 才自动注册，平台显式安装后不得再加第二份。Spring AI 链的模型终端在预算之后。

检查内置/已知组件关系；未知自定义 Advisor 如果修改消息，应由应用配置在预算之前并以行为测试保证。数值相同不作为固定先后保证；不自动修改第三方 order。不能仅凭方法书写先后承诺 RAG、历史与预算顺序。

### 6.3 TaskAgentSupport 的迁移（R6 决策）

TaskAgentSupport 新增 `ContextSectionSource stateSource()`，把当前 configure 内构造的 task-state 来源移入该方法，保留每轮 load、projection、slot.refresh 和 supportIdentity 检查。Builder 用法为：

```java
factory.builder("booking", nativeBuilder)
    .context(budget, taskAgent.stateSource(), extraSource)
    .build();
```

stateSource 只返回来源，不安装预算、不再调用 context、不创建请求状态。业务额外来源一起传入，故不会触发重复预算；重复 task-state ID 应明确报错。TaskAgentSupport.request 和工具状态访问契约保留，Booking/Legal 同步迁移。删除 configure 与 AgentContextSupport 时同步修改 ContextAssemblyAdvisor 中“via AgentContextSupport”的错误提示，改为描述缺少受管工具循环的约束，并更新测试。

### 6.4 各模块边界

上下文与预算在调用前/工具循环内生效；权限仍由应用可信身份、检索授权、工具授权及下游 ACL 承担。ChatMemory 保留独立 ID 与读清接口；跨会话记忆仍是显式来源与业务存储。知识切片和发布、业务查询目录/固定计划、MCP 凭据与资源治理、任务租约审批恢复保留各自模块。SSE 仍是 Web 交付协议。没有因安装 Builder 就新增内置长期记忆算法、隐式知识发布或 provider 故障切换。

## 7. 执行与提交契约（R3、R8 决策）

### 7.1 扩展放在 Executor 内部

**自动历史扩展纳入 AgentRequestExecutor 的同一次受管执行，读历史、结果投影与提交都受本次 executionTimeout、父期限和执行作用域约束。** 不在 executor 返回的 Flux 外包一层提交，也不把它当普通 lifecycle.onComplete 的回调插入。

spring-ai 只定义窄扩展，不依赖 ConversationHistoryStore。拟议最小契约如下，属于高级安装接口，普通业务通过 ConversationSupport.history 安装：

```java
interface AgentAnswerHistory {
    void validate(AgentRequest request); // 纯字段校验，不访问数据库
    Session open(AgentRequest request, AgentPreparationContext control);
    interface Session {
        List<Message> messages();
        void commit(AgentClient.Answer answer, AgentPreparationContext control);
    }
}
```

Builder 提供一次性 `answerHistory(AgentAnswerHistory)` 安装点；history Consumer 实现 validate、open 和 Session。open 在每次执行中读一个 Snapshot；Session 持有该次 Key、version、原始 question、turnId 和历史消息。commit 先应用保存规则与投影，Optional.empty 时跳过写入，否则按该版本 append。它不包含任意步骤注册、反射扫描或通用流程引擎。

Client 只共享不可变运行配置与可并发策略；Session、证据、资源、生命周期和提交状态按次创建。History.validate 在静态 Client 入口同步执行；资源申请放在执行开始后，不在 Builder 或字段校验中做 I/O。

### 7.2 组装顺序与入口校验

正常调用按以下顺序实施并测试：

1. 调用 AgentClient.answer/answerStream/streamExecution 时先执行现役问题、ID、scope 校验，再同步校验自动历史所需 tenantId、subjectId、conversationId、UUID turnId。禁止为了 history 把这类字段错误全部延迟到订阅后。streamExecution 原先主要在订阅期校验，本方案明确加强为创建句柄即校验静态字段；它仍不启动 I/O。
2. 每次实际执行/订阅 materializeContext，创建本次受管 context 与生命周期；onStart 后 open 历史 Session。缺失数据库会话的 NotFound 是受管执行错误，不属于同步纯字段校验，也不自动 create。
3. 保留现役 preparation 先求值的语义：request.prepare(execution) 执行并触发 onPrepared；其结果暂存。然后创建原生 prompt，使用原始 request.message 作为基础 user，执行 request.configure，再应用 preparation 的 system/user/options/advisors 替换，追加图片并设置记忆参数、工具上下文和受管工具。
4. 在这些步骤之后、进入 Advisor 链之前，将 Session 的历史消息按近期轮次正序一次性前置到默认/显式 messages 列表。列表顺序是“历史 User/Assistant 对 → 原有显式 messages”，当前 User 槽仍放在这些消息之后；system 槽保持原生位置。prepare 不获得清空 Session 的权限，不能因替换 user 槽就丢掉历史。请求 configure 自带的消息继续保留，业务不得重复填入同一历史窗口。
5. 执行 6.1 节的请求期已知冲突检查，再进入按 Ordered 排列的 RAG/上下文/预算链。原生记忆动态冲突在这里拦截；不声称此检查发生在 prepare I/O 或历史读取之前。

无论 prepare 或 RAG 如何改写当前 UserMessage，提交的 question 始终为原始 `request.message()`；历史不保存拼接资料后的 prompt。History Snapshot 不跨重订阅共享。

Runtime 的动态目标只有解析后才知道是否安装历史：通用问题/agentId/scope 在 Runtime 调用时校验，目标特有字段在路由解析后、Client open/模型之前校验。同步 Runtime 方法向调用方抛出，流式 Runtime 在订阅后返回受控错误；不承诺未知动态助手的全部校验都在返回 Flux 前完成。

### 7.3 终结时序：持有结果，提交后再交付成功

**当前事实：** AgentClient.answerStream 先产生 Complete，Executor 的 doOnNext(scope::result) 后将其交付下游，Flux.usingWhen 的 asyncComplete 才调用 prepareCompletion、scope.complete 和 completeResources，最后 observeTermination 记录成功。外层 ConversationSupport 可暂存 Complete 再提交，却不能修改内部已经成功的生命周期与指标。这是需要改掉的执行契约，不是现有实现已经具备的保证。

**目标决策：** Executor 内部增加受控终结阶段，Client 的最终 Answer/Complete 先作为候选结果持有，Start/Delta 仍可转发。通过明确的内部文本完成适配传递候选，不对任意 T 做反射或猜测“最后一项就是 Complete”。同步结果也等同一个终结阶段结束后才返回；原生响应流仍逐项触发 onResult 并交付，不缓存整条原生流。

```text
onStart → 历史 open → prepare/onPrepared → 请求组装 → 模型/工具执行
    → 转换、证据策略（含退款引用校验）、最终候选 Answer、可选 onResult(Answer)
    → 根执行关闭受管工具入口并等待已进入的同步回调退出
    → preparation.prepareCompletion() 释放准备资源
    → 确认 deadline/取消状态，Session.commit（含历史保存投影）
    → lifecycle.onComplete()、lifecycle.close()
    → context.completeResources() 完成终止通知
    → 记录一次最终 Outcome / 结束执行观测
    → 交付同步结果或一个成功 Complete，再正常结束流
```

没有历史、没有用户生命周期时跳过对应阶段，但文本成功 Complete 仍遵守必要清理后交付的规则。原生/结构化入口采用相同清理与指标原则，没有自动历史提交。根 tools gate 的关闭与等待发生在模型工作结束后，不通过 context.end 提前取消后续提交；子执行不能关闭或等待其继承的父 tools gate，避免父工具回调内调用子 Agent 发生自等待。

**选择历史提交在 onComplete 之前。** 这是对原 7.3 节“成功钩子先于历史提交”的修正：否则历史 Conflict 时，onComplete 已执行或 scope 已结束，无法再一致报告 onError。具体失败契约：

| 失败位置 | 回调与历史 | 对外交付与指标 |
| --- | --- | --- |
| 模型、转换、证据/引用策略、可选 onResult、prepareCompletion、历史投影或 append 失败 | 不调用 onComplete；onError 与 close 各至多一次，准备资源异常清理；提交未成功时无本轮历史 | 不交付成功 Complete/同步结果；失败为 FAILED，TimeoutException 为 TIMED_OUT |
| 历史已提交，onComplete 或其 close 抛异常 | 不回滚历史；允许“onComplete 已进入但失败 → onError”，close 不重复；异常保留为主因 | 不交付成功 Complete；FAILED/TIMED_OUT，以 find 对账 |
| 历史已提交，completeResources 的终止通知失败 | scope 可能已正常关闭，不再次对已结束生命周期补发 onError；按现役至多一次终态规则收尾，记录安全诊断 | FAILED，无成功 Complete；历史保留，不谎称失败全部可回滚 |
| 网络交付在终结成功后失败 | Executor 成功结果不因下游编码/网络再次记为失败；不重复调用执行生命周期 | 保留 SUCCEEDED/BLOCKED 观测，交付层独立记录失败，历史可查询 |

prepareCompletion 失败仍保证不调用 onComplete、不写历史。保留“onComplete/close 自身失败可转失败”的现役能力，因此不能同时承诺“所有回调失败都不保存”与“历史失败从不在 onComplete 后发生”。本方案优先保证历史失败属于同一执行，并明确已提交后的失败边界。原始异常用于内部诊断，对外沿用安全异常映射。

Outcome 只终结一次，不能先 SUCCEEDED 再 FAILED；BLOCKED 是策略结果而非异常，正常清理后可交付带 BLOCKED 的 Complete，默认不保存历史，指标为 BLOCKED。退款场景另按异常处理，见 9.1 节。传输层 SSE 映射失败不冒充 Executor 内部失败。

### 7.4 executionTimeout、取消与 toolsDrained

executionTimeout 使用同一绝对期限，从受管执行开始覆盖 onStart、历史读取、prepare、模型/工具、结果回调、prepareCompletion、历史提交、onComplete/close 和必要终止清理；父期限/scope 取更严者，不为历史另起完整 timeout。不包含排队前尚未进入本次执行的时间、Runtime 独立 registryLookupTimeout 或 HTTP 序列化/网络传输。

现役只在 executionSource 上施加的计时器必须扩展到持有候选和正常终结阶段；以相同 deadline 约束，不能只给模型 Flux 加 timeout。streamIdleTimeout 继续约束模型内容阶段的静默等待，不能把“正在提交但无 Delta”误当模型空闲；终结阶段受 executionTimeout 约束。过期先以单一终态协调器确认为 TIMED_OUT，再取消上游并封闭新工作/提交入口，防止 timeout 引起的上游 cancel 被 doFinally 误记为 CANCELLED。用户主动取消且生命周期尚未结束时调用 onCancel/close、Outcome 为 CANCELLED；若 scope 已完成则不重复回调，不再补成功终态。清理在终止后继续尽力完成，不延长业务成功期限；迟到的阻塞回调不得翻转 Outcome。

同步 JDBC 不能仅凭 Reactor 取消保证中断或回滚。提交前检查剩余时间，存储适配在可用时设置不超过剩余时间的查询/事务超时；若 append 已进入数据库提交，取消/超时可能与提交成功竞态。不得承诺跨网络与数据库的原子取消；历史结果以 Key/generation/turnId 查询对账，不自动重跑副作用。上表“未提交不保存”限于确定尚未成功的阶段，不包括不确定提交。

对根 streamExecution：toolsDrained 在工具入口关闭且所有已进入的受管同步工具退出时完成，正常路径先于自动历史 commit；它不等待历史、生命周期或远端后台工作。提交失败时工具信号仍可完成；取消时先封闭 gate，再等待已进入工具退出，不能等待排空后才响应取消。单句柄只允许订阅一次。普通 answerStream 每次订阅重新 open 快照；同一 turnId 第二次实际提交一律 Conflict（并发时可能先发生版本冲突），不自动回放第一次结果，也不保证第二次模型零调用。

Delta 可以先到达用户，最终校验或提交失败则仅返回错误、不发成功 Complete。需要任何未校验文本都不可见的业务，应缓冲后交付或使用同步接口。安装自动文本历史的 Client 调用 entity/chatResponse/chatResponseStream 在进入模型前拒绝组合，投影统一走 3.3 节保留的顶层 execute，不给核心 Client 添加历史泛型重载。

### 7.5 顶层 execute 的观测边界

保留的显式 execute 仍是会话模块的“读取 Snapshot → 任意业务函数 → Optional 投影 → append”，其内部 Client 不安装自动历史。业务代码需要跨调用保存一次时明确选择这一层。内部 Agent 的生命周期、Metrics 和 executionTimeout 只覆盖各次 Agent 执行，不包括顶层 execute 的最终保存；后者的冲突由顶层业务报告，不能重新标记已经结束的内部执行。整单期限或观测由业务/已有执行作用域承担，本次不把任意业务函数伪装为一个 Agent 生命周期。与自动历史的 Executor 内提交属于两个明确场景，不保留两套普通问答入口。

## 8. 多助手路由与自动配置（R5 决策）

### 8.1 注册完整 Client，删除独立 Definition

选择更少对象的方案：`AgentRegistry.find(String id)` 与 `find(String id, AgentToolRequest request)` 均改为 `Optional<AgentClient>`；Client 增加 `String id()`。MutableAgentRegistry.register/replace 接收 AgentClient，继续重复注册拒绝、显式 replace、remove 语义。删除 AgentDefinition 及其 Bean 收集路径，不保留另一种同时可执行的公开定义。

AgentClient 自身持有不可变运行配置、原生 ChatClient、可选 history 扩展及共享 Executor。Runtime 解析后直接使用选中的 Client 并传受控 parent/childInvoker，不调用已移除的 factory.create，不丢失历史、context、tools 或 evidence。Runtime 校验 resolved.id 与路由目标一致；执行关联元数据继续 bind。运行中请求持有自己的 Client 引用和 Session，replace 不修改已开始的请求。

动态 Registry 可以注入 Factory，按可信请求构建、复用或按业务版本缓存完整 Client；不要求所有变体是 Bean。缓存与热更新由应用负责，不得缓存某个用户的 Session、连接或凭据。无缓存时每次构建也必须通过相同安装/校验路径。

### 8.2 无环装配链与默认助手

按以下顺序拆分自动配置条件，并用 ApplicationContextRunner 固定：

1. 基础设施先装配 properties、Executor、Factory。Factory 仅依赖 Executor 与配置，不依赖 Registry/Runtime/AgentClient。
2. 默认原生 ChatClient 配置只检查没有现成 ChatClient 且存在单候选 ChatClient.Builder；使用 `builder.clone()` 的隔离副本构建。应用是否提供 AgentClient 或 AgentRegistry 不影响这一步。原生 Client 可独立供 NativeAgentService 等低层业务注入；不要求应用为已有消费方增加迁移接线。
3. 默认 AgentClient 配置只在没有应用 AgentClient/AgentRegistry、Factory 可用且存在单候选 ChatClient 时创建 ID=default，调用 `factory.builder("default", client.mutate())`。仅有现成 ChatClient 而无 Builder 的场景因此仍成立。单候选遵守 Spring 的唯一 Bean/明确 primary 规则；多个无主候选不猜测。
4. 默认 MutableAgentRegistry 在没有业务 AgentRegistry 时，从 `ObjectProvider<AgentClient>` 收集已构建 Client 并 register；即使没有 Client 也可为空。收集在基础/默认助手配置之后执行，不在 Factory 或默认 Client 创建时反向解析 Registry。
5. Runtime 在 Registry 与必要执行配置存在时创建，无需依赖 Factory 来重建 Client。默认 Client、用户 Client 都不得依赖 Runtime/Registry 来完成自身构建；需要动态选目标的动作放到请求执行期，避免构造环。

现役自动配置的一块类需按以上依赖拆分/排序，不把同一个方法的类型条件交叉读取当作已解决循环。“无应用 AgentClient/AgentRegistry”仅用于步骤 3 的 default AgentClient 退让，不用于步骤 2 的原生 ChatClient。业务自带 Registry 时，步骤 4 的默认 Registry 仍按同类型缺失条件退让；应用显式 Client 由业务 Registry 自行注册或解析，不被平台再次合并。

| 应用提供什么 | 目标行为 |
| --- | --- |
| 仅有效原生 Builder 与执行基础设施 | 创建原生 ChatClient、default AgentClient、默认 Registry 和 Runtime |
| 单个原生 ChatClient，无 Builder | 通过 mutate 构建 default；非空且可隔离的 Builder 是实现要求 |
| 多个原生 ChatClient，无唯一主候选 | 不创建猜测的 default；Factory 保留，应用明确 builder 绑定 |
| 一个或多个应用 AgentClient | 不追加 default AgentClient；默认 Registry 收集完整 Client；重复 ID 启动失败；原生 ChatClient 仍独立按步骤 2 装配 |
| 业务 AgentRegistry | 不自动追加 default AgentClient 或默认 Registry；Runtime 使用业务 Registry；原生 ChatClient 仍独立按步骤 2 装配 |
| 没有模型/原生 Client/Builder | 可有基础设施与空目录，但不制造不可调用的默认助手 |

`agent.system-prompt` 只用于平台从 Builder 创建默认原生 ChatClient；不覆盖应用已提供 ChatClient 的 system，也不影响业务 factory.builder。默认 resolver/EvidencePolicy Bean 显式传给自动 default；业务 Builder 默认无工具并使用本地默认来源策略，只有显式配置才采用某个业务策略 Bean。Executor 的平台级 limits、ToolResultPolicy、Metrics 等共享治理仍生效，不能误读为业务 Builder 绕开平台限制。

只给 ChatClient mock 而不配置 mutate/prompt 的测试应改用真实 Client 或完整契约替身，不增加静默降级。必须覆盖单 Client 无 Builder、自定义 Executor 无 ObjectMapper、用户多 Client/多 AgentClient、重复 ID、自定义 Registry、路由自动历史与动态变体保真等现役能力。另验证“业务 AgentClient + 单候选 Builder”和“业务 Registry + 单候选 Builder”均仍创建原生 ChatClient，前者应保持 NativeAgentService 的 ChatClient 依赖可注入；已有原生 Client 不被替换，多个无主 Builder 不被猜测为单候选。

## 9. 先用两个真实样例检验方案

### 9.1 客服：构建期固定引用策略，公开层无状态投影（R4 决策）

迁移 [PersistentSupportConversation.java](../../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java) 时，保留 namespace=customer-support、agentId=support-persistent-policy 及公开 CustomerSupportAgent.Reply 协议。

**引用校验属于退款 Client 的稳定能力，构建时通过 `.evidencePolicy(verifiedCitationPolicy)` 安装；不放在每次调用的 AgentExecutionLifecycle.onResult 中。** verifiedCitationPolicy 是样例/业务提供的 EvidencePolicy，实现现役 `evaluate(String answer, EvidenceTrace trace, String executionId)`：先按来源记录策略形成 Answer，再检查 BLOCKED 及真实引用是否 grounded；缺失引用、非法/越界编号或 BLOCKED 一律直接抛出安全可映射的业务异常，不返回 BLOCKED Complete。策略无每轮可变字段，只依赖本次传入的文本、trace 和 executionId。

引用编号必须按成功 RetrievalSource 的实际 citationIndex metadata 核对，不能用来源数量假定编号连续。`CitationVerifier.verify(Answer)` 供策略作有效性判定，`CitationVerifier.referencedSources(Answer)` 供已认可 Answer 按首次引用顺序选择来源，两者复用编号解析与来源索引逻辑。公开投影不再调用 project 或再次判断 isGrounded/BLOCKED；它只选来源并映射公开字段，不增加策略判定或缓存验证结果。

直接 `support.answer(request)`、answerStream、streamExecution 以及 Runtime 路由选中的同一 Client，都必须在 Executor 内完成这份策略，先于可选 onResult、历史保存投影和 commit。源码现有 finish 在 answerOverride 非空时提前返回，会跳过 evaluate；迁移时退款 Client 的 override 候选也必须经过这份策略，不能把该早退当作豁免。此要求列入 R4 的行为测试，不以“已设置 evidencePolicy”代替实际调用断言。

公开层保留一个纯函数 `Answer → CustomerSupportAgent.Reply`：从已认可 Answer 提取 answer，以及实际引用来源的 sourceId/title 等现役公开字段；不交付原始 EvidenceRecord 或内部 metadata。同步方法对 `support.answer(request)` 的返回值作该投影，流式 PublicEvents 只在收到 Complete 时对其中 Answer 作同一投影。mapper 可复用且无可变 Reply 容器，不要求调用方编写 Flux.defer、每轮生命周期 supplier 或重复标量校验；入口校验和重订阅隔离仍由 Client/Executor 按第 7 节负责。

历史默认投影只保存策略认可的 Answer.answer，不调用公开 Reply 投影。策略异常由同一 Executor 记录 Outcome.FAILED、按生命周期规则走 onError，不调用 onComplete，不写历史；同步沿用安全错误映射，SSE 发 event:error 且无 event:complete。有效回答按 7.3 节在历史提交及必要清理成功后交付 Complete；公开 DTO 投影属于交付层，其失败不翻转已终结的执行指标。Delta 的提前可见性仍按 7.4 节约定，不因引用策略就宣称整段文本已被预先验证。

验收必须不传自定义生命周期，分别覆盖直接 answer、answerStream/streamExecution 与 Runtime 同步/流式路由：伪造、缺失引用均失败且无历史/成功 Complete，override 不绕过策略；有效最终候选的策略与引用有效性判定各执行一次；公开投影可重复调用且不重新校验，JSON 仅含公开字段和实际引用来源。其他业务显式选择返回 BLOCKED 的 EvidencePolicy 仍保留 BLOCKED Complete 与 Outcome.BLOCKED，本次只固定退款 Client 的异常契约。

### 9.2 MDS：验证简化没有破坏业务编排

核对位置：[MdsAssistant.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java)，61–89、102–118 行；[MdsKnowledgeQa.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeQa.java)，67–100、118–151 行。

MDS 不是“一个 Client 加所有开关”的场景：Planner 生成结构化提案，Java 按意图执行受控分支，知识问答使用另一个 Client。它们的历史都服务于同一轮业务，不能每个内部模型调用各自保存一轮用户问答。

迁移只收敛 Planner 和知识问答的创建入口；默认继续由 MDS 顶层业务负责会话读写、授权、提案处理和最终保存。内部 Client 接收显式传入的历史，不安装自动历史写入。MDS 自身保留周期、清空与并发规则不在本次改造中强行合并。

知识发布仍独立于提问。MDS 的 SSE 结果事件也不因此变为模型 token Delta。

## 10. 分步实施与退出条件

每一步先固定外部可观察行为，再修改结构，验证通过后继续。已有未提交改动保留并与本任务范围区分。

| 步骤 | 变更内容 | 退出条件 |
| --- | --- | --- |
| 1. 固定现役行为 | 运行基线；补足现役 API 的图片传递、历史冲突、生命周期与资源顺序等特征测试，记录当前时序及目标调整 | 已有合理行为保护网为绿；已发现缺陷与批准的目标时序变化单列，不用不存在的方法制造假测试失败 |
| 2. 收敛创建 | 为目标 API 先加最小可编译签名骨架；让行为测试实际红，再实现转绿；集中配置、context、TaskAgentSupport.stateSource | 编译错误只算 API 草案检查，不算 JUnit 红；真实行为失败/转绿证据齐备，默认不安装未声明能力 |
| 3. 收敛会话接入 | 同样先编译骨架，再固定失败行为；实现 Executor 内窄扩展与终结状态、history、保留 execute；迁移客服 | R3 目标时序与 Metrics/timeout、CAS、UUID/namespace、不可绕过的构建期引用策略与无状态公开投影均通过；普通文本调用无快照接线 |
| 4. 路由与复杂样例 | Registry 改为完整 Client、删除 Definition、闭合条件装配；迁移 MDS、Booking、Legal 等入口 | ID、可信身份、子调用限制、工具退出和任务恢复行为不回退；MDS 不重复保存 |
| 5. 删除与文档 | 删除 create、Definition、旧 configure 和重复文本包装入口；保留 execute/request 高级职责并迁移调用方；更新站点正文与示例 | 只有一条普通推荐装配路径；无兼容别名、死代码或旧示例；全量相关验证通过 |

各步是局部实施顺序，不是长期保留新旧接口的理由。最终交付必须完成受影响调用方迁移和旧入口移除；本 spec 不授权提交、推送、部署或业务数据库迁移。

## 11. 行为验收清单

实现时使用可控 ChatModel、检索器、工具和历史存储，断言调用次数、实际消息、存储结果与终态，避免只测试方法委托。

1. **最小接入：** 无 Definition、无外层 ConversationSupport 的创建和调用示例能够编译运行。
2. **按需安装：** 未安装的历史、RAG、裁剪没有执行；两个助手的配置相互隔离，工具不全容器扫描。
3. **同步与流式一致：** 相同输入下采用相同身份、历史、检索和预算规则；事件语义保持一致。
4. **预算：** RAG 与历史加入后的完整输入参与检查；工具循环追加消息后的模型调用仍受检查；裁剪后重计数，仍超限不调用下一次模型；当前问题保留。
5. **权限：** 不同可信用户看不到彼此历史、检索资料或工具权限；伪造请求体中的身份不能替换服务端认证身份。
6. **结果校验：** 无依据、引用错误或结构化转换失败按策略返回拒绝或失败，不保存未经认可的结果；退款 Client 在不传生命周期的直接调用、流式、Runtime 路由与 override 路径也执行构建期引用策略，公开投影无状态且不承担校验。
7. **提交顺序：** 按 7.3 节同时断言回调、历史、指标和交付顺序；提交失败/CAS 冲突不调用 onComplete、不发成功终态；已提交后回调或清理失败明确保留历史并报告失败。
8. **取消和资源：** 按 7.4 节检查绝对 executionTimeout 覆盖终结、streamIdleTimeout 只约束内容阶段；提交前取消不保存半轮，提交中不确定性可对账；toolsDrained 不等待历史或假称远端撤销。
9. **重复提交与并发：** 同 Key/generation 的重复 turnId 内容相同或不同均 Conflict；以 store.find 对账；不同轮次竞争按 CAS 处理，不宣称模型和外部操作恰好一次。
10. **组合冲突：** 重复内置预算、重复历史管理和缺少会话必需字段明确失败；原生记忆和自动历史重复注入的已知组合得到拒绝。
11. **高级入口：** 原生响应、entity、自定义 preparation、运行级生命周期、动态路由及受限子调用仍可使用，且遵守相同执行治理。
12. **真实样例：** 客服接入减少必经类型；MDS 保留顶层保存一次；Booking/Legal 的租约、审批和恢复测试继续通过。
13. **高级历史组合：** 任意业务结果的投影、空投影跳过保存、快照参与多个内部调用及最终只提交一次均有明确接法；重复 turnId 不得因重构而由当前冲突拒绝变成静默成功。
14. **多模态与 MCP：** PNG/JPEG 仍实际进入模型消息；MCP 仍按执行取得凭据，准备失败和取消不泄漏连接或扩大工具范围。
15. **完整能力核对：** 以 3.3 节和现役九类场景清单逐项记录承接入口与验证结果；未覆盖项不能记为已验证保留。本次不修改的独立模块也要识别因入口迁移产生的调用影响。

完成标准不是“多了一个能运行的 Builder”，而是：业务能用一处配置表达能力、用一处调用发起问答，被替代的必经包装已移除，执行与持久化的关键保证仍由行为测试证明。

## 12. 重构验收门禁（实施必过）

本节将第 3.3 节能力保留目标、第 10 节实施步骤和第 11 节行为清单转为退出条件。门禁用于本次组合入口重构，不能以“新 Builder 能运行”“编译通过”或“已有测试曾经通过”替代。

### 12.1 状态、顺序与阻断规则

- 状态只使用 `PENDING`、`PASS`、`FAIL`、`BLOCKED`。未运行是 PENDING；缺环境或工具而无法验证是 BLOCKED；断言或构建失败是 FAIL。只有证据齐全才能记为 PASS。
- G0、G1 在重构前完成；G2、G3 对每个实施步骤分别完成；G4 至 G7 在最终交付状态完成。已通过的门禁若受到后续改动影响，必须重新验证。
- 任一必过门禁不是 PASS，不能宣布本次重构完成。局部步骤可以继续诊断和修复，但不能越过未满足的能力承接条件删除旧入口。
- 不得删除或跳过失败用例、放宽权限/预算/版本断言、减少场景清单、忽略测试失败来获得通过。因旧接口删除而迁移测试时，保留原行为断言，记录原测试与新测试的对应关系。
- 基线失败要记录根因和归属；原有失败不算本次新回归，也不能算通过。相关基线无法建立时，先解决或补足等价的确定性验证，不以“原来就失败”豁免最终门禁。
- 发现确实不合理的旧行为时，先在 spec 记录旧行为、目标行为、理由和影响，再调整测试；不得以重构名义静默改变业务可观察行为。

### 12.2 必过门禁表

| ID | 门禁 | 必须提供的证据 | PASS 条件 | 定稿时状态 |
| --- | --- | --- | --- | --- |
| G0 | 固定重构前基线 | 起点 HEAD、已有工作区差异与未跟踪文件快照、工具版本、九类场景当轮报告、已知问题清单 | 基线可定位和复现；明确哪些改动早于本次重构；失败逐项有归属 | PENDING |
| G1 | 能力与行为承接完整 | 第 3.3 节每项能力的旧入口、新入口、实际测试文件/方法、对应断言和变更分类 | 每项都有明确去向；接口变更与行为变更区分；独立模块有影响分析；没有用“保持不动”代替核对 | PENDING |
| G2 | 每步先固定行为 | 本步受影响行为的测试清单；新增缺口测试的失败原因与修复后结果；复用已有测试的依据 | 目标 API 最小可编译后有有效行为失败证据，编译错误不充当 JUnit 红；纯结构调整可复用足够的现有测试；测试实际观察输入、结果或副作用 | PENDING |
| G3 | 每步局部回归 | 本步受影响模块及调用方的构建、格式与定向测试报告；真实样例执行记录 | 创建、会话、路由等各步相关检查通过；未解决的新失败不带入下一步完成状态 | PENDING |
| G4 | 关键失败与并发契约 | 12.3 节每类风险的测试与当轮报告，含错误路径上的调用次数、存储和事件断言 | 所有适用风险均验证通过；并发测试通过受控同步制造竞态，不依赖偶然 sleep | PENDING |
| G5 | 最终完整回归 | 最终代码状态上的九类场景报告、受影响模块及调用方 Maven verify、场景清单外补充测试报告 | 报告完整且属于当轮；目标套件无漏跑、零用例、失败、错误或跳过；无新增构建/格式错误 | PENDING |
| G6 | 简化结果与旧入口清除 | 简单问答、客服、MDS 的可编译接法；旧符号与路径检索记录；差异审阅；复杂度、重复和定向变异检查记录 | 普通接入只需一处配置和一次 Client 调用；被替代入口迁移完；保留的 execute/request 有明确高级职责；无兼容别名、重复执行实现或失效引用；工具证据或 12.3 受控替代齐备 | PENDING |
| G7 | 文档与证据交付 | 站点更新与相关构建检查、UTF-8 检查、差异检查、能力承接矩阵最终状态和验收结论 | 文档对应现役代码；检查通过；G0–G6 均 PASS；没有未验证能力被记为已保留 | PENDING |

上表保留设计定稿时的 PENDING 快照；当前 G0–G7 均 PASS，证据只在验收总表维护。本文保留门禁定义，文档链接与编码检查不能替代实现验收。

### 12.3 关键风险的最低断言

| 风险 | 至少验证什么 |
| --- | --- |
| 模型请求改变 | 比较实际送入可控模型的消息角色、内容、次序、图片和工具配置；允许运行 ID 等非业务字段不同，不要求逐字节相同 |
| 预算失效 | 历史/RAG 加入后检查完整输入；工具循环下一次调用也检查；超限不进入下一次模型；裁剪保留当前问题并重计数 |
| 权限与状态串用 | 两个可信主体、两个助手、并发调用和重复订阅的历史、上下文、凭据、工具选择分别隔离；拒绝时对应下游调用次数为零 |
| 错误结果被保存 | 引用无效、转换失败、被策略阻断及空投影按各自契约处理；退款策略在直接调用/路由/override 且不传生命周期时仍失败，历史写入次数为零；有效候选只校验一次，公开投影无状态；任意结果自定义投影仍可表达 |
| 历史提交与成功交付错序 | 用可控存储延迟或拒绝提交；提交完成前不得交付同步成功或 Complete；CAS/generation 冲突不误报成功；重复 turnId 保留现役冲突规则 |
| 取消与清理失败 | 提交前取消不保存半轮；准备失败、资源释放失败及模型失败验证生命周期；提交中取消、已提交但交付断连分别断言，不能假称全部回滚 |
| MCP 与工具退出 | 完成、失败、取消均释放本次连接；凭据按执行取得；toolsDrained 等待已进入的受管同步工具退出，不当作远端回滚信号 |
| 动态路由与子调用退化 | 按可信请求选择动态助手仍有效；子调用不扩大身份、期限或工具预算；有界协作与失败传播保留 |
| 顶层业务被拆成多次保存 | 自定义快照参与多个内部调用后只提交一次；MDS 保留顶层保存和授权；Booking/Legal 保留任务版本、租约、审批与恢复契约 |

测试采用可控模型、检索器、工具和存储，不以真实模型措辞是否一致判断框架等价。移除关键校验后测试应失败；对权限拒绝、预算停止、历史提交顺序与版本冲突等关键新增或修改分支，使用定向变异验证或记录可复现的校验破坏实验。临时破坏必须恢复，最终回归在恢复后的代码上运行。

复杂度与重复检查只检查本次变更及受影响逻辑，优先执行 ub-mode 的 crapper、dryer、mutator：新增或修改逻辑方法以 CRAP < 10 为目标，重复度 >= 0.8 的发现逐项消除或说明业务理由；不能机械拆分或削弱断言压低指标。

**R9 受控替代决策：G6 的目标是结构与关键断言有效，不强制某个外部二进制成为唯一证据。** 只有工具确实缺失且安装不可行，或工具不支持当前运行环境时，可以用以下三项一起替代对应工具子项：

1. 记录实际探测命令、错误、受影响文件/方法，明确标为“替代审阅”，不伪造 CRAP 数值、重复率或变异分数。
2. 对本次逻辑做逐方法复杂度/职责与逐块重复审阅，列出复杂分支、重复决策位置及处理结论。人工审阅不能声称数学上证明 CRAP < 10，只作为工具缺失时的结构风险证据。
3. 对 G4 的关键修改分支做可复现的定向破坏实验，记录每个校验改动、应失败测试、实际失败断言、恢复后的复验。权限、预算、版本冲突和提交顺序不能仅靠人工阅读替代；没有相关修改的分支说明不适用原因。

满足替代范围并记录证据后，G6 可以 PASS（验收记录注明采用替代），不因可选指标工具缺失形成永久阻塞；工具本身不被记为通过。工具可用但报告失败、存在未解释的真实重复/存活变异，不能选择替代来绕过。无法执行关键行为或破坏实验时仍为 BLOCKED；G0–G5 的构建/行为/完整回归以及 G7 文档编码检查不允许以人工审阅代替。数值报告与替代审阅都不能取代 G4。

### 12.4 执行入口和证据保存

九类场景使用仓库现有入口，基线和最终状态各运行一次；本节未新增自动化门禁执行器：

```powershell
. .\scripts\use-jdk25.ps1
python scripts/verify-scenarios.py
```

现有入口及清单见 [verify-scenarios.py](../../scripts/verify-scenarios.py) 和 [scenarios.json](../../scripts/scenarios.json)。入口检查当轮报告并拒绝漏报告、旧报告、零用例、失败、错误和跳过；仅 Maven 退出码为零不代表通过。

该入口只执行清单选定测试，不能替代受影响模块及调用方的 `mvn -B -ntp -pl <受影响模块列表> -am verify`。尖括号部分是实施时必须解析的具体模块列表，不是可直接执行的命令。验收记录必须保存完整实际命令，并补跑场景清单未收录的预算、生命周期、资源清理等相关测试。新测试纳入当轮清单或显式记录为补充套件，不能写了但没有执行。Maven 验证串行运行，避免共享 target 报告互相覆盖。

九类场景是确定性离线契约验收，不宣称验证了真实模型效果或所有外部环境。涉及本次实际修改的外部协议或数据库行为，应补相应受控集成验证；如果必须依赖外部环境而无法运行，受影响项为 BLOCKED。未受影响的真实模型质量、真实业务环境联调独立列出，不伪装成当轮通过结果。

后续验收正文只维护在 `docs/validation/agent-composition-refactor/README.md`（实施时创建），保留：

- 基线与最终代码标识、工作区快照位置、工具版本和时间。存在未提交代码时，只有 HEAD 不足以标识被测代码；保留包含未跟踪源码的内容快照或哈希清单，排除凭据和运行数据。
- G0–G7 状态、实际命令、退出码、套件与用例数量、当轮报告路径及结论。
- 能力承接矩阵：能力 ID、当前/新入口、测试方法、场景或补充套件、验证状态和证据路径。第 3.3 节每行至少一项，需要时拆分为多个可验证行为。
- 测试迁移对应关系、行为调整理由、失败根因和修复证据；不得覆盖失败记录后只保留成功重跑。
- 未验证项目及其影响；最终结论明确“通过”或“未完成”，不把 BLOCKED 换成“基本通过”。

原始日志和报告写入独立 `target/agent-composition-refactor/<阶段>/<run-id>/`；现有场景入口继续使用自己的 `target/scenario-validation/<run-id>/`，验收记录引用其实际路径，不伪造统一输出。`target/` 可被清理，必要结论和脱敏后的关键证据保存在上述 validation 目录。

修改站点时执行项目现役文档、图示、Hugo 构建及产物检查；对本次变更运行全局 encoding_guard 和差异空白检查。只改内部 spec 的本轮只执行文档链接、编码与空白检查，不启动重构基线、Maven 或模型服务。

### 12.5 删除旧入口与最终完成的判定

旧入口删除前，其能力对应的 G1、G2、G3、G4 证据必须齐备；按本轮决策保留 ConversationSupport.execute/request 的高级职责，删除的是重复文本包装和旧装配入口，不能把保留 execute 误判为兼容残留。

最终完成须同时满足：所有能力均有承接、关键行为通过、旧入口已清除、普通接入确实减少装配步骤、代码文档一致、当轮完整回归通过。任何一项不成立，继续修复或明确报告未完成。

## 13. 设计阶段操作记录与验证（历史）

- 读取现役协作约定及最近两份相关会话记录，确认全新框架去兼容和站点唯一正文规则。
- 按 CodeGraph 返回的源码核对创建、组装、执行、会话、自动配置和 MDS 接入，区分当前事实与目标接口。
- 将方案记录在 `docs/session/`，保持为内部设计，不将未实现 API 发布成知识库现役用法。
- 本文初建及后续审核修订仅涉及本文件，不修改运行代码、存储结构或站点正文。
- `python scripts/check_docs.py` 通过：123 个 Markdown、60 个站点页面，无失效链接、锚点或正文位置问题。
- 全局 `encoding_guard.py --check-question-runs` 检查本文通过；`git diff --check` 通过。另对新增文件检查行尾空白与文件末尾换行。
- 未修改可执行代码，未运行 Maven；未提交或推送。
- 后续确认时再次通过 CodeGraph 核对 Client、Request、原生记忆、动态 Registry、MCP 与 ConversationSupportTest；补充 3.3 节能力保留矩阵及验收项，明确“以源码为依据”和“已验证等价”的区别。
- 按用户要求补充第 12 节验收门禁：明确 G0–G7、阻断规则、关键风险断言、现役执行入口、能力承接矩阵与验收证据位置。门禁状态全部为 PENDING，不将本文校验当作重构通过。
- 本轮按 ub-mode 与 cn-repo-guardrails 逐条消化 R1–R9；核对本机 Spring AI 2.0.2 jar/sources.jar 与 javap、相关源码和测试，修订第 3–12 节契约，并在第 14 节记录 RESOLVED、位置与取舍。审核行号中，单 ChatClient 无 Builder 场景实际位于 AgentAutoConfigurationTest 第 193–205 行，场景判断成立。
- 首轮 R1–R9 修订复验：`python scripts/check_docs.py` 退出码 0，检查 123 个 Markdown、60 个站点页面，missing_links/missing_anchors/problems 均为空；`python C:/Users/roggie/.agents/tools/encoding_guard/encoding_guard.py --check-question-runs docs/session/2026-12-11-agent-composition-spec.md` 退出码 0，inspected=1、missing=0；差异空白检查通过。
- 本次二次复核只修订 R4/R5 及其引用、验收项、审核回执：通过 CodeGraph 核对 EvidencePolicy、CitationVerifier、AgentClient.finish、AgentAutoConfiguration 和 NativeAgentService，消除校验可绕过与原生 Client 缺失问题的设计前提；未修改业务代码或开始 G0，未运行 Maven、模型服务，未提交或推送。
- 二次复核修订验证：`python scripts/check_docs.py` 退出码 0（123 个 Markdown、60 个站点页面，链接/锚点/问题清单均为空）；全局 `encoding_guard.py --check-question-runs docs/session/2026-12-11-agent-composition-spec.md` 退出码 0（inspected=1、missing=0）。本文件空白检查通过；R1–R9 共 9 行 RESOLVED，G0–G7 共 8 行仍为 PENDING。

## 14. 审核意见汇总（2026-12-11）

### 14.1 修订结论与核实方式

R1–R9 均已完成源码/API 核实并在正文定稿，状态为 **RESOLVED（设计已修订）**。R4/R5 撤回了请求级 onResult 承担退款校验及原生 ChatClient 随业务 AgentClient/Registry 退让的设计。以下保留设计时的核实依据；实施与独立复核已完成，结果见验收总表。

设计阶段核实使用当时的仓库源码、测试，以及本机 Maven 缓存 `D:/m2/org/springframework/ai/` 中 2.0.2 的 jar 与 sources.jar，直接读取 ZIP 中 Java 源码并以 JDK 25 javap 核对公开/包私有方法，该阶段没有执行 Maven 构建或模型调用。主要版本事实与当时的实现差距：

- `spring-ai-client-chat:2.0.2`：ChatClient.Builder 有 clone、defaultOptions(ChatOptions.Builder)，没有 options getter；ChatClient 有 mutate；DefaultChatClientRequestSpec 的 getAdvisors/getMessages 等为 public，getOptionsCustomizer/getChatModel 为包私有。clone 复制配置容器，不深复制任意 Advisor。
- 同一制品 DefaultChatClient 的 call/stream 构建链才自动注册 ToolCallingAdvisor；已有 ToolAdvisor 则不再自动注册。ToolCallingAdvisor.DEFAULT_ORDER 为 HIGHEST_PRECEDENCE+300。
- `spring-ai-rag:2.0.2`：RetrievalAugmentationAdvisor 默认 order=0。最终 options 校验继续由现役 ContextBudgetAdvisor 在收到 Prompt 后执行。
- [AgentRequestExecutor.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestExecutor.java)、[AgentLifecycleScope.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentLifecycleScope.java)、[AgentPreparationContext.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentPreparationContext.java) 证明当前 Complete 交付、成功回调和终结时序确需调整；第 7 节明确登记为目标行为变化。
- [ConversationHistoryStore.java](../../agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationHistoryStore.java) 与 [JdbcConversationHistoryStore.java](../../agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/JdbcConversationHistoryStore.java) 确认四元 Key、UUID 和重复提交 Conflict；[PersistentSupportConversationTest.java](../../samples/customer-support-agent/src/test/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversationTest.java) 确认 namespace 与 agentId 不同以及引用失败的 SSE 行为。
- [TaskAgentSupport.java](../../agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/TaskAgentSupport.java)、[ContextAssemblyAdvisor.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/context/ContextAssemblyAdvisor.java) 确认任务来源与旧 helper 的依赖；Registry/自动配置源码和 [AgentAutoConfigurationTest.java](../../agent-platform-app/src/test/java/quick/start/boot/agentplatform/demo/AgentAutoConfigurationTest.java) 确认单 Client 无 Builder、默认策略退让等现役要求。
- 本次 R4 核对 [EvidencePolicy.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/EvidencePolicy.java)、AgentClient.finish 与 [CitationVerifier.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java)：evaluate 可在受管执行内抛异常；现役 override 早退会跳过策略，project 同时核验与投影。9.1 节将 override 约束及核验/公开投影拆分登记为目标，未假称已有独立 Answer 核验入口。
- 本次 R5 核对 AgentAutoConfiguration 第 57–65 行和 [NativeAgentService.java](../../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/NativeAgentService.java) 第 42–45 行：现役原生 ChatClient 的缺失条件不含 AgentClient/Registry，而 NativeAgentService 同时注入 ChatClient 与 AgentClient。8.2 节保留这种并存能力，clone 隔离与单候选 Builder 条件按本方案实施。

### 14.2 逐项处理结果

| 编号 | 级别 | 明确决策 | 修改位置 | 状态 |
| --- | --- | --- | --- | --- |
| R1 | P0 | build 只查平台配置与公开默认 Advisor 槽；请求组装查动态已知冲突；最终 maxTokens/输入在预算 Advisor 检查；使用 clone/mutate，不反射 | 4.1、5.1、6.1–6.2 | RESOLVED |
| R2 | P0 | history(store, namespace, recentTurns[, projection])；四元 Key 与 create/find/delete 一致；AgentRequest 新增 UUID turnId 透传，不改表 | 5.1–5.2、7.1–7.2 | RESOLVED |
| R3 | P0 | 自动历史挂 Executor 内部，持有候选 Complete；prepareCompletion 后提交、提交后 onComplete/close，再终止资源与指标，最后交付；超时覆盖全终结，失败/取消单次终态 | 7.1、7.3–7.5、11、12.3 | RESOLVED |
| R4 | P0 | 构建时 evidencePolicy 固定退款引用校验，异常在 Executor 内为 FAILED、不写历史、SSE error 无 complete；直接/路由/override 不绕过；公开层仅无状态 Reply 脱敏投影，不用每轮生命周期或可变容器 | 5.1–5.2、7.3、9.1、11、12.3 | RESOLVED |
| R5 | P1 | Registry 返回完整 AgentClient，删除 Definition/create；原生 ChatClient 仅按无现成 Client/单候选 Builder 条件 clone 构建，独立于业务 AgentClient/Registry；default AgentClient 才按二者退让，保留 NativeAgentService 并存注入与单 Client 无 Builder | 4.2、8.1–8.2 | RESOLVED |
| R6 | P1 | TaskAgentSupport.stateSource() 只提供来源，业务一次 context(budget, stateSource, extras)；迁移 Booking/Legal 和旧错误提示 | 4.2、6.3、10 | RESOLVED |
| R7 | P1 | 同 Key/generation 重复 turnId 无论内容均 Conflict，find 对账；不承诺重试成功或零重复模型调用 | 5.2、7.4、11 第 9/13 项、12.3 | RESOLVED |
| R8 | P1 | context 接收现役 ContextBudgetAdvisor 与 sources；Ordered 关系定稿；历史在 configure/prepare 后前置并保存原始问题；静态校验、句柄/排空、重订阅明确；非 Answer 收敛到保留 execute | 3.3、6.2、7.1–7.5 | RESOLVED |
| R9 | P2 | 步骤 1 固定现役行为；步骤 2/3 先最小编译骨架再行为红绿；G6 工具缺失可采用有记录的结构审阅+定向破坏实验，不豁免关键测试 | 10、12.2–12.3 | RESOLVED |

### 14.3 相对原建议的取舍与实施必验

- 接受 R3 的内部终结方向，但不继续原草案“所有成功钩子在提交前”的顺序：选择提交先于 onComplete，才能让历史 Conflict 走 onError 且不先报告完成。随之明确提交后 onComplete/close/通知失败可能已保存，不能声称所有失败都无历史。这是设计修正与新增必测边界。
- 接受本次 R4 修正：退款校验不能依赖调用者主动传 onResult；改为构建期 EvidencePolicy，在所有文本调用路径的受管执行内生效。撤回每轮 Reply 持有器与 defer 包装；业务只保留无状态脱敏投影，引用判定与公开映射不再混在同一个 project 调用中。
- 采用 R5 更少对象的分支，删除公开 Definition，动态 Registry 直接返回完整 Client；并接受本次自动配置修正：业务 AgentClient/Registry 只抑制 default AgentClient，不抑制原生 ChatClient，NativeAgentService 无需为本次重构迁移其原生注入。
- 接受 R8 的收敛建议，保留现役 execute/request 的高级职责。保留有效领域入口属于减复杂度，不视为旧 API 兼容；删除的是重复的普通问答接法。
- R9 允许受控替代，替代结果可令 G6 PASS；不把人工审阅伪装成数值工具通过，不允许用替代规避工具已发现的问题。

上述决策的测试绑定与实际结果见验收总表 G1/G4；后续修改仍须覆盖 Complete/回调/Metrics 顺序、提交超时竞态、不可绕过的引用策略与公开投影、原生 ChatClient 并存、Runtime 历史、任务来源刷新及动态记忆冲突。无需重新从 G0 开始实施；受影响的门禁须按第 12 节重新验证。
