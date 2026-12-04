# MDS 助手能力扩展

新增 MDS 业务能力时，按唯一业务定义、MDS 适配、投影和行为测试逐层接入。底层 513 个只读 class-transaction 组合是源码适配候选规模，不应自动注册为 Planner 能力或 MCP tool；当前 `MdsCapabilityCatalog` 注册 21 项业务能力（13 项单服务/单业务查询、7 项固定组合、1 项横向通用查询），不代表这些能力均已部署或均应公开为 MCP 工具。内部 Planner 选择候选与 MCP 客户端选择工具是两种调用方式；服务器端都必须验证同一业务白名单和认证后的 MDS 用户授权。可选文档问答由独立条件接线提供，使用下述可信身份和知识发布约束。

> **执行边界与 Stage 0 MCP 状态**：C1 双侧封装（`BusinessQueryCatalog` 移除公开 `capabilities()`/`Capability.handler()` 与目录全量 `execute`，改由启动装配派生 `PlannerBusinessQueryExecutor` / `ScopedBusinessQueryExecutor`；`MdsCapabilityCatalog.Metadata` 仅向 `MdsBusinessQuery` 注入不含 handler 的只读视图，并将 `assistant.capabilities` 移出业务查询目录）及 `BusinessQueryPlanExecutor` / `MdsDeadlineHttpRequestFactory` 组合整单 deadline 传递已落盘并通过单元、API 边界与本地仿真端到端测试。Stage 0 MCP 垂直切片（`MdsMcpToolAdapter` + `MdsMcpConfiguration`）默认关闭（`mds.mcp.enabled=false`），开启时默认仅暴露 `equipment.master` 与 `flow.step.overview`，并执行 `HTTP 认证 → tool ID 暴露 scope → 能力专属参数/JSON Schema → ScopedBusinessQueryExecutor 复核 → 延迟解析 MDS Bearer 凭据 → handler`。真实目标 MDS/MaxKey 环境的每用户会话桥接、权限及生产签收仍待实机联调，不以本地测试替代生产验收。
> **实现复核闭环与生产门槛**：Stage 0 的工具输入 schema、scope 检查、未知异常公开脱敏（`INTERNAL_ERROR` + 低敏诊断日志）、`assembler` 后 deadline 校验及 `string` 参数类型硬约束均已落地并通过本地测试；本阶段输出契约为稳定 JSON 文本投影（不预建 `outputSchema`/`structuredContent`），deadline 承诺范围为步骤/组装校验与单次 HTTP 剩余请求超时（非抢占式硬实时取消）。详见[实现阶段审核记录](capability-routing-architecture-review-2026-12-03.md#实现阶段复核codex2026-12-03)；目标 MDS/MaxKey 实机联调仍是生产验收前置门槛。


## 多轮会话

聊天历史由 MDS 助手应用单独持久化，身份键来自已认证 MaxKey OIDC issuer/subject 和服务端生成的会话 ID。请求体中的会话 ID 仅用于选择会话，服务端不会接受客户端提供的身份或 owner 字段。API 提供 `POST /api/conversations` 创建会话、`GET /api/conversations` 列举本人会话、`GET /api/conversations/{id}` 读取历史、`DELETE /api/conversations/{id}` 删除单条和 `DELETE /api/conversations` 清空本人会话。

当前业务规则为 90 天滚动保留，成功查询续期；定时清理到期会话及正文，到期历史不能再用于追问。用户可删除单个会话或清空本人全部会话，删除会移除该用户的会话记录和正文。成功的问答作为完整轮次写入；失败、拒绝和不完整请求不进入历史。并发请求使用 revision CAS，冲突方不会覆盖胜出轮次，也不会自动重试模型或 MDS 请求。

发起聊天查询时，JDBC 在同一会话快照中读取 revision 和最近最多 10 个已保存的完整轮次，按对话顺序交给 planner。历史读取接口仍返回保留期内的全部轮次。当前问题单独校验长度，系统指令、能力目录、历史和当前问题组装后统一检查输入 Token 预算。`MDS_PLANNER_CONTEXT_WINDOW` 配置同时用于 Ollama 和预算检查，默认为 8192，预留 96 个输出 Token 和 512 个安全余量。超过估算预算时，在调用模型前停止本次规划。

业务层仅在当前问题未提供新标识、且上一轮用户问题恰好含一个版本化标识时，允许沿用该标识；多个标识、较早轮次或 planner 提议与继承值不一致时要求澄清。历史回答不作为业务事实来源，当前请求仍重新通过能力目录、MaxKey 身份和 MDS 权限执行查询。问答记录和调用审计使用独立数据库连接配置，分别由 `MDS_CONVERSATION_JDBC_URL` 与 `MDS_AUDIT_JDBC_URL` 指定；审计只保留请求、能力、来源、数量、耗时、结果状态等元数据。会话读取与删除接口使用现有 `/api/**` 登录保护和 CSRF 校验。

通用 Agent 框架提供身份隔离会话键和 Spring AI `ChatMemory` 接入机制；具体问答字段、保留期限、删除语义及追问范围由业务应用决定。MDS JDBC 表和 API 属于业务适配层，不把 MDS 规则放进框架模块。

## 可选知识问答

MDS 已提供 `knowledge.qa` 路由，默认关闭；通过 `MDS_KNOWLEDGE_ENABLED=true`（`mds.knowledge.enabled=true`）开启。关闭时不装配知识仓库/问答 Bean，也不向 planner 提供该能力。通用检索治理位于 `agent-platform-spring-ai`，版本、CAS、授权过滤及数据库事务统一委托[可选 PG 仓库](../agent-platform-knowledge-pgvector/README.md)，DOCX 解析与业务接线保留在 MDS 样例。

### 配置与资料来源

| 配置入口 | 当前约束 |
| --- | --- |
| `MDS_KNOWLEDGE_ENABLED` | 默认 `false`，准备好模型、数据库和资料后显式开启 |
| `MDS_KNOWLEDGE_JDBC_URL`、`MDS_KNOWLEDGE_DB_USER`、`MDS_KNOWLEDGE_DB_PASSWORD` | 显式提供独立 PG/pgvector 连接；与会话、审计连接分开配置 |
| `MDS_KNOWLEDGE_EMBEDDING_MODEL`、`MDS_KNOWLEDGE_EMBEDDING_DIMENSIONS` | 默认 `bge-m3` / `1024`；实际模型输出、维度和版本 profile 必须一致 |
| `MDS_KNOWLEDGE_TENANT` | 启动导入的租户，默认取 `MAXKEY_ISSUER`；须与登录后解析的 OIDC issuer 一致 |
| `MDS_KNOWLEDGE_DOC_PATH` | 外部 DOCX 路径，默认空；仓库不分发内部文档 |
| `MDS_KNOWLEDGE_VERSION`、`MDS_KNOWLEDGE_DOC_SOURCE_ID`、`MDS_KNOWLEDGE_DOC_PROBE` | 默认 `v1` / `mds-sdd` / `Equipment`；按真实资料设置版本、来源 ID 和可命中该来源的探针 |
| `MDS_KNOWLEDGE_HNSW_EF_SEARCH` | 默认 `100`，只接受 `0..1000`；`0` 表示不设置 |

样例薄门面在启动时显式执行共享模块渲染的 DDL；生产应通过迁移工具准备数据库，不能把样例初始化当作通用迁移机制。指定非空 DOC_PATH 与 TENANT 后，启动引导调用 `stageDocx`，再以 `publish(release, null)` 尝试首次发布；启动引导将资料标为该 tenant 内公开（source subject 为 null）；主体专属资料需由可信导入入口显式限定 subject。修改资料应使用新版本号并按预期旧版本显式 CAS 发布，不把启动环境变量当作升级或回滚管理接口。迁移、事务和指纹兼容边界只在[模块 README](../agent-platform-knowledge-pgvector/README.md)维护。

### 身份、回答与验收边界

- Web 层从已认证 OIDC 用户构造 Reader：tenant 为 issuer，subject 为 OIDC subject；请求与模型不能覆盖它们。该知识租户键不是前端传入的 MDS 业务参数。
- 检索绑定该租户的生效版本及公开/本人可见性；历史答案不扩展本次访问权限。无有效证据时拒答，输出通过引用核验后才投影 `citationIndex / sourceId / headingPath / snippet`，不公开内部路径和租户元数据。
- `MdsKnowledgeConfigurationTest`、`MdsKnowledgeQaTest`、`MdsKnowledgeWebTest` 和仓库 PG 测试覆盖配置、引用、拒答及权限接线；合成 DOCX/确定性模型仅是回归夹具。真实资料批准、真实模型与业务黄金集、生产容量仍按[TODO](todo.md#基于真实-mds-资料的-rag)推进，不能由这些测试推定上线完成。

## 代码位置

- `MdsCapabilityCatalog` 集中定义业务查询的能力 ID、说明、参数格式和路由提示，并按流程、主数据、CPO 归类。
- `MdsQueries` 调用 MDS 只读接口，将响应投影为助手自己的结果记录。HTTP 路径和请求字段只在适配层定义。
- 跨接口查询在 `MdsQueries` 中定义固定执行计划，逐步调用已有适配方法，并在组装阶段关联真实返回值。当前固定组合共 7 项；不让 Planner/MCP 模型生成任意 URL、MDS 交易名、权限码或动态步骤图。
- `MdsBusinessQuery` 调用 planner 并校验业务查询和 `knowledge.qa` 提案；业务查询执行白名单计划，启用的知识问答委托 `MdsKnowledgeQa`，拒绝缺失可信 Reader 的调用。
- [MdsKnowledgeConfiguration](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java) 负责条件装配与可选启动导入；`DocxBlockParser` 解析/分块，`PgMdsKnowledgeStore` 是共享仓库薄门面，`MdsKnowledgeQa` 负责检索、预算、拒答和公开引用投影。
- `app.js` 按稳定的 `capability` 和 `displayMode` 展示表格或详情。业务查询记录保持明确字段，不让页面依赖原始 MDS JSON。
- `MdsQueriesTest` 验证接口路径、认证凭据、请求参数、投影字段和组合结果。`MdsBusinessQueryTest` 验证 planner 路由及提案边界。`MdsWebSecurityTest` 验证登录重定向、`LaunchAccess` 隔离和 CORS/CSRF 规则；`src/test/js/app.test.js` 通过 `node --test` 验证前端渲染与 SSE 解析。

## 单项查询

1. 从 MDS endpoint、权限注解、请求 DTO 和 service 实现确认接口及可见字段。
2. 在 `MdsQueries` 中新增只读适配方法和结果记录，校验返回标识与请求一致。
3. 在 `MdsCapabilityCatalog` 对应业务分组注册能力 ID、业务说明、必填参数和路由提示，并绑定适配方法。
4. 在结果页面按新的 capability 展示投影字段。
5. 添加接口行为测试和 planner 路由测试。

## 组合查询

1. 先确定用户问题需要哪些 MDS 接口及每一步依赖的真实字段，并明确该组合的最大下游调用次数、单批查询上限、超限处置策略与整单截止时间（`MdsQueries` 已通过 `BusinessQueryPlanExecutor` 与 `MdsDeadlineHttpRequestFactory` 传递整单剩余超时预算，生产超时值仍须按实机响应校准）。
2. 在 `MdsQueries` 定义固定 `BusinessQueryPlanExecutor.Plan`，每一步复用单项适配方法。
3. 组装时仅按 MDS 返回的业务标识关联结果，并严格区分“合法业务缺关联”与“子步骤执行异常”：仅当父对象不存在（短路）或下游正常成功响应但关联记录不存在时，保留原业务行并明确留空/标注未命中计数，不能补造数据；凡已执行子步骤出现 `401/403`、HTTP 200 包装的权限/会话/业务错误码、超时、`5xx`、解析失败，或超出批量上限且无显式截断契约时，必须整单 fail-closed，严禁伪装为空关联返回。
4. 在 `MdsCapabilityCatalog` 注册组合能力，并提供能说明跨接口关系的路由提示。
5. 测试每个接口调用、凭据传递、关联结果、父缺失短路、合法缺关联，以及子步骤 `401/403`/错误包/超时/超限的整单 fail-closed 行为，再验证 planner 能选中该能力。

新增业务 API 查询能力不能只改路由提示或前端文案。只有真实 MDS 接口及其权限路径已核实、响应经过适配并有对应测试后，才能加入业务查询目录。文档问答的资料批准和质量验收遵循上述知识问答边界。

## 后续扩展设计

- [MDS Assistant 能力扩展设计方案（2026-12-02）](mds-assistant-capability-expansion-design-2026-12-02.md)：覆盖 Product / LRCP / EDC 业务链路与 CN 变更单 + 通用影响面（`object.related`）的待评审方案。
- [MDS 服务能力盘点与 MCP 化建议（2026-12-03）](mds-service-capability-inventory-2026-12-03.md)：说明底层服务规模、统计口径、当前业务能力与 MCP 暴露边界。
- [业务能力分级路由架构设计方案（2026-12-03）](capability-routing-architecture-design-2026-12-03.md)：说明目录路由、统一执行白名单和 MDS MCP 分层。
