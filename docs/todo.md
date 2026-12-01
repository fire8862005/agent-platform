# Agent 平台与 MDS 助手 TODO

更新日期：2026-11-22。本文是后续事项和完成状态的唯一跟踪入口。状态只代表仓库当前可验证实现，不代表生产部署验收。

## 跟踪状态

| 方向 | 状态 | 当前实现与缺口 |
| --- | --- | --- |
| MDS 对话持久化与调用审计 | 代码及 Docker MySQL 验收完成，MaxKey 单账号联调基本完成 | MDS 查询审计只记录 request ID、MDS 账号、planner 意图、能力、结果、来源、数量、耗时和错误码。MySQL 8.4.3 独立测试库已验证存储重建、身份隔离和 revision 冲突；真实 MaxKey OIDC 登录后，`flow.latest` 及带历史标识的 `flow.step.overview` 追问均成功写入。不含唯一版本标识的追问返回 `QUERY_CLARIFY` 且未写入历史。单会话删除已通过真实账号验证，应用随后自动新建空会话；仍需完成真实身份间隔离、清空本人全部会话及运行中实例重启验收，并核对部署数据库的备份与保留策略。 |
| 可观测性和成本统计 | 框架机制及 MDS 业务聚合完成，成本规则待定义 | Agent 执行已有 Observation/Event 机制，并新增通用执行测量出口和 Micrometer 适配，覆盖耗时、结果状态、工具调用量及 provider 明确返回的 token。MDS 查询指标已按 capability、intent、受控 source_group 和 outcome 聚合；成本核算和预算告警尚未完成。 |
| 基于真实 MDS 资料的 RAG | 暂缓 | 仓库未发现已确认可用于生产问答的 MDS 工艺、操作或设备知识资料。不得用教学资料或生成内容替代真实来源。等待资料负责人、权限范围、版本和更新规则明确后再接入。 |
| 受控工作流、人工确认与结果回写 | 框架机制已具备，MDS 待业务场景 | `task-state` 已提供版本 CAS、待交互/审批、受控外部操作和回执恢复机制，Booking/Legal 有样例。MDS 助手当前为只读，没有经业务确认的写入场景、接口和授权规则。 |
| 多模型路由与安全降级 | 部分具备 | `AgentRuntime` 可按 Agent ID 路由到不同 `AgentDefinition`。这不是同一请求的模型供应商选择或故障切换。模型资格、切换条件、重试限制、数据分类和降级答复策略尚未形成通用机制。 |
| 报表与异常预警 | 未开始 | 已有查询审计和运行指标，但没有业务报表、异常定义、阈值、通知对象和告警闭环。 |
| NL2SQL | 暂缓评估 | 当前优先使用 `BusinessQueryCatalog` 白名单能力和业务 API。尚无经业务确认的语义视图、字段权限和查询预算，不应让模型生成的任意 SQL 直连生产库。 |
| 查询目录生命周期观察接口 | 待验证 | `BusinessQueryCatalog.execute` 没有框架级观察回调。待第二个独立业务应用实际复用该目录并确认指标需求后，再评估通用接口。 |
| 流式执行生命周期钩子增强 | 按需待定 | `AgentExecutionLifecycle`、`AgentRequest.prepare`、`ExecutionEventSink`、`TaskRunStreamSupport` 和 `streamExecution().toolsDrained()` 已覆盖绝大部分业务钩子；尚缺 `streamExecution` 的 `lifecycle` 重载以及 `answerStream` 的逐片 `Delta` 同步拦截钩子，待真实业务出现明确共性需求后再补，详见[执行生命周期与业务钩子指南](execution-hooks.md)。 |
| RAG 检索与引用治理积木 | 框架积木已落地，业务评测与解析按需接入 | `agent-platform-spring-ai` 的 `rag` 包已提供 `HybridDocumentRetriever`、`RrfDocumentJoiner`、`CitedQueryAugmenter`、`CitationVerifier`、`ResilientDocumentPostProcessor`、`ResilientQueryTransformer`、`SynonymQueryTransformer` 与 `StructuredChunker`；文件格式解析器（PDF/Word/Excel）、按租户/ACL 隔离的语义缓存、离线金标准评测集以及 `maintenance/boot-3.5` 分支同步按需推进。 |

## 后续工作

### MDS 对话持久化与审计闭环

- [x] 查询审计落库，并验证审计存储失败不改变查询响应。
- [x] 查询计数、耗时和结果数量接入 Micrometer/Prometheus，管理端点默认仅绑定 loopback。
- [x] 接入服务端聊天历史存储。身份从认证后的 OIDC issuer/subject 取得，会话 ID 由服务端生成且只用于定位，不作为授权凭据；owner 仅以摘要写入存储。
- [x] 验证成功轮次持久化、重启恢复、issuer/subject/会话隔离、并发 revision 冲突、历史读取及删除；测试在 H2 和模拟的 MaxKey OIDC claims 上运行。
- [x] 在 Docker MySQL 8.4.3 的独立 `_test` 库验证 JDBC 持久化重建、issuer/subject 隔离及并发 revision 冲突，测试身份和临时库均已清理。
- [x] 使用 Docker MaxKey 的一次性账号完成 OIDC 登录及 `flow.latest` 查询，随后成功执行 `assistant.capabilities`；MySQL 确认两轮写入且 revision 为 2。不含唯一版本标识的追问返回 `QUERY_CLARIFY`，没有污染历史。
- [x] 通过真实 MaxKey 会话删除单个测试会话；MySQL 问答轮次归零，前端按设计创建新的空白会话。
- [x] 使用带唯一版本标识的首轮问题完成真实追问；MySQL 确认 `flow.latest` 与 `flow.step.overview` 两轮成功写入，revision 为 2。
- [x] 业务规则已确定：90 天滚动保留，支持删除单个会话和清空本人全部会话，planner 最多接收最近 10 轮作为追问上下文。历史只用于解析当前问题，业务数据每轮从 MDS 重新授权查询。
- [x] planner 窗口由 JDBC 直接读取最近 10 个完整轮次；`MDS_PLANNER_CONTEXT_WINDOW` 默认 8192，预留 96 个输出 Token 和 512 个安全余量，超预算时在调用模型前停止规划。
- [x] 追问标识补全仅继承上一轮问题中的唯一版本标识；本轮新标识优先，多个/旧轮次标识和 planner 不一致提案拒绝查询。
- [ ] 使用第二个真实 MaxKey 测试身份验证 issuer/subject 隔离；验证清空本人全部会话和运行中实例重启后的恢复；核对部署侧备份与数据库保留策略。
- [x] 聊天正文与调用审计分开存储和授权；审计 schema 不包含问答正文或结构化查询行。

### 可观测性与成本

- [x] 记录 MDS 查询能力、结果状态、耗时和结果数量，并限制指标标签基数。
- [x] 框架提供执行测量 recorder 和 Micrometer 适配，记录执行耗时、成功/阻断/失败/超时/取消、工具调用量及已知 input/output/total token；provider 未提供 usage 时记录 unknown，不做估算。
- [x] 核实本地 Ollama `qwen3:1.7b` 返回实际 token usage（`prompt_eval_count`、`eval_count`）；框架 lifecycle 示例覆盖同步、流式累计、零 usage 和未知 usage。其他 provider 及 Spring AI 适配仍需分别核实。
- [x] 在不采集问题正文、模型输出或凭据的前提下，MDS 应用按 capability、intent、受控 source_group 和 outcome 聚合查询用量；框架提供 Agent、模式、结果和模型维度。
- [ ] 由部署方提供模型价格表和计费周期，业务方确定预算、告警阈值及降级策略。框架不内置价格或业务额度。

### 基于真实 MDS 资料的 RAG

- [ ] 暂缓实施，直到业务提供真实资料及其负责人、访问范围、版本发布和撤回规则。
- [ ] 条件满足后复用现有 Context RAG 的分块、暂存验证、显式发布、权限过滤和来源返回机制，再由 MDS 适配层提供资料读取与授权。
- [ ] 以真实问题集验收召回、来源准确性、权限隔离、版本切换和撤回。检索命中本身不作为回答正确的证明。

### 受控工作流与结果回写

- [x] 框架提供任务状态 CAS、人工交互、审批门控、外部操作幂等键和不确定回执恢复机制。
- [ ] 由 MDS 业务方选定一个真实、可验证的写入场景，确认操作者权限、审批规则、目标 API、幂等语义、回滚或补偿方式。
- [ ] 在业务契约明确后，以应用定义领域状态和决策，以框架执行通用并发门控、确认和回执生命周期。

### 多模型路由与安全降级

- [x] Agent ID 到 AgentDefinition 的路由和有界执行能力已存在。
- [ ] 明确是否有真实的多 provider/多模型运行需求及允许切换的请求类别。
- [ ] 若确认有共性，再评估框架级模型选择/故障切换扩展点。业务应用提供模型资格、数据分类和降级答复规则；框架负责限次、超时、取消和执行记录。
- [ ] 测试 provider 超时、限流、结构化输出不兼容、工具调用中断和不可重试副作用场景，禁止自动重复已产生副作用的工具。

### 报表与异常预警

- [ ] 由 MDS 业务方定义要发现的异常、口径、统计窗口、阈值、责任人和处理闭环。
- [ ] 在指标数据来源和质量验收后，再实现报表及告警接线。框架可提供指标和事件机制，不解释业务异常含义。

### NL2SQL

- [ ] 暂不接生产数据库任意 SQL。只有业务确认只读数据集、语义模型、租户/行列权限、最大扫描量和审计要求后才重新评估。
- [ ] 若进入验证，先对只读副本或受控视图做原型；SQL 解析/限制、超时、行数上限和权限校验必须在服务端执行，模型输出不能构成授权。
- [ ] 与 `BusinessQueryCatalog` 方案比较覆盖率、可解释性、权限风险和维护成本后，再决定是否形成框架通用机制。

### 框架查询观察扩展

- [ ] 第二个独立业务应用复用 `BusinessQueryCatalog` 并提出相同生命周期指标需求后，再设计不依赖 Micrometer 的观察接口及 Spring 适配。
- [ ] 通用事件只包含业务提供的 capability ID、执行结果、耗时和结果数量；不得包含参数、凭据、用户身份或领域错误解释。观察回调失败不能改变查询结果。

### 流式执行生命周期钩子增强（按需触发）

- [ ] 当真实业务同时需要 `AgentClient.streamExecution(request)` 的 `toolsDrained()` 信号与 `AgentExecutionLifecycle<AgentClient.Answer>` 回调时，再补充接收 `Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>>` 的重载，避免提前引入零调用方 API。
- [ ] 当多个独立业务出现对 `answerStream` 中单个 `Delta` 片段做同步内容审核、脱敏或改写的共性需求时，再评估是否增加流式分片拦截钩子；在此之前继续使用 `chatResponseStream(request, lifecycle)` 或在上游 `Flux` 上组合操作符。
- [ ] 如未来有应用将 `TaskRunStreamSupport` 部署到纯非阻塞 WebFlux 运行时（非 Servlet 容器），需验证 `claim.get()` 的订阅线程调度，避免阻塞 Netty 事件循环线程。

### RAG 检索治理后续演进（按需触发）

- [x] 在 `agent-platform-spring-ai` 落地基于 Spring AI 原生接口的 RAG 治理积木（混合检索并发超时降级、RRF 融合、改写/重排超时保护、领域同义词扩展、`[1]..[N]` 溯源与核验、结构化与父子分块）。
- [ ] 待实际知识库业务接入后，按业务形态选配 PDF/Word/Excel 文档解析器、租户/ACL 隔离的语义缓存与离线召回/忠实度回归评测集。
- [ ] 后续需要时再将 `agent-platform-spring-ai` 的 `rag` 治理积木同步到 `maintenance/boot-3.5` 分支。

## 建议的下一阶段

**MDS 多轮对话持久化已完成代码、Docker MySQL 存储及 MaxKey 单账号多轮查询验收，RAG 继续暂缓。** 框架提供 `AgentConversations` 身份隔离键和 Spring AI `ChatMemory` 接入机制；MDS 应用配置滚动保留期限、删除流程和追问窗口，并在同一应用数据库事务中以 revision CAS 提交完整问答轮次。真实 MaxKey 已验证 OIDC 登录、带历史标识的两轮成功查询、缺少唯一版本标识时的追问澄清及单会话删除；第二身份隔离、清空本人全部会话及运行中实例重启仍待验证。调用审计继续只保存元数据。

对话持久化验收后，下一步是把已确认的 provider token usage 接入平台级无正文用量聚合。先覆盖模型、Agent 和执行结果等低基数维度，再由部署方提供价格表、计费周期和预算规则后评估成本与降级机制。

## 边界约定

- 框架提供身份解析、隔离、生命周期、并发控制、指标/事件扩展和受控执行机制。
- 业务应用定义领域状态、权限、字段含义、审批规则、资料范围、报表口径和可接受的降级行为。
- 所有面向用户的业务答案必须来自受授权的真实业务 API 或已批准资料，并保留可核验来源；模型输出不构成业务事实或授权决定。
- TODO 只有在代码、测试或明确的外部验收证据完成后才改为完成；需要业务输入的事项保持待定并记录所缺决策。
