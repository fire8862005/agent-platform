# Agent 接入路线与能力边界

`MessageWindowChatMemory` 保存最近消息；Advisor 把它装入请求。它不负责认证、业务事实、任务进度、工具权限、跨系统一致性或答案质量。把更多消息交给模型，也不能保证模型正确使用数字和约束。

| 场景 | 建议组合 | 应用仍需实现 |
| --- | --- | --- |
| 简单：短问答、只读单工具 | AgentDefinition + Runtime、按需使用 `AgentContextSupport.configure`、必要的窗口记忆、工具白名单、超时与长度限制 | 可信身份、会话隔离、业务授权、错误协议、基础质量用例 |
| 一般：知识库问答、多步查询、结构化委派 | 上述能力 + `AgentContextSupport` 提供的预算与上下文接线、RAG 来源采集、GuardedToolCallback、显式 Brief/Findings 交接 | 文档清洗/分块、租户过滤、混合检索/重排选择、无来源处理、检索召回与回答正确率评测 |
| 复杂：订票、点餐、审批、跨轮任务 | 上述能力 + TaskAgentSupport、TaskStatePatchExecutor（严格版本写入）或 TaskStatePatchCoordinator（字段冲突/显式重基）、TaskOperationExecutor；需要跨进程停放时再加 TaskRunStore：等待交互、审批状态和事件游标；可运行 `samples/booking-agent` 的 BookingRunDemo 查看输入/审批恢复 | 业务 DTO/状态机、自然语言解析、冲突策略、澄清文案、认证/授权和谁来确认、外部服务幂等契约、队列调度与人工处置 |

复杂程度由“跨轮状态、外部副作用、恢复要求”决定，不由 Agent 数量决定。固定流程用代码/状态机更容易校验；模型用于理解和提出操作，多 Agent 仅在独立专业任务确有收益时使用。

复杂任务能力已覆盖状态、补丁和持久化交互协议；业务侧接线成本及 API 简化路线单独见[业务 Agent 开发体验评估](business-agent-api-assessment.md)。

### 可恢复交互的职责边界

框架层的 `TaskRunStore`/`JdbcTaskRunStore` 保存应用提供的任务 DTO、通用运行状态、待处理交互和递增事件游标，并以 CAS 和事务保护状态与事件；`TaskRunLifecycle` 提供显式状态转换，`TaskRunStreamSupport` 仅封装正常完成路径的流式启动、CAS 和交互事件交付。Web 层的 `TaskOwnerResolver` 是从已认证主体解析 `TaskKey` 的 SPI，`TaskAccessAuthorizer` 是接入现有任务 ACL 的钩子，`TaskRunSseSupport` 只解析续传游标并包装应用投影后的事件。它们不执行登录或 JWT 验证、不替应用决定 ACL、不解析自然语言、不决定审批、更不会自动重启 Agent；认证主体可以来自 Spring Security、Sa-Token、Session、网关或自建认证上下文。接入示例见 [认证主体接入](authentication-integration.md)。

业务应用保留自己的 DTO、状态阶段、字段/审批规则、输入校验、何时恢复 Agent、事件展示和数据保留策略。`BookingRunFlow` 与 `LegalCaseTaskFlow` 是两个领域各自的流程适配器；订票规则属于 booking 样例，案件材料及人工审阅规则属于 legal 样例。demo-app 使用固定本地演示 owner 和 H2 文件库，只演示 HTTP 接线，不能作为生产认证或存储配置。当前框架主链路和 booking/demo 样例不启动 Redis 或 MySQL；部署确实需要中间件时，统一接入现有 `quick-redis`、`quick-postgres` 服务，由应用提供连接、迁移、备份和数据保留配置。`samples/ruoyi-mcp-adapter` 的 MySQL/Redis Compose 只是可选的 RuoYi 联调夹具，不属于框架运行时，也没有在本次订票链路中启用。

流式回答中，普通 `Delta` 是展示内容，`InteractionRequested` 是要求用户继续输入或审批的动作事件。框架只传递 `AgentContentFormat`、交互 ID、类型和提示；默认 `PLAIN_TEXT`，业务请求可声明 `MARKDOWN`，由前端安全渲染。模型输出的文案、Markdown 选择、澄清条件和等待时机由业务 Agent 决定，框架不把普通文本猜成交互，也不把订票日期语义下沉到通用层。


`TaskRunStreamSupport` 是可选的持久任务流接线，不属于普通 Agent 路径。它在订阅时先 CAS 启动 run，再调用 Agent；上游正常结束后由业务回调决定下一状态，框架原子写入状态与 event 后才发出 `Complete` 和可选的待交互事件。它不自动回停 Agent 错误或取消，不提供取消 fencing；这两类恢复仍由应用显式设计。

该能力是持久任务交互与事件日志，不是工作流运行时：不含队列、租约、定时器、崩溃时模型/工具调用检查点、可靠事件发布或补偿执行。短业务流程由应用状态机即可；需要这些运行时能力时再选 Temporal 或 BPMN 引擎，LiteFlow 不承担长流程恢复与调度。

普通 Agent 可用 `AgentContextSupport.configure(client, budget, sources...)` 一次接入工具循环、上下文段装配和最终预算检查；它不要求依赖 task-state。需要持久任务状态时，创建无 owner 的 `TaskAgentSupport.of(store, projection)`，通过 `support.configure(client, budget, sources...)` 追加本轮任务状态来源，再用 `support.request(owner, message)` 或 `support.request(owner, conversationId, message)` 创建请求。上下文段默认必需；应用可显式标记可省略段及优先级。预算超限时，先按优先级移除这些段；若仍超限，默认拒绝，或由应用显式提供 `ContextOverflowReducer` 缩减已装配消息，再重新估算，仍超限就拒绝。框架不内置摘要模型，也不从聊天记录自动抽取槽位或压缩必需事实；缩减策略负责保留本轮请求、业务约束和完整工具轮次。应用仍负责来源查询、权限过滤和最小字段投影。外部文档知识继续走 RAG 与来源证据，不应把 RAG 当作任务状态库。

`support.statePatches(Dto.class, reviewer)` 创建可由共享 Agent 使用的补丁入口；工具侧调用 `apply(toolContext, changes)` 时，框架从可信 ToolContext 读取本轮 owner、观察快照和版本，再交给 task-state 协调器。应用 reviewer 对比观察态和最新状态，明确返回澄清、字段冲突、拒绝、严格版本内应用或批准的无冲突重基；通过后再由 CAS 抵御审查期间的并发修改。工具外壳使用 `TaskStatePatchToolSupport.directTool(...)` 或 `proposalTool(...)`，统一严格解析、GuardedToolCallback 和结果映射。自然语言理解由模型完成，业务适配器校验模型提交的字段级提议、用户原文证据、类型和值，再转换为领域补丁；框架不维护关键词词典，也不猜测业务值。下单、提交等副作用继续使用独立操作协议。

领域不是框架能力边界。例如法律问答可以组合通用 Agent Runtime、上下文预算、应用配置的法规检索与来源证据；不需要订票服务或任务操作协议。法律材料生成若需用户确认后再提交到外部系统，才复用 `TaskStateStore<S>` 与 `TaskOperationExecutor<S, P>`，由应用提供自己的状态 DTO、确认内容校验和下游幂等接口。检索 ACL、法规版本策略和法律结论质量仍由法律应用负责。

订票样例中的“下周五”由模型原样提取为日期字段和值并提交用户原文 `evidence`，模型不会计算具体日期；Agent 提示中不提供当前日期或时区换算上下文。默认日期 normalizer 只接受 ISO-8601，无法解析时请求用户按 `YYYY-MM-DD` 澄清且不写入任务。确有业务需求时，应用通过统一的字段名到 normalizer 配置覆盖 `date`，预算、出发地和目的地也使用相同入口，不为日期或其他字段创建专用 Resolver。无法确定时仍返回澄清。框架只负责字段注册、证据、状态、可选归一化和边界，未知业务字段不会自动生效；新增或改变订票字段仍需由订票业务更新领域补丁和校验。业务审核器继续负责日期合法性、字段冲突和版本校验；task-state 不下沉订票语义，也不使用有限关键词预检。

字段注册是显式的统一 API，而不是全局自动发现式 SPI：业务提供 `FieldDefinition`、字段 map 和领域 `patchFactory`，框架负责所有字段共用的 schema、evidence、状态、normalizer、澄清和补丁边界。HTTP 交付层的统一扩展接口是 `AgentSseEventMapper<T>`；业务可在 `mapError` 中把内部执行证据转换成用户文案，同时保留原始 `EvidenceRecord` 给服务端日志和执行结果，前端只展示业务映射后的 `notice`。

## 四种信息不要混用

| 信息 | 存放位置 | 正确用途 |
| --- | --- | --- |
| 最近聊天记录 | MessageWindowChatMemory 或 context-rag 的持久会话适配 | 理解代词和对话过程；窗口淘汰后允许消失 |
| 当前任务事实 | 独立 TaskStateStore，按 tenant/subject/taskId 隔离 | 预算、日期、路线、确认状态和业务操作键；代码负责最终校验 |
| 文档知识 | RAG 索引与来源 metadata | 提供可追溯证据；不能当订单或确认状态数据库 |
| 服务端执行上下文 | AgentRequest.toolContext / TaskStateSlot | 传递可信身份、权限和本轮状态版本；不能直接序列化给模型或 MCP |

例如用户说“日期改成周五”：模型可以提出补丁，服务端需要澄清时区、具体日期，再带 expectedVersion 更新。补丁只修改日期，预算和地点保留；方案和确认失效。后续模型调用重新投影新状态，下单工具读取本轮所见版本，再核对最新数据库，陈旧请求必须失败。

## 本次落地与剩余接入

- 框架层增加可选状态存储/投影和工具边界，没有默认打开记忆、RAG 或新数据库，也没有把订票规则塞入 core。
- booking-agent 复用框架 TaskAgentSupport 和 TaskOperationExecutor，仅实现订票状态 adapter、领域校验和独立航空模拟器；覆盖订单幂等、确认失效、并发写入和故障恢复。context-rag 继续负责会话、检索和结构化交接教学。
- legal-agent 样例使用同一套任务状态与 Agent Runtime 组合案件摘要、法规检索和来源证据；法律问答没有外部副作用，因此不引入 TaskOperationExecutor。两个领域的接线分别见 [booking-agent](../samples/booking-agent/README.md) 和 [legal-agent](../samples/legal-agent/README.md)。
- 普通与任务 Agent 共用 `AgentRequest.withImage(byte[])` 输入经校验的 PNG/JPEG；不要求引入上传服务、业务状态或新的媒体配置。视觉模型、上传授权、模型专用估算和数据保留仍归应用，见 [图片接入](api-quickstart.md#图片输入)。公开 API、样例和验收测试的对应关系见 [交付追踪](business-agent-api-assessment.md#交付追踪)。
- AgentExecutionScope 的预算、期限和取消属于进程内治理。TaskStateStore 能恢复任务事实，不能替代通用持久化 workflow 的 checkpoint、队列调度、租约、定时唤醒、补偿与运维。需要这些时接入工作流/作业系统。
- `TaskRunStore` 补充了跨进程等待输入/审批、CAS 生命周期更新和事件游标续传；它不会恢复崩溃时正在运行的模型/工具调用，也不提供队列、租约、定时唤醒、可靠事件投递或副作用补偿。当前 BookingRunFlow 与自然语言补丁是一条短状态机，暂不需要 LiteFlow 或通用工作流引擎。只有业务要求持久化长流程自动推进、定时器、跨服务重试/补偿、分布式租约或运行运营时，才引入引擎：代码优先的持久化执行可先评估 Temporal；需要 BPMN、业务人员配置或人工任务运营时评估 Flowable/Camunda；LiteFlow 适用于可动态配置的业务规则链，不替代长流程运行时。
- 生产还需要按部署验证数据库迁移、连接池、加密备份、状态 schema 演进、分布式配额、生产向量库和检索 ACL；按业务建立真实模型评测、成本/延迟指标与故障告警。
- GuardedToolCallback 的结果投影先于模型及外层 Evidence；工具参数依旧可能被证据记录，不应放秘密。它不提供任意 JSON 业务 schema 校验，也不控制适配器读取前的内存。
- “回调正常返回”“存在来源”“已下单成功”是不同状态。以服务端任务状态和下游回执判断订单；Prompt、证据状态和模型回答都不能代替它。

本地行为测试验证确定性约束和执行边界，不代表真实 LLM 的抽取/规划质量，也不构成生产认证。

## 暂不下沉的能力

用户画像的同意、来源、纠错、过期和删除依赖应用的身份体系、隐私政策及数据存储；框架不应替应用决定这些语义，也不应默认持久化画像。应用可用 `ContextSectionSource` 注入已获授权且经过最小化投影的画像摘要，并在自己的画像服务中处理同意撤回、纠错和删除。当前没有统一且跨领域稳定的画像生命周期协议，因此不新增框架级 `ProfileStore`。

真实模型质量评测同样依赖应用的标注数据、任务判分标准和模型/提示词/知识库版本。`samples/context-rag` 的召回率与 MRR 测试使用确定性的合成 Embedding，只验证检索接线和排序逻辑，不能代表真实 Embedding 或生成答案的质量。应用应在独立的评测测试或 Maven profile 中，以有标签用例分别评估抽取/规划、检索召回与排序、答案正确性/依据性，并记录模型、提示词、索引版本以及成本和延迟；不要把在线 Judge 或模型调用默认塞进运行时路径。

目前保留应用自有评测最易理解，也避免框架为不同业务强设数据格式和评分标准。只有多个独立模块开始重复相同的离线用例运行、评分和报告机制时，才考虑抽出可选的开发/测试模块；领域数据、评分器和模型凭据仍由应用提供。
