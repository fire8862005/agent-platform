# MDS 助手能力扩展

新增 MDS 业务能力时，按唯一业务定义、MDS 适配、投影和行为测试逐层接入。底层 513 个只读 class-transaction 组合是源码适配候选规模，不应自动注册为 Planner 能力或 MCP tool；当前 `MdsCapabilityCatalog` 注册 41 项业务能力（29 项单服务/单业务查询、11 项固定组合、1 项横向通用查询），不代表这些能力均已部署或均应公开为 MCP 工具。内部 Planner 生成结构化提案与 MCP 客户端选择工具是两种调用方式；服务器端都必须验证同一业务白名单和认证后的 MDS 用户授权。可选文档问答由独立条件接线提供，使用下述可信身份和知识发布约束。

## 全目录统一契约

当前 41 项均通过 [MdsQueryContract](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueryContract.java) 装配，包含此前独立接入的 27 项和共享主数据的 14 项。每项契约同时声明公开说明、输入目标、查询形态、路由提示、执行绑定与摘要；目录从它派生 Planner/MCP 参数 Schema、执行前领域校验和只读元数据。对象语法由 MdsObjectType 提供，已移除独立 DOMAIN_TYPES、主数据能力类型查找及按能力 ID 分流的校验。范围提示也从现役目录生成，不维护另一份能力清单。

| 输入目标 | 使用方式 | 边界 |
| --- | --- | --- |
| 精确对象 | object(type, description) | 从对象类型派生语法；执行前验证版本与 Recipe 命名空间规则 |
| 无版本 ID | identifier(description) | 查询流程版本集，不能误当成某一个版本对象 |
| 关联报告 | relatedTarget(typeDescription, identDescription) | Schema 只允许既有对象类型，按实际 objectType 验证标识 |

查询形态明确区分 OBJECT_DETAIL、OBJECT_LIST、BOUNDED_HISTORY、FIXED_COMPOSITE、RELATED_REPORT，并派生原有三类公开分类，保持原 38 项说明、Schema、路由提示、相对顺序和分类兼容。Assembly 只在可信装配期持有执行契约，Metadata 不持有目录或 raw handler，受限执行顺序及 MCP 两项暴露集不变。

统一契约不消除真实业务差异：流程/CPO 详情、Route 历史、Recipe/LRCP、固定组合与 CN 影响面仍保留专属投影、关联规则、预算和权限语义；它们不会被塞进通用文本字段表。后续继续按同形主数据或真实关联的固定组合成组推进。兼容快照、全目录入站与任意新 ID 的执行测试见[本轮收敛验证](validation/mds-contract-convergence-2026-12-07/README.md)。

## 基础代码复合标识整批详情

Reason Code（原因代码）、Message Code（消息代码）、CDA Code（自定义属性代码）是同形的当前视图文本详情，复用现有 MdsQueryContract 与 MdsMasterData，无独立能力类或能力 ID 特判。复合身份的组成字段同时用于输入说明、返回归属验证和公开字段投影。

| 能力 | 类 ID / 权限 | 完整 ident 的组成顺序 | 公开字段 |
| --- | --- | --- | --- |
| reason_code.detail | CS02 / Reason_Code_Search | reasonCategoryId.reasonCodeId | 完整标识、原因类别、原因代码、解除代码、异常标记、通知标识、描述、部署状态 |
| message_code.detail | CS03 / Message_Code_Search | service.messageCode | 完整标识、所属服务、消息代码、通知标识、描述、部署状态 |
| cda_code.detail | CS13 / Customer_Defined_Code_Search | customerDefTypeIdent.customerDefCode | 完整标识、自定义属性类型、自定义属性代码、描述、部署状态 |

三个能力均只接受一个 ident 参数：两段各为 1–128 位 ASCII 字母、数字、下划线或连字符，以一个句点连接，总长最多 257。第二段即使是数字也属于代码，不是版本号；不补默认类别或服务，不受 Recipe 版本开关影响。这是助手允许的明确标识范围，不宣称覆盖 MDS 能存储的所有字符。

每次仅读一次 /api/{classId}/SvcGetObjectInfo，固定 productionDataFlag=false，并保留对象权限校验。返回 ident 及两个组成字段必须逐一匹配请求，缺失、类型错误或跨对象响应拒绝。可选文本缺失/null 显示为空，其他类型不做强制转换。通知标识仅显示，不读取通知正文或接收者；部门科室、owner、permission、CDA 列表及审计记录不公开。全局、列表、历史及关联报告均未开放；MCP 仍只暴露既有两项。源码与离线验证见[整批记录](validation/mds-code-details-batch-2026-12-07/README.md)，真实 MDS/模型联调另行记录。

## 成组接入单对象主数据

本轮以同一查询形态一次接入 10 项，覆盖区域、部门、BOM 与 Carrier / Reticle 相关主数据；Fab 也复用该路径。业务方在 [MdsMasterData](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMasterData.java) 维护经源码核实的对象类型、身份字段、名称与公开文本字段；目录由这份契约生成注册、摘要与字段投影，不再逐项新增读取类。MDS 类名、精确权限码与标识规则仍由 MdsObjectType 统一维护，领域契约留在业务样例，无新增框架接口或通用 DSL。

| 能力 | MDS 类 | 操作权限 | 归属校验字段 |
| --- | --- | --- | --- |
| `area.detail` | `FA02` | `Area_Search` | `ident` / `areaId` |
| `department.detail` | `FA03` | `Department_Search` | `ident` / `departmentId` |
| `bom.detail` | `PR13` | `Bill_of_Material_Search` | `ident` / `bomId` |
| `carrier.detail` | `DR06` | `Carrier_Search` | `ident` / `carrierId` |
| `carrier_category.detail` | `DR07` | `Carrier_Category_Search` | `ident` / `carrierCategoryId` |
| `carrier_usage_type.detail` | `DR11` | `Carrier_Usage_Type_Search` | `ident` / `carrierUsageTypeId` |
| `reticle.detail` | `DR04` | `Reticle_Search` | `ident` / `reticleId` |
| `reticle_group.detail` | `DR05` | `Reticle_Group_Search` | `ident` / `reticleGroupId` |
| `reticle_pod.detail` | `DR08` | `Reticle_Pod_Search` | `ident` / `reticlePodId` |
| `reticle_pod_type.detail` | `DR09` | `Reticle_Pod_Type_Search` | `ident` / `reticlePodTypeId` |

每项都要求明确且无版本的 ID，固定以 `productionDataFlag=false` 单次读取 `/api/{classId}/SvcGetObjectInfo`，由 MDS 继续执行对象权限校验。返回 `ident` 与本类 ID 必须是与请求完全一致的字符串；缺失或类型错误拒绝。只输出声明的文本字段，可选文本缺失/null 转空，结构和数值不自动转成文本；仅精确对象不存在返回空，其他业务错误、拒绝与畸形响应失败。部门和 BOM 仅为主数据头部，不展开科室/人员或物料明细；关联标识只显示、不自动读取。10 项均未加入既有 10 类关联白名单，MCP 仍为原两项。离线证据见[整批验证](validation/mds-master-data-batch-2026-12-06/README.md)。

### Fab 工厂定向主数据

`fab.detail` 接受不含版本的明确 Fab ID，固定读取 `/api/FA01/SvcGetObjectInfo` 当前视图，使用 `Fab_Search` 并由 MDS 继续校验对象权限。仅投影工厂 ID、前导字符、描述与主数据部署状态；严格校验 `ident` / `fabId` 均为请求对象的字符串标识，可选文本缺失或 null 为空，其他类型拒绝。仅精确对象不存在返回空，拒绝、业务错误或畸形响应整单失败。

不展开区域、设备、部门或人员，不公开继承的 owner、权限、CDA、classLog 或快照。Fab 未加入既有 10 类关联白名单；MCP 仍为两项，注册不授予下游权限。代码及离线证据见[Fab 验证](validation/mds-fab-detail-2026-12-06/README.md)，真实模型及 MDS 联调单独记录。

## CN 绑定对象的一层影响面

`cn.impact.overview` 接受不含版本的 CN 编号。先按 `Change_Notice_Search` 读取 CN 与绑定内容，再仅对既有 10 类关联白名单中的对象调用 `SvcRelatedObject`，各自使用对象专属 Report 权限。按“类型＋规范标识”去重，保持当前 / 生产视图及 Using / InUsed 方向；不继续查询返回的关联目标。

最多接受 50 条 CN 内容、10 个去重对象、12 次业务读取和整单 200 条关联记录，共享默认 20 秒预算。全部内容和引用先校验，再读取首个子报告；每个方向最多展示 50 条，展示截断不影响真实计数。服务端接口没有分页参数，这些是应用侧接受上限，不保证服务端计算量或 HTTP 响应字节数。

CN 内容必须属于请求变更单；MDS 类名由现有对象元数据映射，报告类分组也必须在白名单中。未知类型、非法身份、超限、权限拒绝、畸形报告和超时整单失败。关闭 Recipe 版本管控时，CN 返回的 Machine Recipe 标识丢失命名空间，因此拒绝展开；开启时仍要求完整的命名空间、名称和版本，不补 `Default`。空关联不证明对象存在。

复用既有框架，不新增公共 API 或 MCP 工具。离线命令见[场景 06](scenarios/06-readonly-business-query.md#5-本地验收与参考源码)，契约、测试与真实联调边界见[CN 影响面验证](validation/mds-cn-impact-2026-12-06/README.md)。

## CPO 关联逻辑配方 / EDC 的固定组合

`cpo.lrcp.edc.overview` 接受完整 CPO 流程 `ID.版本号`。先读取 `/utility/cpo-flow/searchDetail`，再只沿操作返回的 `defaultLrcpIdentInProcess`、`defaultEdcPlanIdentInProcess`、`defaultEdcSpecIdentInProcess` 读取 LRCP / EDC Plan / Spec 公开详情。父端点权限为 `U_Cpo_Flow_Query`，子对象权限为 `Logical_Recipe_Search`、`EDC_Plan_Search`、`EDC_Specifications_Search`，均由 MDS 按当前身份校验。

复用现有标识与 Recipe 版本规则，按“类型＋规范查询标识”去重；关闭版本控制时 LRCP `L` 与 `L.0` 只读一次，原始操作引用保持原样。完整关联集先校验，最多 10 个子对象 / 11 次业务读取，共享默认 20 秒整单预算（`MDS_COMPOSITE_TIMEOUT`）。无引用不发起子查询；精确子对象缺失保留 CPO 配置并提示，拒绝、非法引用、畸形响应、其他错误和超时整单失败。

保留操作顺序、重复操作与真实总数，每个子表最多展示 50 行；展示截断不缩小查询关联集。不沿 Route / Step、LRCP 内部配方 / EDC、Plan 公式或前置 Plan 继续展开，也不把缺少的 InProcess 配置从 InRoute 字段补出。复用现有 LRCP、Plan、Spec 投影及共同的关联详情展示，没有新增公共框架 API 或 MCP 工具。

无需真实模型与 MDS 的命令见[场景 06](scenarios/06-readonly-business-query.md#5-本地验收与参考源码)，代码和边界证据见[CPO 配置组合验证](validation/mds-cpo-config-2026-12-06/README.md)。真实成功读取仍待独立联调，注册能力不授予下游权限。

## Route 关联 Step 的固定组合

`route.step.overview` 接受完整 Route `ID.版本号`，按原始操作顺序关联实际返回的 `stepIdent`。固定两步为 Route 详情与 Step 批量读取；复用既有执行器、参数与领域校验、账号能力授权、延迟凭据和公开投影，无需新增框架扩展点。父查询权限码为 `Route_Search`；Step 的 `/utility/flow/step/searchStepList` 端点由 MDS 校验 `Flow_Modelling`。注册能力不会授予这些下游权限。

Step 标识去除首尾空白、按完整版本去重，最多 50 个，超限或非法关联在批量调用前拒绝。最多 2 次下游业务读取，共享默认 20 秒整单预算（`MDS_COMPOSITE_TIMEOUT`）。保留重复操作、操作配置与默认 LRCP / EDC 引用；不继续展开这些引用。每行分别标记“已关联”“未配置步骤”“未返回步骤”；后者只表示批量未返回，不能推断对象不存在或具体权限原因。三个关联计数按操作数统计；展示最多 50 行，截断不影响完整关联集及真实计数。

父对象精确缺失返回空；权限拒绝、畸形引用/响应、其他错误和超时整单失败。无需真实服务的接入命令见[场景 06](scenarios/06-readonly-business-query.md#5-本地验收与参考源码)，实现与离线证据见[Route → Step 验证](validation/mds-route-step-2026-12-06/README.md)。真实成功读取仍需独立联调，MCP 两项暴露集与账号授权配置保持原样。

## LRCP 关联 EDC 的固定组合

`lrcp.edc.overview` 接受一个 LRCP 标识，复用现有版本规则、参数 Schema、领域校验、账号授权和延迟凭据。它只展开默认设置的 `edcPlanIdent` / `edcSpecIdent` 及特殊机台设置的 `edcSpecIdent`；不根据名字猜测关系。父权限码为 `Logical_Recipe_Search`，子查询使用 `EDC_Plan_Search` / `EDC_Specifications_Search`，全部为当前视图。

按“对象类型＋标识”去重，最多 10 个子对象 / 11 次下游调用，共享既有默认 20 秒整单预算（`MDS_COMPOSITE_TIMEOUT`）。超限或非法关联在首个子查询前拒绝；父缺失返回空，精确子对象缺失保留引用并提示；权限拒绝、其他业务错误、畸形响应、对象不匹配和超时均整单失败。复用 Plan 量测项与 Spec 规格上下限公开投影，每个子表展示上限 50 行并保留真实总数。公式、前置 Plan 和更深关系不展开。

完整接入步骤和无需真实模型的测试命令见[场景 06](scenarios/06-readonly-business-query.md#5-本地验收与参考源码)；[本轮验证](validation/mds-lrcp-edc-2026-12-06/README.md)区分离线契约、真实权限联调和模型效果。MCP 仍只暴露既有两项，账号授权配置没有改变。

> **执行边界与 Stage 0 MCP 状态**：C1 双侧封装（`BusinessQueryCatalog` 移除公开 `capabilities()`/`Capability.handler()` 与目录全量 `execute`，改由启动装配派生 `PlannerBusinessQueryExecutor` / `ScopedBusinessQueryExecutor`；`MdsCapabilityCatalog.Metadata` 仅向 `MdsBusinessQuery` 注入不含 handler 的只读视图，并将 `assistant.capabilities` 移出业务查询目录）及 `BusinessQueryPlanExecutor` / `MdsDeadlineHttpRequestFactory` 组合整单 deadline 传递已落盘并通过单元、API 边界与本地仿真端到端测试。Stage 0 MCP 垂直切片（`MdsMcpToolAdapter` + `MdsMcpConfiguration`）默认关闭（`mds.mcp.enabled=false`），开启时默认仅暴露 `equipment.master` 与 `flow.step.overview`，并执行 `HTTP 认证 → tool ID 暴露 scope → 参数 Schema/未知字段/strip → 装配注入领域格式校验 → 授权与延迟凭据 → handler`。MCP 每用户凭据、权限与跨入口行为按开发需求实机验证，状态以 TODO 为准。
> **实现复核闭环与开发验证**：Stage 0 的工具输入 schema、scope 检查、未知异常公开脱敏（`INTERNAL_ERROR` + 低敏诊断日志）、`assembler` 后 deadline 校验及 `string` 参数类型硬约束均已落地并通过本地测试；本阶段输出契约为稳定 JSON 文本投影（不预建 `outputSchema`/`structuredContent`），deadline 承诺范围为步骤/组装校验与单次 HTTP 剩余请求超时（非抢占式硬实时取消）。现行代码边界见[Gemini 独立复审](capability-routing-architecture-review-2026-12-03.md#gemini-structured-proposal-recheck-20261205)，目标环境步骤见[Stage 0 实机清单](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#当前基线与执行顺序)；历史实现审核不替代当前协议下的开发验证。


## Route 与 Machine Recipe 定向详情（2026-12-06）

两项新增单项复用现有目录、Schema、领域格式校验、Web 能力授权与延迟凭据；框架 API 未变，Stage 0 MCP 暴露集仍只有 equipment.master / flow.step.overview。Web 账号需要显式获授相应 capability，MDS 仍以该用户执行数据 ACL，注册能力不等于授权。

| 能力 | 参数与查询 | 权限与公开结果 |
| --- | --- | --- |
| `route.detail` | ident 必填完整 Route ID.版本号；POST /api/PC02/SvcGetObjectInfo，productionDataFlag=false | Route_Search；路径 ID、版本、描述、部署状态、操作号/步骤标识及默认配方/EDC 引用，不展开关联对象 |
| `recipe.detail` | ident 必填；POST /api/EQ11/SvcGetObjectInfo，productionDataFlag=false；沿用 MdsObjectType 的 Recipe 命名空间与版本规则 | Machine_Recipe_Search；规范化配方标识、命名空间、ID、版本、描述、部署状态和配置设备 ID；不公开文件路径、用户组或原始 DTO |

Recipe 参数保留模型所提案的原始标识，领域解析按既有 MDS 标识契约执行：裸 RCP 使用 Default 命名空间及 .0；Fab.RCP 补 .0；带版本必须是 Fab.RCP.版本号，RCP.2 不被猜成完整标识。未开启 Recipe 版本管控时只接受无版本或 .0；开启时接受指定版本。此处是结构化领域参数规范化，不检查自然语言原文。MDS 在关闭版本管控时返回的 ident 会省略命名空间和版本，适配器还须逐分量核对 rcpNameSpace / rcpId / version，不能只认同名 RCP。

两个详情各调用一次下游，不因引用缺少标识而查询全局，也不自动展开关联。子表只在展示层截取前 50 条，保留真实总数和截断提示；没有/为空的子表如实为空，畸形子表、响应对象不匹配、权限或业务错误均失败关闭，仅精确的 MDS 对象不存在响应返回空结果。[新增行为测试](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsObjectDetailsTest.java)、[模型业务样本](../samples/mds-assistant/evals/route-recipe-proposals.jsonl)与[本轮验证](validation/mds-route-recipe-2026-12-06/README.md)分别验证代码边界、语义与实机权限；当前 A/B 对两项均被 MDS ACL 拒绝，真实成功读取尚待具备相应权限的测试身份，不擅自扩权。

## 多轮会话

聊天历史由 MDS 助手应用单独持久化，身份键来自已认证 MaxKey OIDC issuer/subject 和服务端生成的会话 ID。请求体中的会话 ID 仅用于选择会话，服务端不会接受客户端提供的身份或 owner 字段。API 提供 `POST /api/conversations` 创建会话、`GET /api/conversations` 列举本人会话、`GET /api/conversations/{id}` 读取历史、`DELETE /api/conversations/{id}` 删除单条和 `DELETE /api/conversations` 清空本人会话。

当前业务规则为 90 天滚动保留，成功查询续期；定时清理到期会话及正文，到期历史不能再用于追问。用户可删除单个会话或清空本人全部会话，删除会移除该用户的会话记录和正文。成功的问答作为完整轮次写入；失败、拒绝和不完整请求不进入历史。并发请求使用 revision CAS，冲突方不会覆盖胜出轮次，也不会自动重试模型或 MDS 请求。

发起聊天查询时，JDBC 在同一会话快照中读取 revision 和最近最多 10 个已保存的完整轮次，按对话顺序交给 planner。历史读取接口仍返回保留期内的全部轮次。当前问题单独校验长度，系统指令、能力目录、历史和当前问题组装后统一检查输入 Token 预算。`MDS_PLANNER_CONTEXT_WINDOW` 配置同时用于 Ollama 和预算检查，默认为 8192，预留 384 个输出 Token 和 512 个安全余量。超过估算预算时，在调用模型前停止本次规划。

LLM 独立解析当前问题和历史中的省略指代，提案必须携带显式 scope 与完整对象参数。代码不从历史补标识、不用原文匹配复判语义。定向缺参直接澄清；当前全局执行未开放，不能缺参转全局。业务执行按“参数 Schema/未知字段/strip → 装配注入领域格式校验 → 授权与延迟凭据”的统一顺序；Web 授权检查 `mds.query-capabilities` 中当前映射账号的能力，默认拒绝，然后才兑换当前用户 MDS 凭据。Stage 0 MCP 使用独立的工具暴露与身份/下游权限边界，不读取 Web 的账号能力配置。会话、审计与 RAG 统一连接公共 PostgreSQL 的 quick_ai_local，通过 schema 分区，连接只在 .local/database.properties 中维护；读取与删除仍受登录和 CSRF 保护。协议、授权配置和评测边界见[结构化提案设计](capability-routing-architecture-design-2026-12-03.md)。

通用 Agent 框架提供身份隔离会话键和 Spring AI `ChatMemory` 接入机制；具体问答字段、保留期限、删除语义及追问范围由业务应用决定。MDS JDBC 表和 API 属于业务适配层，不把 MDS 规则放进框架模块。

## 可选知识问答

MDS 已提供 `knowledge.qa` 路由，默认关闭；通过 `MDS_KNOWLEDGE_ENABLED=true`（`mds.knowledge.enabled=true`）开启。关闭时不装配知识仓库/问答 Bean，也不向 planner 提供该能力。通用检索治理位于 `agent-platform-spring-ai`，版本、CAS、授权过滤及数据库事务统一委托[可选 PG 仓库](../agent-platform-knowledge-pgvector/README.md)，DOCX 解析与业务接线保留在 MDS 样例。

知识回答通过显式 JSON 协议区分 `GROUNDED` 与 `NO_EVIDENCE`。检索为空或低于门槛时不调用回答模型；即便召回分数达标，模型判定资料不能直接支持问题时也返回无依据通知，不发送结果/成功事件、不保存成功轮次。结构错误及缺失/越界引用继续按失败处理。该状态是模型的语义判断，编号核验不代表事实蕴含或业务质量已获保证；不能用固定标题、自然语言关键词或降低阈值替代判断。基础真实链路、重启与拒答结果见[1.7B 修复验证](validation/mds-rag-repair-2026-12-07/README.md)。

### 配置与资料来源

| 配置入口 | 当前约束 |
| --- | --- |
| `MDS_KNOWLEDGE_ENABLED` | 默认 `false`，准备好模型、数据库和资料后显式开启 |
| `spring.datasource.url/username/password` | 全部持久化共用的 PostgreSQL 连接，由 config/database.properties 和 .local/database.properties 管理 |
| `MDS_KNOWLEDGE_SCHEMA`、`MDS_AUDIT_SCHEMA`、`MDS_CONVERSATION_SCHEMA` | 默认 mds_knowledge、mds_audit、mds_conversation；改名须先准备并迁移目标 schema |
| `MDS_KNOWLEDGE_EMBEDDING_MODEL`、`MDS_KNOWLEDGE_EMBEDDING_DIMENSIONS` | 默认 `bge-m3` / `1024`；实际模型输出、维度和版本 profile 必须一致 |
| `MDS_KNOWLEDGE_TENANT` | 启动导入的租户，默认取 `MAXKEY_ISSUER`；须与登录后解析的 OIDC issuer 一致 |
| `MDS_KNOWLEDGE_DOC_PATH` | 外部 DOCX 路径，默认空；仓库不分发内部文档 |
| `MDS_KNOWLEDGE_VERSION`、`MDS_KNOWLEDGE_DOC_SOURCE_ID`、`MDS_KNOWLEDGE_DOC_PROBE` | 默认 `v1` / `mds-sdd` / `Equipment`；按真实资料设置版本、来源 ID 和可命中该来源的探针 |
| `MDS_KNOWLEDGE_DOC_SUBJECT` | 空值表示 tenant 内公开；非空时只允许对应 OIDC subject 检索该来源 |
| `MDS_KNOWLEDGE_EXPECTED_VERSION` | 首次发布留空；更新时显式指定当前生效版本，CAS 冲突失败，不自动覆盖 |
| `MDS_KNOWLEDGE_HNSW_EF_SEARCH` | 默认 `100`，只接受 `0..1000`；`0` 表示不设置 |

样例薄门面在启动时显式执行共享模块渲染的 DDL；生产应通过迁移工具准备数据库，不能把样例初始化当作通用迁移机制。指定非空 DOC_PATH 后，启动引导要求 TENANT 非空，调用 `stageDocx`，再按显式 EXPECTED_VERSION 执行独立的 CAS 发布；资料读取或暂存失败不会发布。未指定 DOC_PATH 时只接入持久仓库，不读取原文件或重新向量化。首次发布的 EXPECTED_VERSION 留空；修改资料应使用新版本号并显式指定预期旧版本，冲突时停止，不自动读取旧版本后覆盖。单次导入形成整版快照，不是向旧版本增量追加。迁移、事务和指纹兼容边界只在[模块 README](../agent-platform-knowledge-pgvector/README.md)维护。

### 本地持久化开发场景

这属于[场景 05](scenarios/05-rag-knowledge-qa.md)：MDS 提供 DOCX 解析、OIDC 身份与业务问答；框架共享模块负责向量持久化、版本 CAS、租户/主体过滤，通用 RAG 组件负责检索后过滤、拒答和引用核验。

1. 先按[数据库管理](database-management.md)准备公共 PG、应用账号和 .local/database.properties，再将[知识配置示例](../samples/mds-assistant/knowledge.properties.example)复制到 .local/mds-rag/knowledge.properties，填写可信 issuer、资料版本、来源 ID 和探针。示例使用已有的 qwen3-embedding:0.6b / 1024；数据库凭据不放在这份知识配置中。
2. 保留现有 MaxKey/OIDC、账号映射与业务能力配置；可以通过进程环境提供，或写入另一个私有 Spring properties 文件并传入 ApplicationConfigPath。应用配置不要覆盖公共数据库连接或知识模型、tenant 和版本；数据库连接与知识参数各由自己的配置入口维护。
3. 首次导入与启动（从仓库根目录执行）：

~~~powershell
.\scripts\start-mds-rag.ps1 -Build `
  -ApplicationConfigPath .local/mds-rag/application.properties `
  -DocPath 'D:\approved-documents\mds-design.docx'
~~~

4. 后续启动省略 DocPath：

~~~powershell
.\scripts\start-mds-rag.ps1 -ApplicationConfigPath .local/mds-rag/application.properties
~~~

[启动脚本](../scripts/start-mds-rag.ps1)显式加载私有配置并启用 RAG，使用独立的 mds-rag Maven profile 生成可执行的 -rag.jar，避免与已有开发进程持有的 JAR 冲突。业务配置、认证与映射仍由应用提供，脚本不创建用户、不修改业务权限。数据库由公共仓库 docker/postgres/docker-compose.yml 管理，当前统一连接本机 15432/quick_ai_local，数据保存在公共 PG 的宿主机挂载目录。启动脚本可选传入 ComposeFile，不再自动创建独立知识库；旧 Compose 入口仅转发。不要删除公共数据目录，测试仅用隔离 schema；已迁移旧库的授权清理状态见数据库管理。详见[数据库管理](database-management.md)。

更换资料时，先设置新的 VERSION 和预期旧 EXPECTED_VERSION，再显式传 DocPath；首次导入完成后的常规启动不传原文件。旧版本与切片保持不变，不通过重启隐式重置 active。未通过权限、真实问题和回答质量验收的资料，不因开发链路通过自动成为生产可用知识库。

### 身份、回答与验收边界

- Web 层从已认证 OIDC 用户构造 Reader：tenant 为 issuer，subject 为 OIDC subject；请求与模型不能覆盖它们。该知识租户键不是前端传入的 MDS 业务参数。
- 检索绑定该租户的生效版本及公开/本人可见性；历史答案不扩展本次访问权限。无有效证据时拒答，输出通过引用核验后才投影 `citationIndex / sourceId / headingPath / snippet`，不公开内部路径和租户元数据。
- `MdsKnowledgeConfigurationTest`、`MdsKnowledgeQaTest`、`MdsKnowledgeWebTest` 和仓库 PG 测试覆盖配置、引用、拒答及权限接线；合成 DOCX/确定性模型仅是回归夹具。真实资料批准、真实模型与业务黄金集、资料规模与资源边界仍按[TODO](todo.md#基于真实-mds-资料的-rag)推进，不能由这些测试推定业务回答质量。

## 代码位置

- `MdsCapabilityCatalog` 集中定义业务查询的能力 ID、说明、参数格式和路由提示，并按流程、主数据、CPO 归类。
- `MdsQueries` 调用 MDS 只读接口，将响应投影为助手自己的结果记录。HTTP 路径和请求字段只在适配层定义。
- `route.history` 从 `/api/PC02/SvcGetObjectHistory` 读取服务端第一页（`pageSize=20`、`pageNumber=1`），要求下游 `Route_History` 权限；只投影时间、事务、前后状态和差异标记，不返回操作人、历史主键、旧引用或快照。响应必须属于请求 Route；HistoryDiff 仅按 historyId 取记录，未证实校验它与授权对象的归属，当前不注册。详见[Route 历史验证](validation/mds-history-2026-12-06/README.md)。

跨接口查询在 `MdsQueries` 中定义固定执行计划，逐步调用已有适配方法，并在组装阶段关联真实返回值。当前固定组合共 11 项；不让 Planner/MCP 模型生成任意 URL、MDS 交易名、权限码或动态步骤图。
- `MdsBusinessQuery` 调用 planner 并校验业务查询和 `knowledge.qa` 提案。Web 从 `MdsSessions` 取得服务端可信账号授权，与启动渲染范围取交集，生成每请求完整目录；不按用户问题做关键词筛选、不截断目录、不修改共享快照。业务执行仍再次授权后才签发凭据；知识问答继续使用独立的可信 Reader 与资料 ACL。
- [MdsKnowledgeConfiguration](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java) 负责条件装配与可选启动导入；`DocxBlockParser` 解析/分块，`PgMdsKnowledgeStore` 是共享仓库薄门面，`MdsKnowledgeQa` 负责检索、预算、拒答和公开引用投影。
- `app.js` 按稳定的 `capability` 和 `displayMode` 展示表格或详情。业务查询记录保持明确字段，不让页面依赖原始 MDS JSON。
- [MdsProposalProtocol](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsProposalProtocol.java) 在托管转换内严格解析原始六字段 JSON，原生生成与转换共用同一份按 intent 约束的 `oneOf` Schema；[MdsProposalBoundaryTest](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsProposalBoundaryTest.java) 验证协议反例与拒绝边界。
- [MdsQueryAuthorizationTest](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsQueryAuthorizationTest.java) 验证范围、账号能力授权与拒绝时的执行边界；[MdsPlannerContextTest](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerContextTest.java) 验证 Planner 上下文、完整目录与预算配置。[授权范围测试](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerAuthorizationScopeTest.java)另验证账号范围、原白名单交集与请求隔离。规划和回答协议复用 [MdsJsonProtocol](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsJsonProtocol.java) 的严格解析，回答状态 Schema 见[唯一协议资源](../samples/mds-assistant/src/main/resources/mds-knowledge-answer-schema.json)。上述代码测试不证明真实模型语义理解正确。
- `MdsQueriesTest` 验证接口路径、认证凭据、请求参数、投影字段和组合结果。`MdsBusinessQueryTest` 验证 planner 路由及提案边界。`MdsWebSecurityTest` 验证登录重定向、`LaunchAccess` 隔离和 CORS/CSRF 规则；`src/test/js/app.test.js` 通过 `node --test` 验证前端渲染与 SSE 解析。

## 单项查询

1. 从 MDS endpoint、权限注解、请求 DTO 和 service 实现确认接口及可见字段。
2. 同形主数据优先在 `MdsMasterData` 补充契约，并为新类型核实 `MdsObjectType`；共用现有读取、注册和严格投影。只有返回形态或关联规则不同才增加专属适配，校验返回标识与请求一致。
3. 在 `MdsCapabilityCatalog` 对应业务分组注册能力 ID、业务说明、必填参数和路由提示，并绑定适配方法。
4. 复用 `detail` 展示投影字段，确有新的结果形态再调整页面。
5. 为一组契约增加独立夹具和参数化行为测试，统一验证接口、协议、权限和失败边界；按变更导出模型 fixture，真实模型评测按效果任务独立运行。

## 组合查询

1. 先确定用户问题需要哪些 MDS 接口及每一步依赖的真实字段，并明确该组合的最大下游调用次数、单批查询上限、超限处置策略与整单截止时间（`MdsQueries` 已通过 `BusinessQueryPlanExecutor` 与 `MdsDeadlineHttpRequestFactory` 传递整单剩余超时预算，生产超时值仍须按实机响应校准）。
2. 在 `MdsQueries` 定义固定 `BusinessQueryPlanExecutor.Plan`，每一步复用单项适配方法。
3. 组装时仅按 MDS 返回的业务标识关联结果，并严格区分“合法业务缺关联”与“子步骤执行异常”：仅当父对象不存在（短路）或下游正常成功响应但关联记录不存在时，保留原业务行并明确留空/标注未命中计数，不能补造数据；凡已执行子步骤出现 `401/403`、HTTP 200 包装的权限/会话/业务错误码、超时、`5xx`、解析失败，或超出批量上限且无显式截断契约时，必须整单 fail-closed，严禁伪装为空关联返回。
4. 在 `MdsCapabilityCatalog` 注册组合能力，并提供能说明跨接口关系的路由提示。
5. 测试每个接口调用、凭据传递、关联结果、父缺失短路、合法缺关联，以及子步骤 `401/403`/错误包/超时/超限的整单 fail-closed 行为，再用真实模型评测验证能选中该能力。

新增业务 API 查询能力不能只改路由提示或前端文案。只有真实 MDS 接口及其权限路径已核实、响应经过适配并有对应测试后，才能加入业务查询目录。文档问答的资料批准和质量验收遵循上述知识问答边界。

## 后续推进与设计入口

后续顺序与完成状态统一见 [TODO 推进顺序](todo.md#推进顺序与验收门槛)：开发按已核实的查询形态成组交付，维护一份契约并统一回归；真实模型效果、真实身份/数据联调独立记录，不阻塞已明确的代码与业务契约开发。全局查询、RAG、模型供应商切换和写操作分别满足自己的进入条件，不作为默认下一阶段。

MCP 启用与扩量走[Stage 0 实机清单](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#当前基线与执行顺序)，不启用 MCP 的 Web 路径独立验收。MCP 的工具专属参数协议沿用自己的 Schema，不增加六字段提案包装；六字段属于 Web 内部 Planner。工具暴露范围不代替当前用户的数据权限，Web 的账号授权配置也不能直接作为 MCP 生产凭据桥接证明。

- [MDS 结构化提案与执行边界](capability-routing-architecture-design-2026-12-03.md)：现行理解、严格协议、范围、授权与预算设计。
- [MDS 服务能力盘点](mds-service-capability-inventory-2026-12-03.md)：前四节保留 2026-12-03 源码规模快照，第五节已按当前架构修订推进边界；底层交易数量不决定能力扩量或词法路由。
- [MDS Assistant 能力扩展历史记录](mds-assistant-capability-expansion-design-2026-12-02.md)：Product / LRCP / EDC、CN 与关联影响面的旧设计和实施证据。已实现能力不重新列为“待评审”；旧协议模型结果不代替新协议验收。
