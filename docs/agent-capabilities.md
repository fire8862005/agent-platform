# Agent 接入路线与能力边界

`MessageWindowChatMemory` 保存最近消息；Advisor 把它装入请求。它不负责认证、业务事实、任务进度、工具权限、跨系统一致性或答案质量。把更多消息交给模型，也不能保证模型正确使用数字和约束。

| 场景 | 建议组合 | 应用仍需实现 |
| --- | --- | --- |
| 简单：短问答、只读单工具 | AgentDefinition + Runtime、按需使用 `AgentContextSupport.configure`、必要的窗口记忆、工具白名单、超时与长度限制 | 可信身份、会话隔离、业务授权、错误协议、基础质量用例 |
| 一般：知识库问答、多步查询、结构化委派 | 上述能力 + `AgentContextSupport` 提供的预算与上下文接线、RAG 来源采集、GuardedToolCallback、显式 Brief/Findings 交接 | 文档清洗/分块、租户过滤、混合检索/重排选择、无来源处理、检索召回与回答正确率评测 |
| 复杂：订票、点餐、审批、跨轮任务 | 上述能力 + TaskAgentSupport、TaskStatePatchExecutor（严格版本写入）或 TaskStatePatchCoordinator（字段冲突/显式重基）、TaskOperationExecutor：确认期限、执行声明、操作键与回执核查 | 业务 DTO/状态机、自然语言解析、冲突策略、澄清文案、认证/授权和谁来确认、外部服务幂等契约、调度与人工处置 |

复杂程度由“跨轮状态、外部副作用、恢复要求”决定，不由 Agent 数量决定。固定流程用代码/状态机更容易校验；模型用于理解和提出操作，多 Agent 仅在独立专业任务确有收益时使用。

普通 Agent 可用 `AgentContextSupport.configure(client, budget, sources...)` 一次接入工具循环、上下文段装配和最终预算检查；它不要求依赖 task-state。需要持久任务状态时，`TaskAgentSupport.configure` 在该通用入口上追加本轮任务状态来源。上下文段默认必需；应用可显式标记可省略段及优先级。预算超限时，先按优先级移除这些段；若仍超限，默认拒绝，或由应用显式提供 `ContextOverflowReducer` 缩减已装配消息，再重新估算，仍超限就拒绝。框架不内置摘要模型，也不从聊天记录自动抽取槽位或压缩必需事实；缩减策略负责保留本轮请求、业务约束和完整工具轮次。应用仍负责来源查询、权限过滤和最小字段投影。外部文档知识继续走 RAG 与来源证据，不应把 RAG 当作任务状态库。

`TaskAgentSupport.statePatches(Dto.class, reviewer)` 可创建与 owner 绑定的补丁入口；工具侧调用 `apply(toolContext, changes)` 时，由框架从可信 ToolContext 读取本轮观察快照和版本，再交给 task-state 协调器。应用 reviewer 对比观察态和最新状态，明确返回澄清、字段冲突、拒绝、严格版本内应用或批准的无冲突重基；通过后再由 CAS 抵御审查期间的并发修改。工具可用 `TaskStatePatchToolSupport.authorize` 复用输入边界，并用 `TaskStatePatchToolSupport.toToolResult` 输出统一的结构化补丁结果。自然语言解析、补丁字段语义、冲突判断和领域不变量由应用提供；框架不自动抽取槽位，也不会静默重放旧补丁。下单、提交等副作用继续使用独立操作协议。

领域不是框架能力边界。例如法律问答可以组合通用 Agent Runtime、上下文预算、应用配置的法规检索与来源证据；不需要订票服务或任务操作协议。法律材料生成若需用户确认后再提交到外部系统，才复用 `TaskStateStore<S>` 与 `TaskOperationExecutor<S, P>`，由应用提供自己的状态 DTO、确认内容校验和下游幂等接口。检索 ACL、法规版本策略和法律结论质量仍由法律应用负责。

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
- AgentExecutionScope 的预算、期限和取消属于进程内治理。TaskStateStore 能恢复任务事实，不能替代通用持久化 workflow 的 checkpoint、队列调度、租约、定时唤醒、补偿与运维。需要这些时接入工作流/作业系统。
- 生产还需要按部署验证数据库迁移、连接池、加密备份、状态 schema 演进、分布式配额、生产向量库和检索 ACL；按业务建立真实模型评测、成本/延迟指标与故障告警。
- GuardedToolCallback 的结果投影先于模型及外层 Evidence；工具参数依旧可能被证据记录，不应放秘密。它不提供任意 JSON 业务 schema 校验，也不控制适配器读取前的内存。
- “回调正常返回”“存在来源”“已下单成功”是不同状态。以服务端任务状态和下游回执判断订单；Prompt、证据状态和模型回答都不能代替它。

本地行为测试验证确定性约束和执行边界，不代表真实 LLM 的抽取/规划质量，也不构成生产认证。

## 暂不下沉的能力

用户画像的同意、来源、纠错、过期和删除依赖应用的身份体系、隐私政策及数据存储；框架不应替应用决定这些语义，也不应默认持久化画像。应用可用 `ContextSectionSource` 注入已获授权且经过最小化投影的画像摘要，并在自己的画像服务中处理同意撤回、纠错和删除。当前没有统一且跨领域稳定的画像生命周期协议，因此不新增框架级 `ProfileStore`。

真实模型质量评测同样依赖应用的标注数据、任务判分标准和模型/提示词/知识库版本。`samples/context-rag` 的召回率与 MRR 测试使用确定性的合成 Embedding，只验证检索接线和排序逻辑，不能代表真实 Embedding 或生成答案的质量。应用应在独立的评测测试或 Maven profile 中，以有标签用例分别评估抽取/规划、检索召回与排序、答案正确性/依据性，并记录模型、提示词、索引版本以及成本和延迟；不要把在线 Judge 或模型调用默认塞进运行时路径。

目前保留应用自有评测最易理解，也避免框架为不同业务强设数据格式和评分标准。只有多个独立模块开始重复相同的离线用例运行、评分和报告机制时，才考虑抽出可选的开发/测试模块；领域数据、评分器和模型凭据仍由应用提供。
