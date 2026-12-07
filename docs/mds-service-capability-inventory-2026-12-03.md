# MDS 服务能力盘点与 MCP 化建议（2026-12-03）

> **状态**：基于当前本地源码工作区的只读盘点，供 `mds-assistant` 扩展和 MCP 服务架构复核；不是生产实例已启用接口清单，也不是上线验收。源码来自 `D:\work\fa\code\mes\xindao\mycim-mds` 与本仓库 `samples/mds-assistant`。盘点时外部仓 HEAD 为 `5b912e5a1ae995a0b0af2bb136b65d8f4ebd2b9b`，且工作区有未提交/未跟踪改动；本文计数对应当时实际检查的工作区，不应解释为干净 HEAD 的统计或生产部署清单。部署版本及运行时开关仍需联调确认。

> **2026-12-06 现行边界说明**：本文前四节的计数与助手状态为 2026-12-03 盘点快照，外部 MDS 统计未在本轮重扫；第五节后续规划已按现行架构同步。现役助手为 **38 项（26 单项、11 固定组合、1 横向查询）**，在历史快照之后已接入 Route / Machine Recipe 定向详情、LRCP → EDC、Route → Step、CPO → LRCP / EDC、Route 有界操作历史、CN 绑定对象一层影响面、Fab 与跨域主数据十项；自然语言理解交给 LLM，旧词法路由撤销，全局执行关闭。当前接入以[结构化提案设计](capability-routing-architecture-design-2026-12-03.md)与[能力指南](mds-assistant-capability-guide.md)为准，推进状态见 [TODO](todo.md#结构化提案与查询边界)；下文“当前助手 21 项”仅指盘点日。

## 1. 结论

MDS 具备远多于当前助手 21 项目录能力的可查询面，但不能把所有底层交易直接变成 MCP 工具：

- MDS 通用 `/api/{classId}/{transactionId}` 由类与交易参数化；源码中有 **722 个生产 `@ServiceDefinition` 实现声明**，展开并去重为 **1,424 个 class-transaction 注册组合**。其中按下表明确列出的只读/查询交易口径为 **513 个组合**。这不是 1,424/513 个独立 HTTP URL，也不保证目标实例、权限配置或版本已启用。
- `MDSClassEnum` 有 85 个非 `UNKNOWN` 枚举值；本次生产服务定义实际引用其中 74 个类 ID。类枚举、交易枚举和服务实现声明是不同统计维度，不互相替代。
- `utility` 目录有 **22 个带类级 `@RequestMapping` 的控制器**、**146 个方法级 HTTP 映射声明**；后者混合查询、修改、导入导出等操作，不能整体当作只读能力。
- 当前助手源码的 `MdsCapabilityCatalog` 注册 **21 项业务能力：13 项单服务/单业务查询、7 项固定跨接口组合、1 项可按对象类型复用的横向影响面查询**。其中 7 个固定计划有 15 个声明步骤；条件短路时实际调用数会少于计划上限。代码注册不等于生产已部署。
- **组合能力没有唯一的 MDS 总数。** 组合是否成立取决于业务意图、可靠关联键、查询顺序、授权、调用预算和部分失败语义。当前可确认并维护的是 7 个预定义组合，不是从底层接口任意排列得出的数量。

因此，建议把 MDS 建模为一个统一服务入口的高复杂度 MCP server；内部仍有多个对象业务域和不同操作权限，不能因统一入口而合并权限。复杂度放在服务端目录、MDS 适配、身份授权和固定查询计划内，外部工具面按业务价值选择性暴露，而不是自动生成 513 个底层交易工具，更不是接受模型任意拼接的 HTTP 请求。

## 2. 统计口径与来源

### 2.1 MDS 原始只读交易：513 个 class-transaction 组合

扫描范围为 MDS 各模块 `src/main/java` 下的 `@ServiceDefinition`。每个注解声明的 `classId[] × transactionIds[]` 展开后按 class ID 与 transaction ID 去重。只读分类采用显式操作白名单，按交易行为（读取、检索、比较、历史/关系报告、只读校验）分类；不依据方法名是否含 `Query`，也不依据权限名中是否出现 `READ` 推断。

| MDS 交易枚举 | 唯一类-交易组合数 | 典型语义 |
| --- | ---: | --- |
| `GET_OBJECT_INFO` | 59 | 对象详情 |
| `GET_ALL_OBJECT_INFO` | 68 | 对象列表/集合读取 |
| `SEARCH_OBJECT_INFO` | 15 | 搜索对象 |
| `RELATED_OBJECT` | 58 | 对象关联影响面 |
| `COMPARE_OBJECT` | 59 | 对象比较 |
| `GET_OBJECT_HISTORY` | 62 | 历史记录 |
| `GET_HISTORY_DIFF` | 62 | 历史差异 |
| `GET_OBJECT_ALL_VERSION` | 2 | 对象版本列表 |
| `GET_ALL_SEARCH_OBJECT_INFO` | 58 | 已保存搜索定义读取 |
| `GET_LAST_RULE` | 58 | 最后一次搜索规则读取 |
| `GET_CN_CONTENTS` | 1 | CN 内容 |
| `GET_FLOW_VISUALIZATION` | 1 | 流程可视化 |
| `GET_PROCESS_OPERATION` | 1 | Process 操作信息 |
| `GET_ROUTE_OPERATION` | 1 | Route 操作信息 |
| `GET_DEPT_SECTIONS` | 1 | 部门分区读取 |
| `GET_ALL_AREA_EQP` | 1 | 区域设备读取 |
| `GET_AREA_EQP_FOR_EQP_INFO` | 1 | 设备区域信息读取 |
| `SEARCH_OBJECTS_CHILD_INFO` | 3 | 对象子项搜索 |
| `DEPLOY_CHECK` | 2 | 部署前只读检查 |
| **合计** | **513** | 19 类只读交易 ID 的去重组合 |

该数字是源码定义规模的静态估算。部署前仍须逐项确认真实可达性、端点参数/DTO、视图语义、返回 DTO、权限机制及异常约定；其中 Utility API 不在这张 `/api` 交易表中。若业务将 `DEPLOY_CHECK` 等检查操作视为不可对话暴露，应从 MCP 可用清单排除，但源码盘点的只读交易口径需保持可复现。

源码位置：MDS `commons/.../enums/MDSClassEnum.java`、`MDSTransactionEnum.java`、`commons/.../support/service/ServiceDefinition.java`、各业务模块 `src/main/java/**`；入口 `foundation/.../endpoint/RestEndpoint.java`。

### 2.2 Utility 专项端点

统计 MDS `utility/src/main/java` 中的类级 `@RequestMapping` 控制器和方法级 `@GetMapping` / `@PostMapping` / `@PutMapping` / `@DeleteMapping` / `@PatchMapping` 声明，分别得到 22 和 146。一个类级路由含多个方法映射；映射注解可能列出多个路径，因此 146 是源码映射声明数，不是经运行时解析后的唯一 URL 数。所有这些操作须再按业务动作和权限独立筛出只读子集。

助手当前实际使用的 Utility 示例包括流程清单、流程详情、步骤清单、CPO 流程详情、设备清单和 Recipe Resolution 查询。它们的鉴权分布在 endpoint 的 `@PreAuthorize`、MDS 用户会话及请求参数中，不可假设 `/api` 的 `MPERM_OP_ID` 能代替 Utility 授权。

### 2.3 助手已注册能力：21 项

| 分类 | 数量 | 当前 ID |
| --- | ---: | --- |
| 单服务/单业务查询 | 13 | `flow.latest`、`flow.detail`、`flow.versions`、`flow.deployment`、`equipment.master`、`equipment.list`、`step.master`、`cpo.flow.detail`、`product.master`、`lrcp.detail`、`edc.plan.detail`、`edc.spec.detail`、`edc.formula.detail` |
| 固定跨接口组合 | 7 | `flow.step.overview`、`cpo.operation.overview`、`cn.overview`、`product.process.overview`、`lrcp.equipment.overview`、`equipment.recipe.overview`、`edc.plan.formula.overview` |
| 横向通用单操作 | 1 | `object.related` |
| **合计** | **21** | 来自当前 `MdsCapabilityCatalog` 注册项 |

“单服务/单业务查询”按用户可理解的稳定业务意图分类，不要求响应只能含一个字段或一个子表。例如 `lrcp.detail` 虽从一次对象详情查询返回多个内嵌配置，仍不因此成为跨接口组合。`object.related` 对多个对象类型复用同一种只读交易，按横向通用单操作单列，避免重复计入。

## 3. 已有组合的调用依赖

组合都是业务端预先定义的固定计划，不由模型临时组合接口。`→` 表示当前计划中的先后依赖；父对象不存在或关联键为空时按业务定义短路/保留缺项。

| 组合能力 | 依赖链 | 主要复杂点 |
| --- | --- | --- |
| `flow.step.overview` | 流程详情 → 步骤主数据批量查询 | 按步骤 ID 关联；步骤权限单独检查 |
| `cpo.operation.overview` | CPO 流程详情 → 步骤主数据批量查询 | 按操作步骤 ID 关联并保留 CPO 字段 |
| `cn.overview` | CN 主数据 → CN 内容 | CN 父对象及内容缺失需如实表示 |
| `product.process.overview` | Product 主数据 → 默认流程详情 → 步骤主数据 | 从 Product 返回值取默认流程 ID；三段权限边界不同 |
| `lrcp.equipment.overview` | LRCP 主数据 → Recipe Resolution 查询 | 依赖当前对象与版本规则、Utility 授权 |
| `equipment.recipe.overview` | Equipment 主数据 → Recipe Resolution 查询 | 由设备 ID 查询已配置映射 |
| `edc.plan.formula.overview` | EDC Plan 主数据 → Formula 批量搜索 | 仅按 Plan 返回引用查询；批量上限、未找到公式计数及同视图语义 |

当前 7 个计划在 `MdsQueries` 定义，共 15 个静态步骤节点；计划按声明顺序执行，依赖仅读取已完成结果，并受整单截止时间、最大下游调用次数及单批上限约束。仅当父对象不存在（短路）或下游成功响应中关联键为空/部分目标未找到时，按业务读模型显式表示缺项或未命中计数；凡已执行子步骤遇到 `401/403` 权限拒绝、HTTP 200 包装的权限/会话/业务异常、超时、`5xx` 或反序列化失败，以及超出批量上限而未定义显式截断元数据时，均整单失败关闭（fail-closed），不得降级为空子表返回。此处不是通用 DAG/并行编排的需求证明：当前 Framework `BusinessQueryPlanExecutor` 是同步顺序执行器，不自动并行、不提供“部分成功”协议。

## 4. 从服务端能力到 MCP 工具的边界

### 4.1 推荐的能力映射

```text
MDS class/transaction 与 Utility endpoint
    ↓ 业务适配白名单：稳定 ID、参数、数据投影、权限和视图
业务原子查询能力
    ↓ 仅在业务上确有多步稳定意图时，定义固定组合计划
业务组合能力
    ↓ MCP schema / tool 名称
有界、只读、可审计的 MCP 工具面
```

- **不要**按 `MDSClassEnum × MDSTransactionEnum` 自动注册 MCP tool；这会把实现矩阵误当作用户意图目录，也可能把修改、部署、导入、删除交易误暴露。
- 单一 MDS 只读调用且有稳定输入/输出含义时，可成为单一业务工具；若多个对象类共用通用服务，也只有在对象类型可可靠判别、参数与权限可严格约束时才考虑一个参数化业务工具。
- 常用组合只有在关联规则、步骤次序、上限、授权和错误语义固定后，才作为一个组合工具暴露。组合工具内部复用原子适配与类型化读模型；不得让模型发送任意 URL、交易名、权限码或步骤图。
- MCP 工具目录使用业务稳定 ID，不能另建一份与 `MdsCapabilityCatalog` 漂移的平行注册表。若 Web 聊天与 MCP 两个入口都保留，它们只能作为接入适配器，共用一个 MDS 业务目录、身份授权入口及执行器；不保留绕过白名单的旧执行链。若产品只要 MCP，则不为兼容而常驻双入口。

### 4.2 区分 MCP 工具面与 Planner 路由面

MDS MCP server 本身不必内嵌 LLM Planner：MCP 客户端发现固定工具并决定调用；服务端每次调用仍按服务端注册表、认证身份和业务授权验证。MCP `tools/list` 返回工具不等于授权，也不能只依赖客户端隐藏工具。内部 Planner 的 Prompt 预算和本次目录白名单也不自动适用于远端 MCP 客户端。盘点时讨论的 `FULL/LEXICAL/HYBRID` 分级路线现已撤销，后续以第五节和 TODO 为准；不在服务端新增问题关键词筛选。

**2026-12-03 盘点当时快照（下述缺口不代表现状）**：当时 `MdsCapabilityCatalog` 定义 Planner 的业务能力描述和字符串参数，不是已经完成的 MCP JSON Schema。当时 core 的 `CapabilityDescription` 也不足以充当 schema 出口：其参数描述未带出 `Parameter.format`，且没有结构化输出形状契约。MCP 落地时应在唯一业务能力定义中补齐实际需要的协议无关类型、必填、格式/枚举/长度及必要输出投影约束，由 MCP adapter 转换为 JSON Schema；暴露元数据与执行 scope 必须从同一冻结快照产生，不得维护平行语义/路由注册表。不要预建协议不要求的输出字段。若无需 Web Planner，MCP-only 服务不应为兼容保留内部 LLM 规划和候选路由。

**2026-12-05 现状**：`ParameterSchema` 元数据出口与 Stage 0 工具 JSON Schema 已落地；当前接入与执行边界见[能力指南](mds-assistant-capability-guide.md)，开发联调步骤见[实机清单](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#当前基线与执行顺序)。不再按上述历史缺口重复建设。

### 4.3 三层责任

| 层 | MDS MCP 服务职责 |
| --- | --- |
| 通用框架 / MCP 适配 | MCP 传输、协议生命周期、通用认证桥接、请求隔离、限时/并发治理；通用能力目录与请求执行约束（如由 Agent 调用能力目录） |
| MDS 应用 | MCP 工具语义与 schema、MDS 对象类型/标识解析、只读操作白名单、显式权限映射、MaxKey/OIDC 身份到 MDS 账号/会话的可信绑定、Utility 注解授权、业务组合计划、结果投影与审计 |
| MDS 服务 | 最终对象级数据可见性与操作权限裁决 |

**2026-12-03 盘点当时快照**：当时本仓已有通用 `agent-platform-mcp-adapter` 的 stateless WebMVC 传输和认证/业务凭据桥接；`samples/mds-assistant` 尚未装配为 MDS MCP 服务，其 Web 登录经 `MdsSessions` 取得 MDS 会话的方式与通用 MCP bearer/broker 身份模型不能未经验证直接等同。接入时应优先复用可复用 transport/认证边界，并由业务侧实现经过确认的用户到 MDS 凭据映射；不得退化成共享管理员令牌。

**2026-12-06 现状**：Stage 0 MCP 两项工具的垂直切片已落地并默认关闭；按开发需要验证每用户凭据桥接、权限与跨入口行为。实现以[能力指南](mds-assistant-capability-guide.md)为准，验收以[实机清单](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md)为准；Web 的账号配置不等于 MCP 的身份桥接。

## 5. 按现行架构调整后续推进（2026-12-05）

2026-12-03 的 Stage 0～4 与 Small/Medium/Large 路由建议已由[TODO 推进顺序](todo.md#推进顺序与验收门槛)替代。当前目录为 22 项、完整渲染且超预算拒绝；旧“目录适中即 LEXICAL”“分层 lexical/HYBRID 升级”的安排撤销，不再是未来实施项。自然语言语义始终由模型理解，不能以目录优化之名恢复代码原文匹配。

| 原规划 | 当前处理 | 推进依据 |
| --- | --- | --- |
| 建立可靠清单、核验 DTO/权限/视图 | 按对象域持续梳理单项与固定组合候选，逐批核实契约 | 原始盘点作为候选来源；记录已支持、可接入、受阻及不适合的原因，逐项确认版本、授权、范围及预算 |
| MCP 垂直切片 | 保留已实现的两项工具，按开发需要补实机联调证据 | 按[Stage 0 实机清单](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#当前基线与执行顺序)验收，不重建切片或自动扩量 |
| 先扩原子、再扩组合工具 | 业务侧先补现有链路单项，再延伸固定组合与其他业务域 | 当前 2A/2B 基线已有开发验证；按 TODO 批次逐项提供结构、模型和权限证据，Web 扩展不自动扩 MCP |
| lexical/HYBRID 分层升级 | 撤销旧词法路线，取消按能力数量自动升级 | 仅在真实预算、延迟或语义评测暴露问题时再评审目录组织；代码子集只来自可信配置或结构化边界 |
| 多域分派、复杂通用执行器 | 继续按真实共性需求触发 | 第二个独立治理域或多个业务确有共同执行语义时再设计，模型不生成任意 URL、交易或执行图 |

Web 定向路径、MCP 启用与可选全局查询分别验收。全局仍关闭，未来开放必须证明服务端分页/有界读取、能力允许范围、账号授权、结果/时间预算和数据权限。前四节的 513 个底层只读交易组合不产生自动暴露清单，也不构成开放全局的依据。具体任务状态只在 TODO 跟踪，不在本盘点文档重建清单。

<a id="mds-coverage-20261206"></a>

### 2026-12-07 现行覆盖与候选域

下表依据现役 41 项注册目录区分业务覆盖；候选不是已注册能力，也不代表实机已经可用。2026-12-03 的 513 个交易组合未重扫。后续任务和完成状态统一在 [TODO 两条主线](todo.md#mds-单项与固定组合扩展)维护。

| 业务域 | 已有覆盖 | 优先核实的缺口或候选 |
| --- | --- | --- |
| 工艺流程、Route、Step、CPO | 流程最新/详情/版本/部署状态、Step 主数据、流程步骤组合、CPO 详情与步骤组合及 LRCP / EDC 配置组合、Route 详情、步骤固定组合与有界操作历史（12 项） | Route 最近操作历史（单对象、20 条首屏）已接入，使用 Route_History；通用历史差异因 historyId 对象归属校验未证实暂不注册 |
| Product | 主数据与默认流程步骤组合（2 项） | 同对象历史 / 比较；产品其他关联域逐项核实，不能从默认流程推导任意下游 |
| Equipment、LRCP、Machine Recipe | 设备主数据、LRCP 详情、LRCP / 设备两种配方映射组合、Machine Recipe 详情、LRCP → EDC Plan / Spec 固定组合（6 项） | 继续依据实际 DTO 扩展；特殊配置只含 Spec，不能臆造 Plan |
| EDC | Plan / Spec / Formula 单项、Plan → Formula 组合（4 项） | 已作为 LRCP 与 CPO 固定组合的原子查询；Spec 与 Plan 关系由实际 DTO 证明，不能按名称猜配 |
| CN 与横向关联 | CN 概览、10 类对象关联报告与 CN 绑定对象一层影响面（3 项） | 有界影响面已接入，最多 10 个白名单对象 / 12 次读取 / 200 条记录；不猜 Recipe 命名空间，服务端无分页；已有对象历史与差异逐项核实 |
| 厂务组织 | Fab、Area、Department 单对象主数据（3 项），共用严格字段契约 | 不展开组织人员或权限；科室清单、区域设备等子列表另行核实范围 |
| BOM / 耐用品 | BOM 头部及 Carrier / Category / Usage Type、Reticle / Group / Pod / Pod Type 单对象主数据（8 项） | 不展开 BOM 明细、人员、权限或任意关联；Carrier/Reticle 数值与开关配置不在本批文本投影范围 |
| 基础代码 | Reason Code / Message Code / CDA Code 当前视图详情（3 项）；共享双字段身份、读取与严格文本投影 | 按真实类别.代码、服务.消息代码、自定义类型.代码核验输入与返回；只显示通知标识，不展开通知接收者、部门或权限。离线接入完成，真实成功读取待联调，见[本批证据](validation/mds-code-details-batch-2026-12-07/README.md) |
| Material | 尚无专属能力 | 有独立版本开关，不能复用 Recipe 版本语义；待专属版本契约核实后成组接入。HistoryDiff、未证实服务端分页的搜索、权限管理及写入继续受阻/不适合自动开放 |

Route 有界历史沿 ObjectHistoryListService 与 HistoryQueryParam 接入 GET_OBJECT_HISTORY；固定 pageNumber=1/pageSize=20，使用 Route_History 操作权限，按精确 refIdent 回包校验且只保留审计摘要字段。HistoryDiffQueryParam 仅含 historyId，HistoryDiffQueryService 按该 ID 查单记录；本轮未证实额外对象归属校验，因此未开放差异查询。

本轮定向核对外部源码：RouteQueryService（process/service/route）与 RecipeQueryService（eqp/service/rcp）均以 QueryParam 注册 GET_OBJECT_INFO；RouteDTO 含 operationList，RouteOperationDTO 含 stepIdent 及默认配方 / EDC 引用；RecipeDTO 含命名空间、版本与设备列表。两项详情已接入目录并有投影与边界测试；真实 A/B 读取均按当前 ACL 被拒绝，尚无真实成功读取证据，详见[本轮记录](validation/mds-route-recipe-2026-12-06/README.md)。本仓 MdsQueries 的 LogicalRecipeDefaultSet / LogicalRecipeSpecialSet 提供 EDC 关联字段，EdcPlanItem 提供 formulaIdent；组合只沿这些已返回的标识查询。LRCP → EDC 固定组合已实现，按类型和标识去重、最多 10 个关联对象 / 11 次调用，复用默认 20 秒整单预算，代码与离线结果见[本轮记录](validation/mds-lrcp-edc-2026-12-06/README.md)；真实成功读取另行联调。Route → Step 也已实现：依据 RouteOperationDTO.stepIdent 和 utility StepSearchParam.idents 精确批量关联，最多 50 个去重标识 / 2 次读取，共享默认 20 秒预算；Route 父权限为 Route_Search，Step 批量端点权限为 Flow_Modelling，不因注册而扩权。三类关联状态、完整操作计数与离线边界见[本轮记录](validation/mds-route-step-2026-12-06/README.md)。CPO → LRCP / EDC 已沿 CpoFlowOperationDTO 三类 InProcess 字段接入；父权限 U_Cpo_Flow_Query，子对象按各自 Search 权限读取。最多 10 个规范化去重关联 / 11 次调用、共享默认 20 秒预算，不递归展开 LRCP 或 Formula；代码与离线边界见[本轮记录](validation/mds-cpo-config-2026-12-06/README.md)。

## 6. MCP 服务验收矩阵

| 维度 | 必须验证 |
| --- | --- |
| 工具目录（MCP 面） | `tools/list` 的工具 ID/说明/参数及必要输出 schema 与启动期冻结的 exposed scope 来自同一能力快照；启动时拒绝 `null`/空白/未登记 ID；空暴露集可表示全部禁用，若部署要求至少一项由业务装配校验。`tools/call` 在协议外层 envelope 解析后、能力专属参数解析/schema 校验前先按 tool ID 校验获准暴露范围，以通用错误拒绝未暴露/未登记能力；获准后再做该工具参数/schema 校验，最后由 executor 复核 scope/业务参数并在校验通过后才取凭据（无参数探测 oracle）；请求处理代码拿不到 raw handler 或目录全量 unscoped executor；不存在动态 URL、class、transaction、权限码或计划图入参 |
| 认证授权（共用执行面） | 未认证请求拒绝；调用人可信身份只能来自服务端认证上下文；MDS 凭据严格绑定该身份；`MPERM_OP_ID` 显式映射且无 `admin` 回落；Utility endpoint 各自授权与错误码映射有效 |
| 数据正确性（共用执行面） | 返回标识与请求一致；生产/建模视图明确；字段投影白名单生效；业务空值、合法缺关联、显式列表截断标志和真实总数准确 |
| 组合完整性（共用执行面） | 每个依赖调用按固定次序执行；真实关联键；父缺失短路；任何子步骤 `401/403`、HTTP 200 包装错误码、超时、`5xx` 或解析异常均整单 fail-closed（不伪装为空关联）；单批上限、整体下游调用数上限与整单截止时间受控 |
| 隔离与资源（共用 / MCP 面） | 并发调用之间无身份/凭据/参数串扰；请求参数与负载上限、每请求/整单超时、下游连接池/并发上限及返回投影体积有界；请求取消语义经验证 |
| MCP 协议与客户端联调（MCP 面） | 在目标 MCP 客户端真实联调 `tools/list`、`tools/call`、参数校验错误、结构化结果、错误对象和超时行为；服务端每次 `tools/call` 均独立校验暴露白名单、schema 与业务授权；结果与错误对象不泄漏 token、会话凭据、权限头或原始未投影对象 |
| 内部 Planner 结构化提案与预算验收（仅保留内部 Planner 时适用） | 按[现行结构化提案设计](capability-routing-architecture-design-2026-12-03.md)与[TODO 推进顺序](todo.md#推进顺序与验收门槛)分别留存严格协议/执行边界、真实模型语义及真实权限报告。完整目录渲染，超预算 fail-closed；本表不另定义词法候选或目录裁剪指标。该项不套用于 MCP-only，也不以底层交易数量推断模型质量 |

## 7. 本次操作记录

1. 读取 `ub-mode`、中文仓库编码保护和 CodeGraph 使用说明，检查工作区预存改动，避免覆盖用户已有修改。
2. 只读核对本仓 `MdsCapabilityCatalog`、`MdsQueries`、现有 7 个业务计划、MCP adapter 和 MDS capability guide。
3. 只读扫描外部 `mycim-mds` 的 service annotations、类/交易枚举、通用 REST 路由及 Utility endpoint mapping，按显式只读交易清单统计。
4. 依据可复算口径修订路由方案和相关指南；不修改 MDS 外部仓及 Java 实现。
5. 按 MCP 与内部 Planner 分别梳理验收边界，更新架构稿、复核清单和能力扩展文档的交叉引用。
6. 执行 UTF-8/编码守卫、Markdown 链接/结构及 Git 差异检查；确认本轮未修改外部 MDS 仓和 Java 实现。
7. 合入 Gemini 独立技术复核修正（2026-12-03）：细化固定组合的业务缺关联与子步骤异常/超限 fail-closed 边界；将 Planner 专属预算独立列项，并明确 MCP 获准暴露子集与服务端拒绝规则。
8. Codex 源码交叉复核发现 core 当前公开 `capabilities()` 与 `Capability.handler()` 可绕过目录执行校验；更新设计稿与验收矩阵，要求 handler 封装及 scoped executor。此为待实施代码缺口，本轮未修改 Java。
9. Gemini 结合本地源码对 v7 复核并同步 v8 契约（2026-12-03）：补齐 MCP `exposedExecutor` 启动期 fail-fast 冻结、`tools/list` 同源出口与 scope 先于参数校验的验收要求；未修改外部 MDS 仓及 Java 实现。
10. Codex 对 v8 再做源码交叉复核，补记 MCP adapter tool ID/schema 校验顺序及 `CapabilityDescription` 约束信息不足两项契约缺口，指出空暴露集应由业务部署策略决定，并区分运行时行为测试与 API/架构边界测试，形成 v9；未修改 Java。
11. Gemini 完成对 v9 的终核确认（2026-12-03）：接受 V8-1/V8-2/V8-3 与测试拆分，无新增文档层缺陷，设计契约冻结为 C1 与 Stage 0 实施前基线；未修改外部 MDS 仓及 Java 实现。
