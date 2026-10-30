# 多 Agent 能力设计草案

状态：历史设计草案；当前 API 已于 2026-10-31 收敛为 AgentDefinition + AgentRequest，使用方式以 [API 快速上手](api-quickstart.md) 为准。已实现注册表、原生请求托管、父子执行、共享预算/deadline、取消传播、执行事件及有界续传，详见 [当前实现与职责边界](runtime-context-events.md)。下文的独立 Coordinator/Invoker、通用存储、并行调度及结构化 AgentResult 仍是设计方向；当前通过 AgentRuntime、AgentDelegationTool 和原生响应实现受限委派，深度默认 4，可由 AgentExecutionLimits 覆盖。

## 目标

让业务应用能注册多个职责明确、配置相互隔离的 Agent，并由一个协调 Agent 按请求把工作交给一个或多个专职 Agent。每个 Agent 可有自己的模型请求配置、工具集合、回答策略和可选记忆；一次用户任务仍有统一的执行记录、预算、取消和最终交付。

首期建议采用 Supervisor/Worker：Supervisor 理解请求并决定是否委派；Worker 只完成委派的子任务并返回结构化结果。首期限制委派深度为 1、顺序执行 Worker，不引入自由循环的 Agent graph、并行规划、可视化编排器或持久化任务调度。

## 当前基础与缺口

平台已有 `AgentRequestExecutor`、`AgentRequestContext`、`AgentChatService`、`AgentToolResolver`、工具分组、`EvidencePolicy` 和 `AgentSseSupport`。工具组根据请求选择 `ToolCallback` 集合，不表示 Agent 注册、Agent 路由或 Agent 间委派。

`AgentChatServiceFactory` 已支持为不同 Agent 显式创建服务，各自绑定 `ChatClient`、`AgentToolResolver` 和 `EvidencePolicy`；省略工具时为空，省略策略时使用新的通用策略。自动配置不汇总容器全部 provider；定义 Bean 自动注册，有单一候选定义时提供默认服务。无定义且有单一候选 Client 时创建 default 定义。业务若需要请求级证据策略，应在自己的 ChatClient 或 Agent Advisor 中显式注册；平台通过 `AgentRequestContext.from(request)` 暴露本次执行状态，不替所有 Agent 创建业务 Advisor。

learning 目前将 `WeatherAgent` 直接注入 `AgentApplicationService`，由 `ChatTaskLifecycle` 接入可选的 `AgentExecutionLifecycle<Answer>`。平台管理订阅、结果回调和终态清理；应用实现任务表更新，并通过 `ConversationGuard` 控制进程内同会话并发。同一 `conversationId` 绑定单份 `ChatMemory`，一个 task 对应一次同步或流式 Agent 调用。任务表、会话归属和匿名身份属于业务应用，不能迁入 platform-core。无需任务或记忆的 Agent 可完全省略这些业务扩展。

当前测试已覆盖两个 Agent 的 Client 选项、工具、请求上下文、证据与策略隔离，以及无数据库、无记忆的结构化结果和原生流。新增 Runtime 测试覆盖 Agent 路由、配置替换及元数据和事件隔离；委派、共享预算、根/子执行关系和取消传播已有确定性测试覆盖。下文未落地设计仅供后续评估。

## 领域对象边界

建议首期按以下职责分层，名称是设计词汇，不是既定 Java API：

| 概念 | 职责 | 归属 |
| --- | --- | --- |
| AgentDefinition | Agent ID、ChatClient/模型请求配置、工具 resolver、Agent 级 advisor、可选回答策略与记忆策略 | spring-ai 模块的配置对象；业务创建定义 |
| AgentRegistry | 按稳定 Agent ID 查找定义，启动时检查重复 ID、缺失引用及非法委派目标 | spring-ai 模块 |
| AgentInvoker | 用指定 Agent 和本次 invocation context 执行一次调用，返回结构化结果/事件 | spring-ai 模块 |
| AgentCoordinator | 运行 Supervisor，接受显式委派并收集子 Agent 结果 | spring-ai 模块；首期只支持一种协调策略 |
| AgentRunContext | 根/父执行 ID、当前 Agent ID、请求 trace、截止时间、共享预算、取消信号及显式传入的可信上下文 | core 定义稳定字段，Spring AI 适配层负责传播 |
| AgentResult / AgentEvent | 表达 Agent 结果、子执行状态和流式阶段；Agent 回答与工具证据分开 | core 定义与框架无关协议，web 负责 HTTP/SSE 映射 |
| Conversation / Task | 会话所有权、持久化历史、用户任务记录、恢复规则 | 业务应用 |

Agent ID 仅标识能力配置，不是用户身份、租户、权限或数据范围。应用必须在请求入口鉴权，并只把允许下游使用的可信上下文传给协调器和指定 Worker；Worker 的工具仍需在业务系统执行最终授权。

## 运行关系

```mermaid
flowchart TD
    HTTP[业务 HTTP / SSE] --> APP[业务应用入口\n鉴权、会话、任务]
    APP --> COORD[AgentCoordinator\nSupervisor]
    COORD --> REG[AgentRegistry]
    REG --> INV[AgentInvoker]
    INV --> W1[Worker Agent A\n独立模型配置、工具、策略]
    INV --> W2[Worker Agent B\n独立模型配置、工具、策略]
    W1 --> TOOLS[AgentToolResolver\n每个 Agent 自己的工具集合]
    W2 --> TOOLS
    COORD --> RESULT[AgentResult / AgentEvent\n父子执行关联]
    RESULT --> APP
    APP --> WEB[AgentSseSupport / 业务协议]
```

请求路径建议为：

1. 业务入口创建或确认会话与任务，校验主体对该会话的访问权。
2. 平台启动根执行，创建共享 deadline、总预算、取消信号和父执行 ID。
3. Supervisor 仅获得明确声明可委派的 Agent 工具/能力；注册表不自动把所有 Agent 暴露给每个 Supervisor。
4. 每次委派创建 child execution，使用目标 Agent 自己的 ChatClient 配置、工具 resolver、Advisor 和策略；child 不继承完整对话记忆或所有父级工具。
5. child 返回结构化结果和独立证据；Supervisor 可以摘要或继续委派。根执行结束后业务应用持久化最终 task result。

## 关键设计决策

### Agent 配置与策略

当前 factory 已将文本策略绑定到各 Agent 服务，支持平台默认策略或业务提供的 EvidencePolicy；原生执行器不应用文本策略。后续 Agent 配置沿用这一边界。证据拦截仍是平台通用机制，天气 `success=false` 仍由 learning 这样的业务策略解释。策略 Advisor 只在需要的 Client 中注册。

稳定、可复用的 Spring AI Advisors 放在该 Agent 的 ChatClient 配置里；单例 Advisor 可通过 `AgentRequestContext.from(request)` 读取执行 ID 和本次证据，无须只为取得请求状态而每次重建。Advisor 不在实例字段中保存请求状态。未来只有确实需要独立可变状态时，才引入请求级 Advisor 工厂；首期不建立通用插件市场或全局 Advisor 注册器。

### 工具与 Agent 委派

AgentRegistry 与 AgentToolGroupRegistry 是两种目录：前者管理可被委派的 Agent，后者管理某个 Agent 可调用的工具。每个 Agent 绑定自己的 resolver；Supervisor 的委派目标显式配置，不能靠拼接工具组名称来推导。

首期建议将 Agent 委派封装成带校验的专用 Spring AI tool callback，让 Supervisor 按模型的工具调用协议选择目标；该 callback 内部调用 AgentInvoker，而不是绕过平台直接创建另一个 ChatClient。这样保留模型选择工具/专职 Agent 的自然调用方式，同时每次委派都能建立 child execution。若 child 需要原生流式交付，应由 AgentEvent API 支持，不把嵌套 Flux 文本伪装成普通字符串工具结果。

Agent 返回值需区分 `answer`、`status`、`evidence` 与 `childRuns`。Worker 的回答本身不是 `ToolEvidence`，也不能因为 Worker 执行成功就当作事实证据；Supervisor 对 Worker 结果的可信度由应用策略决定。

### 记忆

首期默认只有 Supervisor 读写用户主会话记忆。Worker 收到本次委派问题和显式选择的上下文，不自动读写用户主记忆，也不接收未筛选的整段对话。需要跨任务记忆时再由业务为特定 Agent 配置独立 namespace，键至少区分 `conversationId + agentId`，权限与删除生命周期由业务定义。

一次用户任务只由业务入口创建一个 task。平台记录根和 child execution 的关联；不要让每个 Worker 各自写入业务 task 表。Worker 失败是否导致根任务失败、Supervisor 是否可降级或重试，由协调策略与业务错误策略明确决定，并保留 child 失败状态。

### 预算、超时与取消

当前每个 `AgentRequestExecutor` 独立生成执行 ID、超时边界和 `EvidenceTrace`。多 Agent 不能让每个 child 都重新获得完整期限或工具预算。根上下文应有一个总 deadline 和共享预算；child 可以分配子预算，但消耗必须扣减总预算。首期至少限制最大 child 数、委派深度和单次执行时长。

根取消必须传播到当前 child，停止后续委派并尽力取消模型订阅；取消不表示远端模型或已经开始的业务操作必然停止。每个 child 的超时、失败、取消和正常完成都要有独立终态，并归并到根结果中。

### 执行事件与 SSE

现有 `AgentStreamEvent` 只有根 execution 的 Start/Delta/Complete，不含 Agent ID 和父子关系。多 Agent 事件至少应能识别 root execution、child execution、agentId、阶段以及最终 AgentResult；Web 模块再负责事件名、payload 和心跳。业务仍负责会话授权、task 持久化和对外字段脱敏。

不要让 Worker 的 delta 默认直接混入用户主回答。首期默认只向客户端流式发送 Supervisor 的最终面向用户正文；child 的进度可以作为独立、可选的状态事件展示。若业务不展示内部 Agent 进度，也要保留服务端父子执行观测。

## 建议分期

1. **领域契约**：确定 AgentDefinition、AgentRegistry、AgentRunContext、AgentResult 和 AgentEvent；补启动时配置校验。
2. **两个 Agent 的最小运行时**：加入 Supervisor 和两个确定性 Worker，验证不同模型配置、工具集合、每 Agent 策略及 evidence 隔离。
3. **委派与治理**：实现 Agent callback、parent/child execution、共享预算、deadline、失败语义和取消传播；先顺序、深度 1。
4. **业务接入**：learning 增加第二个真实业务 Agent，验证主会话记忆归属、任务记录、SSE 和业务权限边界。
5. **再评估扩展**：只有实际需求出现后，再做并行委派、递归委派、计划图、Worker 私有长期记忆或断线恢复。

## 首期验收

- 同一应用注册两个 Agent，配置不同的模型请求、工具集合和回答策略；请求能精确调用预期 Agent。
- Worker 工具证据只归属该 child，不能串到并发请求或其他 Agent。
- Worker 无证据/业务策略拦截时，不把原始正文写入用户主会话记忆；未启用策略的 Agent 不被该 Advisor 影响。
- 根与 child execution ID、Agent ID、终态及工具记录能关联；SSE 最终结果包含完整根级结果。
- 根 budget/deadline 对所有 child 生效，取消当前 Worker 后不再启动下一个 Worker；已执行副作用不被误报为回滚。
- 同一用户会话并发规则、任务持久化、会话归属依旧由业务层控制；平台不自行推断 owner、tenant 或权限。
- 使用确定性模型/工具替身覆盖路由、子调用、异常、超时、取消、预算耗尽及记忆隔离，不以真实模型输出作为确定性测试断言。

## 待确认的产品决策

- 多 Agent 首期是 Supervisor 动态选择 Worker，还是业务规则先选定 Agent？本文建议先做显式 Supervisor 委派，同时保留业务直接调用单个 Agent 的入口。
- 用户是否需要看到 Worker 执行状态？本文建议默认隐藏 Worker 正文，只可选展示状态事件。
- Worker 的长期记忆是否属于首期？本文建议首期只传显式上下文，不启用 Worker 长期记忆。
- 是否需要并行 Agent 调用？本文建议首期不支持，以先验证父子结果、预算与取消语义。

这些决策会影响对外事件协议和协调器 API；在它们确认前不应冻结 Java API，也不应把当前单 Agent 接口直接扩写成隐式递归调用。
