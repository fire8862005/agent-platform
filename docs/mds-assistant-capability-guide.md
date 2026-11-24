# MDS 助手能力扩展

新增查询能力时，按能力目录、MDS 适配、结果展示和行为测试逐层接入。Planner 只负责提出目录中已有的 `capability + arguments`，真实权限和数据仍由 MDS 当前用户会话决定。

## 多轮会话

聊天历史由 MDS 助手应用单独持久化，身份键来自已认证 MaxKey OIDC issuer/subject 和服务端生成的会话 ID。请求体中的会话 ID 仅用于选择会话，服务端不会接受客户端提供的身份或 owner 字段。API 提供 `POST /api/conversations` 创建会话、`GET /api/conversations` 列举本人会话、`GET /api/conversations/{id}` 读取历史、`DELETE /api/conversations/{id}` 删除单条和 `DELETE /api/conversations` 清空本人会话。

当前业务规则为 90 天滚动保留，成功查询续期；定时清理到期会话及正文，到期历史不能再用于追问。用户可删除单个会话或清空本人全部会话，删除会移除该用户的会话记录和正文。成功的问答作为完整轮次写入；失败、拒绝和不完整请求不进入历史。并发请求使用 revision CAS，冲突方不会覆盖胜出轮次，也不会自动重试模型或 MDS 请求。

发起聊天查询时，JDBC 在同一会话快照中读取 revision 和最近最多 10 个已保存的完整轮次，按对话顺序交给 planner。历史读取接口仍返回保留期内的全部轮次。当前问题单独校验长度，系统指令、能力目录、历史和当前问题组装后统一检查输入 Token 预算。`MDS_PLANNER_CONTEXT_WINDOW` 配置同时用于 Ollama 和预算检查，默认为 8192，预留 96 个输出 Token 和 512 个安全余量。超过估算预算时，在调用模型前停止本次规划。

业务层仅在当前问题未提供新标识、且上一轮用户问题恰好含一个版本化标识时，允许沿用该标识；多个标识、较早轮次或 planner 提议与继承值不一致时要求澄清。历史回答不作为业务事实来源，当前请求仍重新通过能力目录、MaxKey 身份和 MDS 权限执行查询。问答记录和调用审计使用独立数据库连接配置，分别由 `MDS_CONVERSATION_JDBC_URL` 与 `MDS_AUDIT_JDBC_URL` 指定；审计只保留请求、能力、来源、数量、耗时、结果状态等元数据。会话读取与删除接口使用现有 `/api/**` 登录保护和 CSRF 校验。

通用 Agent 框架提供身份隔离会话键和 Spring AI `ChatMemory` 接入机制；具体问答字段、保留期限、删除语义及追问范围由业务应用决定。MDS JDBC 表和 API 属于业务适配层，不把 MDS 规则放进框架模块。

## 代码位置

- `MdsCapabilityCatalog` 集中定义能力 ID、说明、参数格式和路由提示，并按流程、主数据、CPO 归类。
- `MdsQueries` 调用 MDS 只读接口，将响应投影为助手自己的结果记录。HTTP 路径和请求字段只在适配层定义。
- 跨接口查询在 `MdsQueries` 中定义固定执行计划，逐步调用已有适配方法，并在组装阶段关联真实返回值。
- `MdsBusinessQuery` 负责调用 planner、校验提案、拒绝不支持或不完整的问题，以及生成面向用户的简短答复。
- `app.js` 按稳定的 `capability` 和 `displayMode` 展示表格或详情。业务查询记录保持明确字段，不让页面依赖原始 MDS JSON。
- `MdsQueriesTest` 验证接口路径、认证凭据、请求参数、投影字段和组合结果。`MdsBusinessQueryTest` 验证 planner 路由及提案边界。`MdsWebSecurityTest` 验证登录重定向、`LaunchAccess` 隔离和 CORS/CSRF 规则；`src/test/js/app.test.js` 通过 `node --test` 验证前端渲染与 SSE 解析。

## 单项查询

1. 从 MDS endpoint、权限注解、请求 DTO 和 service 实现确认接口及可见字段。
2. 在 `MdsQueries` 中新增只读适配方法和结果记录，校验返回标识与请求一致。
3. 在 `MdsCapabilityCatalog` 对应业务分组注册能力 ID、业务说明、必填参数和路由提示，并绑定适配方法。
4. 在结果页面按新的 capability 展示投影字段。
5. 添加接口行为测试和 planner 路由测试。

## 组合查询

1. 先确定用户问题需要哪些 MDS 接口及每一步依赖的真实字段。
2. 在 `MdsQueries` 定义固定 `BusinessQueryPlanExecutor.Plan`，每一步复用单项适配方法。
3. 组装时仅按 MDS 返回的业务标识关联结果。缺失的关联记录应保留原业务行并明确留空，不能补造数据。
4. 在 `MdsCapabilityCatalog` 注册组合能力，并提供能说明跨接口关系的路由提示。
5. 测试每个接口调用、凭据传递、关联结果、空结果和未匹配记录，再验证 planner 能选中该能力。

新增能力不能只改路由提示或前端文案。只有真实 MDS 接口及其权限路径已核实、响应经过适配并有对应测试后，才应出现在 planner 目录中。
