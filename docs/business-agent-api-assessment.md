# 业务 Agent 开发体验评估与 API 改进方案

## 结论

本评估关注两件事：框架是否覆盖日常 Agent 开发中常见的接入路径，以及业务开发者使用公开 API 是否足够直接。判断依据是从业务入口到可运行行为所需理解的概念、手写的重复接线和必须承担的安全边界，而不是底层能力数量，也不要求兼容当前实现中的既有 API。

当前普通问答、只读工具、多工具组合、上下文预算、执行期限和流式输出已有清楚主路径；复杂任务也已有状态、补丁、副作用操作和持久化交互等基础能力。主要摩擦集中在请求级任务身份与状态上下文、补丁工具重复外壳，以及可恢复流式任务的生命周期编排。

改进目标是：普通 Agent 继续走轻量路径，不被迫引入 `task-state`；常见任务型 Agent 可以共享静态配置、按请求提供可信身份和状态；只有确实需要持久化交互时才增加任务生命周期 API。业务授权、领域校验和工作流语义仍由应用负责。

本文件作为后续方案实施和验收基准，按“推荐实施顺序”推进；实现阶段若发现事实或安全前提不成立，应先修订本文并记录依据，再继续实现。目标 API 可替换现有实现，不以兼容旧签名为约束。

**收口状态：**当前工作区已实现并验证本期高价值接入路径，可停止扩展核心 API。功能验收不等于发布归档；仍有实现、样例和文档留在工作区，见[交付追踪](#交付追踪)。“发现的开发摩擦”记录改造前的基线，不代表仍使用旧 API。

## 评估范围与当前能力

评估以当前代码和 booking/legal 两个任务样例为依据。普通 Agent 可通过 `AgentDefinition` 注册共享定义，再以 `AgentClient` 或 `AgentRuntime` 调用；复杂任务额外组合 `TaskAgentSupport`、状态补丁 API、`TaskOperationExecutor` 和可选的 `TaskRunStore`。

| 场景 | 当前支持 | 体感判断 |
| --- | --- | --- |
| 普通问答与只读工具 | `AgentDefinition`、`AgentRequest`、Client/Runtime、工具选择、上下文预算、执行期限与流式输出 | API 主路径较直接，快速上手文档已有可用模板 |
| 多工具、检索与委派 | Resolver、准备阶段、来源证据、受控子 Agent 和共享执行预算 | 组合能力充足，但应用仍需定义检索、授权及业务交接规则 |
| 跨轮状态修改和可恢复交互 | 请求级 `TaskAgentSupport`、两类补丁助手、`TaskOperationExecutor`、任务运行状态与事件回放、可选的 `toolsDrained()` | 无需重复搭建任务 Agent 或包装同步工具；业务显式决定授权、领域状态与恢复策略 |

复杂场景现有能力与限制详见 [Agent 能力路线与边界](agent-capabilities.md)。持久任务记录的是应用提供的任务状态及交互，不是正在运行的模型/工具检查点，也不负责队列调度、租约、定时恢复或副作用补偿。

## 发现的开发摩擦与代码核查

### 1. Owner 绑定让任务 Agent 难以共享静态配置

`TaskAgentSupport.of(owner, store, projection)` 将 `TaskKey` 固定在支持对象字段上；请求元数据、可信 `ToolContext`、状态投影和补丁访问都随实例 owner 绑定：

- [BookingAgent](../samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingAgent.java) 由 [BookingAssistantService](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) 每轮创建；每次随之重建 `TaskAgentSupport`、`ChatClient`、`ContextBudgetAdvisor`、工具回调、`AgentDefinition` 和 `AgentClient`。应用虽复用了模型、记忆与 `AgentClientFactory`，却无法复用已配置的 Agent 定义。
- [LegalCaseAgent](../samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java) 也在构造期接收固定 `TaskKey owner`，其运行时和客户端随案件 owner 创建。
- 除补丁入口外，提交类工具如 [BookingTool](../samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingTool.java) 还要分别取得观察版本和 owner。只把 owner 改为请求参数而不让工具从可信上下文取得 owner，不能形成完整的共享调用路径。
- **跨 owner 记忆隔离：**Booking 目前把客户端 `conversationId` 原样用于 `memoryConversationId`，而 `ChatMemory` 可由多个请求共享。共享 Agent 后，两个 owner 使用相同 conversation ID 会共用记忆键，必须在 API 默认路径解决，不能只靠接入者记得加前缀。

**目标设计：**`TaskAgentSupport` 本身不绑定某个 owner，应用容器可复用单个支持对象和 Agent 定义；服务端在每次执行时显式传入已认证 `TaskKey`、会话标识和用户原文。请求对象或 Agent 定义可以复用，但 `TaskStateSlot` 必须在每次实际调用/流订阅时新建，不能在共享配置或可复用请求对象中缓存；应通过每次执行求值的上下文工厂或等价机制实现，不能依赖 `ThreadLocal`。

工具通过可信上下文取得 owner、观察快照和本轮原文，不能从模型参数或客户端字段推导身份。`memoryConversationId` 使用稳定、无歧义的 owner 与会话组合编码；默认 API 不提供可绕开 owner 命名空间的原始记忆键覆盖。Agent 工厂仍可作为应用组合方式，但不应再因 owner 不同而被迫重复构造静态 Agent 配置。

### 2. 补丁工具的共用外壳仍由业务重复编写，且异常协议不一致

[BookingPatchTool](../samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingPatchTool.java) 手工完成严格 JSON 反序列化、读取可信用户原文、领域提议校验、澄清/拒绝结果映射、补丁应用和 `GuardedToolCallback` 包装；[LegalCasePatchTool](../samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCasePatchTool.java) 输入语义更直接，但同样重复编写严格 `ObjectMapper`、`ToolDefinition` 样板、结果序列化和 `GuardedToolCallback` 包装。

核查代码还发现两处需要收敛的细节：
1. **模型输入错误的返回语义不一致：**`BookingPatchTool` 捕获输入 `JacksonException` 后返回结构化 `Rejected` 结果（`status=rejected`），让模型能在当轮理解格式错误并向用户澄清；而 `LegalCasePatchTool` 直接抛出 `IllegalArgumentException` 中断工具调用。公共外壳应把可识别的模型输入解析/schema 错误统一映射为结构化 `Rejected`。缺失可信 `ToolContext`、长度硬限制、CAS/存储故障及程序缺陷不能伪装成模型输入拒绝；领域校验仍按补丁协议返回其明确的拒绝或澄清结果。
2. **可信用户原文传递缺少框架标准槽位：**`TaskStatePatchProposalValidator`（含 `jsonSchema(ObjectMapper)` 生成）本就位于 `agent-platform-task-state`。当前 `TaskAgentSupport` 尚无 `request(...)` 入口；Booking 样例由 Agent 自己组装请求，并由 `BookingPatchTool` 额外通过私有 `USER_MESSAGE_CONTEXT_KEY` 读取本轮原话。目标请求入口应一次性把服务端原文放入可信上下文，避免业务工具自行发明传递键。

**改进方向：**在 `TaskAgentSupport` 中内置本轮可信用户原文上下文读取（`observedUserMessage(ToolContext)`），并在 `TaskStatePatchToolSupport` 中按语义分层提供两个显式构建助手——**直接类型化补丁助手**（面向 Legal）与**字段提议补丁助手**（面向 Booking），共用严格 JSON 解析、`GuardedToolCallback` 边界与 `toToolResult` 映射，但不压成隐藏领域语义的黑盒 DSL。

### 3. 可恢复流式问答的终态接线仍在应用层

[BookingAssistantService](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) 在流订阅时消费待输入并转为 `RUNNING`。正常完成、错误和取消共用一次持久化操作：以框架 `streamExecution(request).toolsDrained()` 确认为前置条件，再核对活动运行版本并写回 `WAITING_FOR_INPUT`。业务不再为两个工具额外挂接调用门控。正常完成在持久化后发出 `AgentStreamEvent.InteractionRequested`；错误或断连后由客户端读取快照或回放。工具信号只约束框架实际管理的同步工具，不保证远端异步副作用停止。

框架已有 `AgentExecutionLifecycle`（Agent 执行级资源/回调扩展）和 `TaskRunLifecycle`（存储 CAS 转换助手），但前者位于内层模型执行流内部、无法在外层拼接持久交互事件或感知任务状态库版本变化，后者不涉及 Reactor 信号编排。核查模块依赖可见，`agent-platform-task-state` **已经直接依赖** `agent-platform-spring-ai`（内含 `AgentStreamEvent` 并传递引入 `reactor-core` 的 `Flux`），因此在 `agent-platform-task-state` 中提供可选的 `TaskRunStreamSupport` 不会新增模块耦合，也不会污染仅依赖 `spring-ai` 的简单 Agent。

**改进方向：**可在 `agent-platform-task-state` 提供可选的 `TaskRunStreamSupport`，优先封装外层订阅启动、正常完成后的 CAS 与持久化交互事件交付；何时请求输入、何时请求审批或完成任务由业务决定。错误和取消回调不因放入通用助手就自动变安全，需按下文的实施门槛单独验证，不列入首版默认行为。

## 改进项分级：按日常开发价值与风险推进

普通 Agent 路径已有可用基础，不应为了统一而引入 `task-state`。下面的优先级只针对评估发现的重复开发摩擦；“高优先级”不等于把复杂任务编排设成所有 Agent 的默认依赖。

### 1. 高价值的任务 Agent 接线改进

| 优先级 | 能力项 | 解决的问题 | 边界与验收方向 |
| --- | --- | --- | --- |
| P1 | 请求级 owner 的 `TaskAgentSupport` | 避免每个 owner/每轮重复组装 `ChatClient`、上下文顾问、工具和 Agent 定义 | 支持对象无 owner 实例状态；owner 由应用显式传入请求；每次调用/订阅有独立可变上下文；记忆键默认包含 owner 与 conversation；不要求保留旧 owner 绑定 API |
| P1 | 分层补丁工具助手（Direct Patch / Proposal Patch） | 减少 Booking 与 Legal 中重复的严格 JSON 解析、可信原文读取、结果映射和 `GuardedToolCallback` 包装 | 直接类型化补丁与带原文 `evidence` 的字段提议分别建模；业务 schema、领域校验和副作用边界仍显式可见；错误只在模型输入解析边界转换为结构化 `Rejected` |
| P2 | 持久任务的流式生命周期助手（`TaskRunStreamSupport`） | 减少业务重复编写持久状态转换、流终态收敛和 `InteractionRequested` 交付胶水 | 首版仅封装正常完成的 CAS/事件交付；不提供自动异常/取消回停，也不假设取消已停止在途副作用。通过 Legal 流式行为与断连回放验收后即可稳定公开；扩展错误/取消策略另过安全门槛 |

### 2. 按具体业务选择的候补能力

- **图片输入（已交付首版）：**通过 `AgentRequest.withImage(byte[])` 为普通请求或已经绑定 owner 的任务请求附图，不暴露可覆盖身份或记忆的构建器。只接收可解码 PNG/JPEG；通过内容识别类型，限制单图、请求总大小和像素。准备或原生配置决定最终文本槽，而托管图片在之后追加。PDF、音视频和远程 URL 不在此入口的范围内；后续只有在具体 provider 的输入和成本限制明确后再扩展。使用上下文预算时须提供模型适配的多模态估算器，不用固定 `safetyMarginTokens` 冒充精确估算；文本估算器继续拒绝带媒体的请求。
- **两阶段高危工具审批辅助（暂缓）：**已有手工审批和恢复流程，但不是跨存储事务。模型工具只记录提案；模型回合结束后再持久化审批。立项前用一个真实业务验证至少三处崩溃窗口：提案已写而等待未写、审批已确认但 run 未恢复、run 已恢复但副作用尚未 claim；每处都要有可幂等重入或对账的入口。
- **结构化输出格式修复重试（暂缓）：**当前 `entity(...)` 已支持一次托管转换，不隐式重试。下一步只考虑业务明确开启的无副作用路径，且只重试可辨识的格式错误；须用同一个 `AgentExecutionScope` 或等价机制验证总轮次、期限和工具预算，证明业务错误、超时或已执行的副作用不会触发重跑。

### 3. 明确不纳入核心的能力

- **长流程编排与分布式调度：**定时器、队列租约、崩溃时工具循环续跑、跨系统 Saga 补偿继续交由 Temporal / Flowable 等专用引擎处理。
- **通用用户画像存储与在线 LLM Judge：**画像隐私生命周期与业务强绑定；模型评测继续放在离线评测集与独立测试 profile，不塞入在线请求路径。

## 关键疑问点与推荐设计方案

以下结合已核对的代码契约，给出推荐设计；流取消和多 store 恢复等尚未满足安全条件的部分明确列为实施门槛：

### 疑问 1：目标开发体验——共享静态配置，还是按 owner 重建 Agent？

- **核查结论：**普通 Agent 的主路径已经是共享 `AgentDefinition` + `AgentClient`/`AgentRuntime`。任务样例无法共享静态定义，直接原因是 `TaskAgentSupport` 在构造期绑定 `TaskKey`，继而让包含该对象的配置也按 owner 重建。
- **推荐方案：**以无 owner 实例状态的 `TaskAgentSupport<S>`、共享 `AgentDefinition`/`AgentClient` 和请求级 owner 为目标设计。**预期调用形态（签名示意）：**`agent.answerStream(taskSupport.request(owner, message))`；共享 AgentClient 只创建和配置一次，同一任务内需要多段独立记忆时再显式提供 `conversationId`。这是任务型 Agent 的首选路径。`AgentRuntime` 仍可作为按 `agentId` 路由的可选入口，但不应为隐藏其路由概念而增加第二套任务配置 DSL；是否提供一次绑定 `agentId` 的便捷形式，由 booking/legal 原型中的实际重复调用量决定。请求入口负责将 `TaskKey` 映射到框架所需关联元数据，并绑定可信 owner 与用户原文；业务开发者只需在服务端传入一次认证后的 `TaskKey`。每次实际调用/流订阅都必须取得全新的 `TaskStateSlot`，包括同一个请求对象被重复订阅的情况。
- **请求构造边界与共享 RAG 传参：**裸 `AgentRequest.Builder` 的上下文和记忆命名空间可被整表替换，`prepare` 也可提供新的上下文/记忆 ID。任务入口不能把可覆盖身份、原文、状态槽或记忆隔离键的裸构建器直接交给调用者；无关附加上下文应支持安全增量合并，撞到保留键则明确拒绝。当前 `ToolContext` 不会自动进入 Spring AI Advisor 的 `Query.context()`；若 RAG 需要按案件隔离，框架应提供文档化、只读的 owner 传递通道，但不应要求每个调用方手工复制身份。通道的具体实现属于内部选择，owner 不得暴露给模型 schema 或提示词。
- 工具从当前 `ToolContext` 读取可信 owner 与观察快照；原文 evidence 校验读取本轮服务端传入的 message。是否提供多个小型读取方法，应以样例调用是否更短、更清楚为准，不为追求 API 对称堆叠重复 getter。
- **记忆隔离：**记忆键确定性编码 `(tenant, subject, taskId, conversationId)`，采用长度前缀或等价无歧义编码。没有客户端 `conversationId` 时，提供 `request(owner, message)` 的任务级会话入口，在完整 owner 命名空间下使用明确的任务级默认会话；绝不回退到跨任务共享的框架默认 key。需要同一任务内多段独立对话时，再显式传入 `conversationId`。记忆 Advisor 仍由应用显式配置；没有配置记忆时，不要求调用方伪造会话 ID。默认 API 不允许传入不带 owner 命名空间的裸 key。
- **不设兼容约束：**现有 owner 绑定构造器/工厂是否保留，不作为目标设计依据。若它让公开 API 更复杂，可直接删除并同步改造样例、测试和文档；验收关注目标调用路径是否清晰、可靠，而不是旧调用点零迁移。

### 疑问 2：身份 API——显式传入 owner，还是由框架调用 `TaskOwnerResolver`？

- **核查结论：**`agent-platform-web` 已提供 HTTP 边界接口 `TaskOwnerResolver`（`TaskKey resolve(Principal)`）和 `TaskAccessAuthorizer`；同时框架核心文档明确约定“Reactor / `boundedElastic` 线程切换不保证业务 `ThreadLocal` 传播，关联身份须显式传值”，且非 HTTP 入口（CLI、测试、异步恢复）不存在 `Principal`。
- **推荐方案：维持“Web 层 `TaskOwnerResolver` 解析鉴权 + Service/Task 层显式传参 `TaskKey`”的分层契约，不在 `task-state` 引入隐式上下文解析器。**
  - **HTTP 入口层（`agent-platform-web`）：**Controller 在构造流或发起调用**之前**同步调用 `TaskOwnerResolver.resolve(principal)` 与 `TaskAccessAuthorizer`，鉴权或解析失败在进入模型/存储前立即失败（401/403）。
  - **任务接线层（`agent-platform-task-state`）：**使用显式签名 `support.request(TaskKey owner, String message)`，或需要独立会话时使用 `support.request(TaskKey owner, String conversationId, String message)`。支持对象负责把身份和原文绑定到框架要求的可信上下文及关联元数据；若检索或 Advisor 需要 owner，则通过统一的只读上下文通道提供。调用方不得整表替换保留上下文；可追加无冲突业务键。每次执行的 `TaskStateSlot` 独立于共享 Agent 配置与请求对象。

### 疑问 3：补丁工具抽象范围——共用机械外壳，还是隐藏业务校验？

- **核查结论：**`TaskStatePatchProposal`、`TaskStatePatchProposalValidator`（含 `jsonSchema(ObjectMapper)`）已在 `agent-platform-task-state`。直接类型化补丁（Legal）和带字段 `evidence` 的提议补丁（Booking）语义不同，不应被压成一个黑盒 DSL。
- **推荐方案：**提供两个语义清晰的构建入口：`directTool(...)` 和 `proposalTool(...)`。前者接收业务 schema/patch 类型与 `TaskStatePatchAccess`；后者复用字段 validator 的 schema，读取可信本轮原文，验证提议后再应用 patch。两者共用严格解析、长度边界、`GuardedToolCallback` 与结果序列化。
- API 的准入标准是两个样例的业务工具代码实际减少重复接线，而且调用者仍能一眼看到 schema、领域校验和 patch 应用位置。`directTool` 的业务输入限于工具描述、模型输入 schema/类型与 patch access；`proposalTool` 复用 validator schema，并接收可信原文来源与 patch access。若 `Spec` 参数对象或过多可选项反而增加概念数，应缩减 API，而不是为了未来假设先建 DSL。
- **错误边界：**仅将模型产生的 JSON 语法/类型/未知字段错误转换为结构化 `Rejected`；缺失可信上下文、存储失败和程序缺陷须作为执行错误暴露（直接实现 `ToolCallback` 不经过 `MethodToolCallback` 吞异常逻辑，未捕获的运行时异常经 `EvidenceToolCallback` 记录 `FAILED` 后原样封装为 `AgentExecutionException` 中断执行）。实现时应先校验 `ToolContext` 并从内存 `TaskStateSlot` 取得本轮已投影的 `observedSnapshot`，**仅对模型输入 `readValue` 单步捕获 `JacksonException`**，将后续 `patches.apply(...)` 与存储写入置于该 `catch` 之外，杜绝存储故障或 CAS 冲突伪装成普通模型输入拒绝。

### 疑问 4：流取消、模型异常与终态持久化失败的语义如何规定？

- **核查结论：**正常完成、执行异常和订阅取消不是可互换的终态。尤其是 Reactor cancel 只说明下游不再订阅，不能证明同步工具、外部调用或已排队副作用已经停止。若立即把 run 退回等待态，新一轮可能与旧执行并行。
- **正常完成：**业务回调决定转为 `WAITING_FOR_INPUT`、`WAITING_FOR_APPROVAL` 或 `COMPLETED`；通用助手只提交带预期 run version 的 `TaskRunCommand`。只有 CAS 与事件写入成功后，才根据**持久化返回的 snapshot**构造并发出 `InteractionRequested`；持久化失败必须阻断该事件。提交成功但客户端断开时，可靠恢复依赖 `TaskRunStore` 事件游标回放，不承诺流内或 SSE 的 exactly-once 交付；重连消费必须按游标/交互 ID 幂等处理。
- **执行异常：**是否回到等待态由业务明确选择。只有已证明旧执行停止或有执行代次/围栏机制阻止它继续提交，才允许 `REPARK_WAITING`；否则应由应用选择失败状态或启动恢复策略。持久化回退失败时保留原异常为主因，并附带回退错误；不能吞掉 CAS 冲突。
- **订阅取消：**不设置自动 `REPARK_WAITING` 默认值，也不把 SSE 取消当作执行停止。`AgentClient` 和 `AgentRuntime` 的 `streamExecution(request)` 提供独立的 `toolsDrained()`：终止后拒绝新受管同步回调，等已进入的回调退出；不能强行中断阻塞 I/O，也不覆盖工具自行启动的后台任务。是否恢复仍须检查业务状态、外部回执和重连协议。取消后无下游可接收持久化错误，应记录诊断并依靠可重入的恢复或对账路径处理。
- **订阅与终态防重：**启动 `RUNNING` 的 CAS 和 Agent 流的惰性创建必须位于订阅边界内。针对同一 run 的重复订阅不得并行启动第二次模型/工具执行；应由 CAS 拒绝，或先经显式恢复流程取得新的合法运行版本。每次订阅独立的防重标记可避免同一订阅的错误/清理回调重复提交；存储 CAS 与稳定 event ID 才是跨线程、重试和崩溃的并发边界。任何 CAS 冲突均不得盲目重试覆盖新状态。
- **跨 store 恢复：**`TaskStateStore` 与 `TaskRunStore` 的更新并非一个原子命令。审批方案必须覆盖 `PROPOSED` 已保存但 run 尚未等待审批、审批已确认但 run 尚未恢复、run 已恢复但 execute 尚未 claim 等崩溃窗口；重入入口和启动对账都要幂等。未定义此恢复表前，不把高危审批称为可直接落地方案。

因此，第一版 `TaskRunStreamSupport` 只应封装普通完成路径的 CAS/事件交付骨架及清晰回调边界。取消回停和多 store 审批恢复是独立设计门槛，不作为通用助手的内建默认策略。

### 疑问 5：模块边界——流式适配器放在可选集成模块，还是 `task-state`？

- **核查结论（消除原假设顾虑）：**检查 `agent-platform-task-state/pom.xml` 可确认，模块依赖链已经是单向的 `agent-platform-core` ← `agent-platform-spring-ai` ← `agent-platform-task-state` ← `agent-platform-web`。`agent-platform-task-state` 早已编译期依赖 `agent-platform-spring-ai`（`TaskAgentSupport` 已引用 `AgentRequest` 与上下文 Advisor），而 `AgentStreamEvent`、`AgentContentFormat` 和 `reactor.core.publisher.Flux` 均在 `agent-platform-spring-ai` 的可见范围内，不涉及任何 HTTP/Servlet Web 依赖。
- **推荐方案：直接将 `TaskRunStreamSupport` 放在 `agent-platform-task-state` 模块（`quick.start.boot.agentplatform.state` 包），无需新建零碎的集成模块，也无需为了规避 `AgentStreamEvent` 而设计二次泛型事件转换接口。**
  - 普通无状态 Agent 仅引入 `agent-platform-spring-ai`，完全不感知 `task-state`；
  - 持久任务型 Agent 原本就引入 `agent-platform-task-state`，开箱即获 `TaskAgentSupport` + `TaskRunStreamSupport`；
  - SSE 帧包装与 `Last-Event-ID` 续传游标继续留在 `agent-platform-web` 的 `AgentSseSupport` 与 `TaskRunSseSupport` 中，职责边界清晰。

### 疑问 6：如何证明 API 更适合日常开发，而不只是内部抽象更齐全？

- booking 与 legal 是两种不同领域，可用于验证通用任务 API 是否过拟合单一流程；但仅有两个仓库样例不能证明真实业务普适，也不能代替接入复杂度比较。
- **共享 API 的准入条件：**两个样例都用同一公共契约完成目标行为；业务代码的重复机械接线减少；领域判断仍留在业务代码；并发 owner、不同状态分支和错误路径有可观察的行为断言。
- Booking 验证字段提议、原文 evidence、约束变更、下单工具 owner 和重连；Legal 已补齐真实的 `answerStream(...)` 接入测试，验证案件阶段、审批等待、交互事件交付与多 owner 记忆和 RAG 隔离。这些可观察行为断言是流式助手的验收基础，不再以是否只有同步入口作为门槛。
- 对 API 简洁度同时记录业务侧新增概念数、必写配置项、每个工具的机械样板行数与端到端调用步骤。只把代码挪进框架、却让调用者多学一层 DSL，不算改进。

## 推荐实施顺序

1. **已完成：固定日常开发基线。**快速上手文档分别给出最小普通 Agent 与任务 Agent：普通 Agent 仅依赖 `agent-platform-spring-ai`；只有需要跨轮业务状态时才引入 `task-state`；只有需要持久化等待/续传时才引入 `TaskRunStore`。明确认证、ACL、字段校验与业务阶段由应用负责。
2. **已完成：实现请求级 `TaskAgentSupport`。**以无 owner 的共享配置和显式 `request(owner, conversationId, message)`（受限构建器保护上下文与记忆命名空间，并同步写入 Advisor 只读 `owner` 参数）为唯一推荐路径；验证共享 Agent 下两个 owner 的状态投影、工具读写、RAG 检索隔离、ChatMemory 隔离和并发订阅。按目标 API 重构 booking 与 legal 样例，暂不改动 `BookingAssistantService` 外层流编排，也不为旧构造器保留复杂的双路径。
3. **已完成：实现分层补丁工具助手。**先写可观察行为测试，再实现 `directTool` 与 `proposalTool`；验证单步 `readValue` 非法模型 JSON 转为 `Rejected`、可信原文 evidence、存储故障/CAS 异常原样暴露和领域拒绝。通过两个样例的调用代码和测试证明工具助手减少了业务样板。
4. **已完成首版：实现 `TaskRunStreamSupport`，补齐通用工具退出信号。**Legal 已验收正常完成的 CAS 与事件交付、终态持久化失败、重复订阅的并发启动防护、断连后的游标回放，以及 `InteractionRequested` 只在持久化后发出。Booking 用框架工具退出信号替代样例门控，不迁移到该助手；两条回放事件和 JDBC 调度仍由应用负责。异常状态决策、持久化失败诊断、可重入恢复与远端/跨进程写入隔离仍需按业务定义。进程重启后遗留 `RUNNING` 的回收和对账由应用决定，框架不自动重放模型或工具。跨 store 崩溃恢复表只在立项两阶段审批辅助时作为前置条件，不阻塞普通流生命周期助手。
5. **候补功能独立交付。**图片首版已使用单一 `withImage(...)` 入口落地；进一步媒体类型须有明确的 provider 与资源限制。审批辅助须先完成多 store 崩溃恢复；实体重试先限制无副作用请求并验证共享预算。它们不阻塞普通 Agent 或上述 P1 接线能力。

## API 设计约束与验收标准

- **普通 Agent 轻量：**最小问答/工具 Agent 不依赖 `task-state`、owner resolver 或持久任务运行记录；快速上手代码能够直接表达定义、工具和调用。
- **任务身份可信且显式：**服务端只需将认证后的 owner 显式传入一次；框架负责向需要的执行关联、Advisor/检索及工具上下文传播，并保护保留键和记忆命名空间不被覆盖。应用不得从模型参数或客户端自报字段推导身份；模型 schema 不暴露 owner/task 身份字段。
- **静态配置共享、可变状态隔离：**单个 Agent 配置可服务多个 owner；`TaskStateSlot`、终态防重标记和用户原文按调用/订阅隔离；`ChatMemory` 键无歧义包含 owner 与会话。
- **抽象降低业务认知负担：**补丁 API 分别表达 direct/proposal；减少解析、guard 和结果映射的重复，不吞掉 schema、evidence、领域校验和副作用策略。
- **持久交互遵守 CAS：**run 的状态与 event 原子持久化；仅成功提交的 pending interaction 可生成 `InteractionRequested`；冲突/存储故障可见且不盲目重试。
- **恢复语义真实：**取消不等于副作用停止；跨 store 状态不假设原子；不提供没有幂等/对账策略的自动恢复承诺。
- **不以兼容为约束：**允许重塑或删除当前 API，统一迁移仓库样例和文档。保留底层逃生口的价值应由真实需求证明，不能仅以“不破坏现有调用方”为理由增加双路径。
- **以调用者结果验收：**对比样例中业务侧需要理解的概念、必填配置和重复机械代码；运行用户可见行为测试。实现类变少、内部接口增多或行数单纯转移均不作为成功标准。
- **范围隔离：**简单 Agent 不依赖 `task-state`；只有持久任务使用流生命周期助手；授权、ACL、业务阶段和工作流由应用拥有。

## 本次整理与审校记录

1. 查阅任务交互、booking 工厂、字段归一化记录，以及现行能力路线、API 快速上手和 booking/legal 样例。
2. 核对 `TaskAgentSupport`、补丁工具、`TaskOperationExecutor`、`PreparedRequestAssembly`、`AgentExecutionPolicy`、`BookingAssistantService`、`LegalCaseAgent`、`LegalCaseTaskFlow` 及模块依赖。
3. 修正原评估中的事实与边界：普通 Agent 与任务 Agent 的依赖边界、共享 ChatMemory 的 owner 隔离、工具 JSON 错误与系统错误的区分、task-state 已依赖 spring-ai、媒体组装覆盖细节，以及执行策略不含累计 Token 配额。
4. 根据目标评判标准重排改进项，删除兼容既有 owner 绑定 API 的设计要求；将代码简洁度、调用概念数和两个样例的实际接入效果纳入验收。
5. 将流取消回停与审批跨 store 恢复改为实施前置门槛，避免把 cancel 等同于副作用已停止，也避免假设两个存储原子提交。
6. 二次可行性复核并补齐接入边界：任务请求需保护可信上下文和记忆命名空间，并为共享 RAG 提供只读 owner 通道；补丁助手只把模型输入解析错误映射为 `Rejected`，不吞掉 CAS/存储异常；流助手迁移须显式处理 `BookingAssistantService` 当前受状态/版本保护的错误和取消回停尝试，不能将其描述为无条件回停或直接删掉恢复能力。
7. 本轮仅修改评估与实施基准文档；未修改实现代码。编码和差异检查结果在本次任务交付中记录。
8. 复核请求复用/重复订阅、缺省记忆会话和流事件断连恢复语义，补充每次执行独立 `TaskStateSlot`、任务级记忆默认命名空间、同一 run 禁止重复并行执行及事件游标回放边界，避免后续实现从模糊约定推导出不安全默认值。
9. 收敛流助手的交付范围：正常完成路径不再被取消 fencing 或审批跨 store 恢复阻塞；将这两类门槛分别限定于错误/取消策略扩展和审批辅助，并明确应用负责 abandoned `RUNNING` 的重启后对账。

## 交付追踪

**功能收口：**普通问答与工具、隔离的多轮会话、Web 公开响应、任务身份和状态补丁、持久交互及回放在当前工作区均有可运行样例和行为验证。普通 Agent 无需引入任务状态；任务 Agent 无需手写 owner 传播、补丁工具外壳或同步工具退出门控。Legal 验收 `TaskRunStreamSupport` 的正常完成路径；Booking 复用 `TaskRunLifecycle.resumeInput` 消费待输入，并以 `toolsDrained()` 作为自身恢复的前置条件。

**不作为本期待办：**Booking 不为统一写法迁移到 `TaskRunStreamSupport`。异常或取消后是否恢复、远端回执核对、跨进程副作用隔离和崩溃对账仍由业务决定，不提供通用自动回停。两阶段审批辅助、结构化输出自动修复重试和更多媒体类型仅在具体业务需求和前置安全条件明确后另行立项。历史留存与删除、领域授权和长流程调度不属于本方案的框架交付。

Booking 的正常完成也不能直接替换成一条 `TaskRunStreamSupport` 转换：状态有更新时会先持久化 `TASK_STATE_UPDATED`，再持久化 `INPUT_REQUESTED`，两者都用于事件回放；首版助手每次终态只写一个事件。不删回放事件，也不为单个样例扩大公共存储接口。

**发布归档：**最近一次工作区全量 `verify` 覆盖 14 个模块，725 项 Java 测试通过、3 项 RuoYi 实机测试跳过，前端回放 3 项通过。受管同步工具退出能力已提交为 `1dc47f8`；共享任务 Agent 迁移、`TaskRunStreamSupport`、相关样例和文档仍有工作区改动。正式交付前，应按依赖归档并在干净检出上复跑验收；这属于交付整理，不需要新增框架能力。

| 状态 | 场景和业务入口 | 行为验收 |
| --- | --- | --- |
| 已交付 · 2026-11-18 | 普通问答、工具、流式与结构化单次调用：[Quickstart](api-quickstart.md)，`AgentClient` / `AgentRuntime`；不依赖 `task-state` | [AgentFlowTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/AgentFlowTest.java)、[ManagedEntityTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/ManagedEntityTest.java) |
| 已交付 · 2026-11-18 | 请求级任务身份、投影与记忆隔离：`TaskAgentSupport.request(owner, message)`，Booking / Legal 共享 Agent 配置 | [TaskAgentSupportTest](../agent-platform-task-state/src/test/java/quick/start/boot/agentplatform/state/TaskAgentSupportTest.java)、[BookingAgentTest](../samples/booking-agent/src/test/java/quick/start/boot/agentplatform/sample/booking/BookingAgentTest.java)、[LegalCaseAgentTest](../samples/legal-agent/src/test/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgentTest.java) |
| 已交付 · 2026-11-18 | 可审查状态补丁：Legal 使用 `directTool(...)`，Booking 使用 `proposalTool(...)`，领域校验仍由业务实现 | [TaskStatePatchToolSupportTest](../agent-platform-task-state/src/test/java/quick/start/boot/agentplatform/state/TaskStatePatchToolSupportTest.java) |
| 已交付首版 · 2026-11-18 | 正常完成路径的持久任务流：`TaskRunStreamSupport.stream(...)`，接入例见 [Legal 样例](../samples/legal-agent/README.md) | [TaskRunStreamSupportTest](../agent-platform-task-state/src/test/java/quick/start/boot/agentplatform/state/TaskRunStreamSupportTest.java) 覆盖提交先于终态事件、CAS 冲突和存储失败；`LegalCaseAgentTest` 覆盖真实 Agent 流与游标回放 |
| 已交付首版 · 2026-11-19 | 已校验的 PNG/JPEG 输入：`AgentRequest.withImage(byte[])`，见 [图片接入](api-quickstart.md#图片输入) | [AgentRequestImageTest](../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/AgentRequestImageTest.java)、[TaskAgentSupportRequestTest](../agent-platform-task-state/src/test/java/quick/start/boot/agentplatform/state/TaskAgentSupportRequestTest.java) 覆盖格式/大小拒绝、消息组装、重复订阅、预算拒绝和任务上下文保留 |
| 已完善 · 2026-11-19 | 订票失败不承诺回滚；`/task` 恢复当前计划和待交互，`/events` 分页续传 | [BookingAssistantServiceTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/BookingAssistantServiceTest.java) 验证工具已写后模型失败、HTTP 授权和 JDBC 分页；[booking-replay.test.cjs](../agent-platform-demo-app/src/test/js/booking-replay.test.cjs) 验证客户端补页、去重及无进展退出 |
| 已修复 · 2026-11-19 | 本地订票 SSE 取消后，旧工具退出前不开放下一轮 | [BookingAssistantServiceTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/BookingAssistantServiceTest.java) 阻塞真实预算补丁的 JDBC 写入，验证断连后的提交被拒绝，工具退出后保留两条回放事件并可消费新交互 |
| 已交付 · 2026-11-19 | 文本流可直接观察受管同步工具退出；Booking 删除专用门控 | [AgentStreamExecutionTest](../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/AgentStreamExecutionTest.java) 验证拒绝迟到调用、等待在途回调、按 ID 查询时取消和单次订阅；订票回归保持原恢复及回放行为 |
| 已验证 · 2026-11-19 | `withImage(...)` 的 OpenAI HTTP 请求协议 | [OpenAiImageIntegrationTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/OpenAiImageIntegrationTest.java) 校验同步/流式请求的文本、图片顺序、MIME 和字节；测试使用本机回环，不是外部 provider 联调 |
| 已交付 · 2026-11-19 | `entity(...)` 可识别模型输出转换失败：`AgentExecutionException` 的直接 cause 为 `AgentOutputConversionException` | [ManagedEntityTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/ManagedEntityTest.java) 验证输出格式和类型不匹配、生命周期失败、provider/回调错误不混淆且不重试 |
| 已完善 · 2026-11-19 | HTTP 与默认 SSE 共享 `code`、`notice`、`executionId`；内部证据不进错误响应 | [AgentPublicErrorTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/AgentPublicErrorTest.java) 经 MVC 验证相同转换错误的字段一致、不暴露证据 |
| 已完善 · 2026-11-19 | Booking 提交绑定快照中的待交互；`INTERACTION_STALE` 刷新快照、保留草稿 | [BookingAssistantServiceTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/BookingAssistantServiceTest.java) 验证重复提交只启动一次模型，旧 ID 无法消费下一轮；[浏览器测试](../agent-platform-demo-app/src/test/js/booking-replay.test.cjs) 验证恢复草稿且不重发 |
| 已交付样例 · 2026-11-19 | 原生同步和流式响应的用量快照 | [AgentUsageExampleTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/AgentUsageExampleTest.java) 验证未知与零值、执行 ID、累计快照不重复求和；不作为计费记录 |
| 已完善 · 2026-11-19 | 默认同步 HTTP 改用公开答复 DTO；标准错误映射由应用显式启用 | [AgentFlowTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/AgentFlowTest.java) 验证工具证据在服务端、不接收客户端的工具分组选项；授权仍由应用负责 |
| 已交付 · 2026-11-19 | 普通多轮 Agent 以一份已授权会话接入 `ChatMemory`，无需任务状态或手写记忆键 | [客服样例](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/SupportConversationHttpExampleTest.java) 验证 JDBC 重连、同步和流式互通及用户隔离；不接管持久化事务与历史保留策略 |
| 已完善 · 2026-11-19 | Booking 与 Legal 复用 `resumeInput` 消费待输入，消费成功才开始新工作 | [JdbcTaskRunStoreTest](../agent-platform-task-state/src/test/java/quick/start/boot/agentplatform/state/JdbcTaskRunStoreTest.java) 验证 JDBC 并发只有一个胜者；工作流状态、审批和恢复仍由应用决定 |
| 已交付 · 2026-11-19 | 普通会话通过 `AgentConversations.request(key, message, trustedToolContext)` 同时接入隔离记忆和按权限选工具 | [客服样例](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/SupportConversationHttpExampleTest.java) 验证同步/SSE 共用入口、服务端租户和主体传播及客户端自报权限无效 |
| 已完善 · 2026-11-19 | 自定义 SSE 示例只接收消息，无客户端工具分组接线；保留专用工具分组示例 | [DemoProfilesTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/DemoProfilesTest.java) 在分组 profile 验证客户端字段不能改变本入口的工具集合；`AgentFlowTest` 验证自定义事件及错误协议 |
| 已验证 · 2026-11-19 | 客服会话用 `AgentToolGroupRegistry` 和 `AgentToolGroupResolver` 复用只读与员工工具组，不新增公共 API | [客服样例](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/SupportConversationHttpExampleTest.java) 验证服务端选组，自报员工组在同步和 SSE 都无效 |

实施及验证记录：[2026-11-18 请求级任务与持久流](session/2026-11-18-business-agent-api-implementation.md)、[2026-11-19 图片接入与交付追踪](session/2026-11-19-business-agent-api-images.md)、[2026-11-19 业务接入加固](session/2026-11-19-business-agent-api-hardening.md)、[2026-11-19 错误协议、待交互提交与用量](session/2026-11-19-business-agent-api-interop.md)、[2026-11-19 安全 Web、多轮会话与输入消费](session/2026-11-19-business-agent-api-entry.md)。

### 2026-11-18 实施记录摘要

- 已落地请求级 owner 的 `TaskAgentSupport`、受限请求上下文、owner-scoped 默认/显式记忆会话及 direct/proposal 补丁工具助手；Booking 与 Legal 已迁移到共享 Agent 配置路径。
- `TaskRunStreamSupport` 的交付约定：订阅时先以 CAS 将 run 切到 `RUNNING`，直接转发增量，但暂存 Agent 的 `Complete`。只有上游正常结束且业务决策的状态与 event 持久化成功，才按顺序交付 `Complete` 和可选的 `InteractionRequested`；上游、校验或存储失败时，不交付这两个事件。同一个 run 的并行启动由 run version CAS 拦截。
- Legal 样例现通过真实 Agent 流接入助手，覆盖等待材料后转入分析、流完成后持久化审批等待、交互事件交付及 event cursor 分页回放。助手单元测试覆盖正常交互提交、Agent 异常不自动回停、并发重复启动拒绝、完成 CAS 冲突及终态持久化失败不发交互事件。
- Booking 的现有错误/取消处理仍由应用负责；首版助手不接管，也不宣称取消已 fencing 在途副作用。异常 run 的失败决策、持久化失败诊断和重启对账仍需业务定义。
- API 快速上手、能力边界、Booking README 和 task-state README 已同步请求级 API。截至 2026-11-18，对 demo-app、Legal 与 Booking 的 11 个 Maven reactor 模块运行全量测试，全部 BUILD SUCCESS（Booking 50 项、Legal 6 项及各依赖模块均通过）。本次加入的默认会话同步/流式记忆行为测试通过；Java 格式、UTF-8 编码和差异检查均通过。
