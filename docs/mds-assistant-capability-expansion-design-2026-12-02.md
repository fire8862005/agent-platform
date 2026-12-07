# MDS Assistant 能力扩展历史设计与实施记录（2026-12-02～03）

> **2026-12-05 协议替换**：自然语言理解统一由 LLM 完成，删除原文语义复判和词法能力路由；提案显式声明范围，账号能力授权默认拒绝，无界全局查询关闭。当前执行协议以[结构化提案设计](capability-routing-architecture-design-2026-12-03.md)为准，本文第 24 节及此前模型结果仅为旧协议历史，不能外推为本轮模型质量结论。

> **历史状态（2026-12-02～03）**：设计评审修订稿 v10（保留第 23 节代码修复复核与第 24 节 62 次真实模型测试结论；新增 2026-12-03 MDS 源码规模盘点，核正业务目录为 21 项、当前固定组合为 7 项。默认模型配置下的路由质量尚未通过该组测试；MDS / MaxKey / RAG 真实环境完整验收仍未完成）。
>
> **源码核实基线**：文中涉及的 MDS 后端接口路径、精确权限码（`MPERM_OP_ID`）、请求参数、响应字段与版本/命名空间/视图语义均核对自外部本地仓 `D:\work\fa\code\mes\xindao\mycim-mds`；助手侧扩展点核对自本仓库 `samples/mds-assistant` 与 `agent-platform-core`。本文包含初始设计与后续实施审核记录；第 1～24 节中的“当前”指当时的设计或实现，第 24 节仅为旧协议验证，不描述现行架构。

> **现行入口（2026-12-06）**：当前目录为 **38 项（26 单项、11 固定组合、1 横向查询）**，含 Route / Machine Recipe 定向详情、LRCP → EDC、Route → Step、CPO → LRCP / EDC、Route 有界操作历史、CN 绑定对象一层影响面、Fab 与跨域主数据整批；最近一次[完整离线验证](validation/mds-master-data-batch-2026-12-06/README.md)与真实联调状态分别记录；MDS 六字段协议、严格转换、默认拒绝授权和关闭全局的边界见[结构化提案设计](capability-routing-architecture-design-2026-12-03.md)与[能力指南](mds-assistant-capability-guide.md)。框架现已提供托管转换器和领域约束注入，本文旧“零侵入核心”约定不再作为后续约束。原始源码盘点和旧协议结果保留，不将旧模型结果用于新协议质量验收；后续状态只在 [TODO](todo.md#结构化提案与查询边界) 跟踪。

---

## 1. 背景与设计目标

当前仓库 `samples/mds-assistant` 的能力目录已注册 **21 项业务查询能力**（13 项单服务/单业务查询 + 7 项跨接口组合 + 1 项横向通用查询；源码注册不等于生产已部署）。当前 MDS 源码盘点见[能力与 MCP 盘点](mds-service-capability-inventory-2026-12-03.md)：统计对应外部仓 HEAD `5b912e5a1ae995a0b0af2bb136b65d8f4ebd2b9b` 的未清洁工作区（存在未提交/未跟踪改动），不代表干净提交或生产实例；722 个生产 `@ServiceDefinition` 声明、1,424 个 class-transaction 注册组合，其中按显式只读交易清单为 513 个；`utility` 下有 22 个控制器和 146 个 HTTP 映射声明。旧版本“506 个只读交易”的统计口径无法在当前源码按同一方法复现，不再作为当前规模结论。

本次扩展聚焦日常生产与建模排查最高频的两大主线：

1. **Product / LRCP / EDC 业务链路**：产品主数据与工艺流程联动、逻辑配方与机台配方映射及部署状态、量测计划 / 规格 / 公式串联。
2. **CN 变更单 + 通用影响面（`SvcRelatedObject`）**：变更单绑定对象与部署状态核查、跨对象引用 / 被引用影响面分析。

### 核心设计原则

- **只读优先、白名单治理**：全部新增能力保持只读，不引入写接口；能力、参数正则与投影字段均由 Java 端白名单控制，符合[能力扩展指南](mds-assistant-capability-guide.md)既有约定。
- **不把底层 class × transaction 矩阵自动暴露成业务能力**：采用高频专有能力与有证据的横向通用能力收敛目录，首批净增 **11 项**（当前注册总数 **21 项**）。上下文预算可约束模型输入规模，但不构成路由准确率保证；详见 2026-12-03 [MDS 源码能力盘点](mds-service-capability-inventory-2026-12-03.md)。
- **显式权限头（`MPERM_OP_ID`）强约束**：`mycim-mds` 的 `RestEndpoint`（`POST /api/{className}/{transactionId}`）声明了 `@RequestHeader(value = "MPERM_OP_ID", defaultValue = "admin")`。所有对 `/api/**` 的调用**必须显式传入对应业务权限码**，禁止缺省回落到 `"admin"`。
- **数据视图一致、组合 fail-closed 与诚实缺失**：组合查询全部统一在当前建模视图（`productionDataFlag=false`）下执行；中间步骤遇到下游 403 时整单拒绝返回 `BUSINESS_PERMISSION_DENIED`；业务关联缺失或子项为空时诚实保留父摘要并留空，绝不脑补或虚构子行。
- **先减法重构、不留历史双轨（`ub-mode`）**：不保留 `samples/mds-assistant` 内不合理的旧协议与前置截断双轨（如 `flowDetail` / `cpoFlowDetail` 的前置 `.limit(50)`、`Equipment` 混入展示 `Field`、`app.js` 的 `matrix` / `detail.operations` / `stepName` 特例分支），全部重构收口为单一数据流与单一详情投影协议。
- **零侵入框架核心**：不修改 `agent-platform-core`（`BusinessQueryCatalog`、`BusinessQueryPlanExecutor`、`AgentQueryResult<T>`）、`agent-platform-spring-ai` 与 `agent-platform-identity`；重构全部限定在 `samples/mds-assistant` 业务应用内。

---

## 2. 总体架构与路由拓扑

```mermaid
flowchart TD
    U["用户提问 POST /api/chat"] --> W["MdsWeb (OIDC 身份 + 会话快照 + CAS)"]
    W --> P["Planner: mds-query-planner (JSON Proposal)"]
    P --> V["MdsBusinessQuery 护栏校验"]

    V -->|KNOWLEDGE_QA| K["MdsKnowledgeQa (PG/pgvector RAG)"]
    V -->|CAPABILITY_DISCOVERY| C["assistant.capabilities (21 项清单元数据)"]
    V -->|BUSINESS_QUERY| G["参数校验与防幻觉护栏 (完整 token ident + objectType 白名单)"]

    G --> CAT["BusinessQueryCatalog (21 项受控能力)"]
    CAT --> S1["现有 10 项: Flow / Step / CPO / Equipment"]
    CAT --> S2["Product 链路: product.master / product.process.overview"]
    CAT --> S3["LRCP 链路: lrcp.detail / lrcp.equipment.overview / equipment.recipe.overview"]
    CAT --> S4["EDC 链路: edc.plan.detail / edc.spec.detail / edc.formula.detail / edc.plan.formula.overview"]
    CAT --> S5["CN + 影响面: cn.overview / object.related (泛化 10 类对象)"]

    S1 & S2 & S3 & S4 & S5 --> MDS["mycim-mds (/api/{classId}/{tx} + /utility/**)"]
```

### 为什么首批新增 11 项而不是按对象穷举？

- `object.related(objectType, ident)` 复用 `mycim-mds` 统一协议 `/api/{classId}/SvcRelatedObject`，**1 个 Capability 覆盖 10 个高频建模对象的影响面查询**，省去 9 个重复注册项。
- 不单独暴露 `recipe.resolution.query`，由 `lrcp.equipment.overview` 与 `equipment.recipe.overview` 覆盖按 LRCP 和按设备两个查询方向，减少 Planner 路由歧义。

### 2.1 框架层与业务层职责边界（严格单向依赖：MDS 应用 → 框架）

遵循 [architecture.md](architecture.md) 与 [identity-and-query-result.md](identity-and-query-result.md)，下表约束**逻辑职责**（不强行按行拆新模块或新接口层；现有实现清晰时保持局部代码）。**本轮设计对框架层（`core / spring-ai / identity`）零改动**：

| 层次与模块 | 负责的决策与数据 | 严格边界（禁止越界） |
| --- | --- | --- |
| **框架层** `core`：`BusinessQueryCatalog` | 通用能力注册、参数结构/正则校验、白名单分派、目录描述派生 | 不解释 MDS 类、版本开关、命名空间、权限码或展示字段 |
| **框架层** `core`：`BusinessQueryPlanExecutor`、`AgentQueryResult<T>` | 校验并执行应用声明的步骤依赖、共享本次凭据、调用 assembler；承载通用结果 envelope（`total >= rows.size()`） | 不包含 MDS 固定步骤图、关联规则、父缺失短路、403 策略或展示分区 |
| **框架层** `spring-ai`：Planner 执行设施 | Agent 调用、上下文预算、`AgentExecutionPolicy`（仅覆盖该 Agent 调用作用域）与结构化提案转换 | 不选 MDS HTTP 路径、不补业务标识、不授予权限；其 90s 上限不覆盖后续业务 HTTP |
| **框架层** `identity` + 应用 `MdsSessions` / 下游 MDS | 框架提供可信 OIDC 身份与租约机制，应用完成账号映射与凭据传递，MDS 服务端执行最终操作与数据权限校验 | 能力登记或传入 `MPERM_OP_ID` 均不代表用户已获授权 |
| **业务层** `mds-assistant`：`MdsCapabilitySpec` / 目录装配 | 单一来源定义业务能力、参数、路由提示、分类与摘要模板，同步派生清单、Planner 描述和回复文案 | 不另建与 `BusinessQueryCatalog` 平行的 ID/参数/路由注册表 |
| **业务层** `mds-assistant`：`MdsBusinessQuery` | 提案合法性、用户原话完整 token 与历史继承授权、能力选择及业务答复协调 | 不承载 HTTP 解析、跨对象关联或展示分页；Prompt 建议不代替服务端护栏 |
| **业务层** `mds-assistant`：对象规则与规范化（`MdsObjectType` / `MdsClassSpec`） | 在入站适配边界一次性解析 `objectType`、`mds.recipe-version-control`、版本与命名空间，产出已校验对象引用 | 单一规则来源；下游 HTTP 与投影直接消费已解析引用，不重复拆串或二次补版本 |
| **业务层** `mds-assistant`：HTTP 适配 | 精确路径、请求 JSON、显式 `MPERM_OP_ID`、同视图参数、不存在/拒绝/失败解析及单次调用时限 | 只在边界将外部 JSON 解析为类型化领域读模型；不通过展示标签传业务属性；不拼装 UI 分区 |
| **业务层** `mds-assistant`：固定计划与纯函数关联 | 定义步骤依赖、父缺失短路、基于完整领域列表的计数与关联、查询项数上限、业务预算与回退政策 | 编排处理 I/O，关联与计数保持纯函数；只消费领域读模型，绝不读取 `DetailOverview` / `Field.label` / 页面行 `Map` |
| **业务层** `mds-assistant`：详情投影与 `app.js` | Java 投影白名单字段、列定义、中文提示、展示行上限；前端按稳定结构渲染空态、截断与数值 `0`/`false` | `DetailOverview / DetailSection` 属于本应用展示协议；页面不反推业务状态、不拼接接口、不决定权限 |

---

## 3. 新增能力目录详细契约（首批净增 11 项，目录总计 21 项）

### 3.1 能力总表

| 序号 | Capability ID | 类型 | 参数与标识规则 | 底层 MDS 接口 | 所需权限（`MPERM_OP_ID` / 注解） | 展示模式 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `product.master` | 单项查询 | `ident`（必填，版本化标识 `ID.V`） | `POST /api/PR03/SvcGetObjectInfo` | `Product_Search` | `detail` |
| 2 | `product.process.overview` | 跨接口组合 | `ident`（必填，产品完整标识 `ID.V`） | `PR03/SvcGetObjectInfo` → `/utility/flow/searchFlowDetail` → `/utility/flow/step/searchStepList` | `Product_Search`（`MPERM_OP_ID`）+ `U_Flow_Query`（注解）+ `Flow_Modelling`（注解） | `detail`（含子表） |
| 3 | `lrcp.detail` | 单项查询 | `ident`（必填，LRCP 专属规则，见 3.3 规则表） | `POST /api/EQ10/SvcGetObjectInfo` | `Logical_Recipe_Search` | `detail`（含多子表） |
| 4 | `lrcp.equipment.overview` | 跨接口组合 | `ident`（必填，LRCP 专属规则，见 3.3 规则表） | `EQ10/SvcGetObjectInfo` + `/utility/recipe/resolution/query` | `Logical_Recipe_Search` + `U_Recipe_Resolution_Query` | `detail`（含子表） |
| 5 | `equipment.recipe.overview` | 跨接口组合 | `ident`（必填，设备 ID） | `EQ01/SvcGetObjectInfo` + `/utility/recipe/resolution/query` | `Equipment_Search` + `U_Recipe_Resolution_Query` | `detail`（含子表） |
| 6 | `edc.plan.detail` | 单项查询 | `ident`（必填，EDC Plan 标识） | `POST /api/EQ12/SvcGetObjectInfo` | `EDC_Plan_Search` | `detail`（含子表） |
| 7 | `edc.spec.detail` | 单项查询 | `ident`（必填，EDC Spec 标识） | `POST /api/EQ13/SvcGetObjectInfo` | `EDC_Specifications_Search` | `detail`（含子表） |
| 8 | `edc.formula.detail` | 单项查询 | `ident`（必填，Formula 标识） | `POST /api/EQ14/SvcGetObjectInfo` | `Calculation_Formula_Search` | `detail` |
| 9 | `edc.plan.formula.overview` | 跨接口组合 | `ident`（必填，EDC Plan 标识） | `EQ12/SvcGetObjectInfo` → `EQ14/SvcSearchObjectInfo`（见 3.4） | `EDC_Plan_Search` + `Calculation_Formula_Search` | `detail`（含子表） |
| 10 | `cn.overview` | 跨接口组合 | `ident`（必填，CN 编号） | `CN/SvcGetObjectInfo` + `CN/SvcGetCnContents` | `Change_Notice_Search` | `detail`（含子表） |
| 11 | `object.related` | 泛化横向查询 | `objectType`（必填 10 类枚举）+ `ident`（必填，LRCP 与 Recipe 各自独立校验，见 3.5） | `POST /api/{classId}/SvcRelatedObject` | 对应对象 `*_Report`（见 3.5 表） | `detail`（含统计与子表） |

---

### 3.2 模块 A：Product 链路

#### 1) `product.master`（单项）
- **MDS 接口**：`POST /api/PR03/SvcGetObjectInfo`，Header `MPERM_OP_ID: Product_Search`
- **入参**：`{"ident": "<ident>", "productionDataFlag": false}`（`QueryParam`）
- **标识一致性与不存在处理**：严格校验 `requested.equals(returned)`；对象不存在按第 4.3 节窄匹配规则处理。
- **投影字段**（`fields`，来自 `prod/.../ProductDTO`）：
  - `ident`、`productId`、`version`、`description`、`productType`、`productPhase`、`productGroupIdent`、`manufacturingLayerIdent`、`defaultProcessIdent`、`reticleSetIdent`、`carrierUsageTypeIdent`、`lotGenerateType`、`curSetupState`、`curWorkState`、`changedNoticeIdent`

#### 2) `product.process.overview`（跨接口组合）
- **Plan 编排（3 步，全程消费未截断领域读模型）与权限机制（回应 S01 / A01 / A01-R1）**：
  1. `product`：调用领域读取 `fetchProductReadModel(ref, token)`（`POST /api/PR03/SvcGetObjectInfo`，显式 Header `MPERM_OP_ID: Product_Search`），产出 `ProductReadModel`；若产品不存在直接短路返回 `total = 0`
  2. `flow`（依赖 `product`）：直接从 `ProductReadModel.defaultProcessIdent()` 取值；若为空则跳过下游（不调 MDS，不额外索取流程/步骤权限）；非空时调用统一重构后的完整流程领域读取 **`fetchFlowReadModel(token, defaultProcessIdent)`**（`POST /utility/flow/searchFlowDetail`，服务端固定 `@PreAuthorize("checkOperationPermission('U_Flow_Query')")`），**保留完整未截断 `operationList` 与真实操作总数**（`flow.detail`、`flow.step.overview` 与 `product.process.overview` 共享同一读模型，彻底移除旧 `flowDetail` 的前置 `.limit(50)`）
  3. `steps`（依赖 `flow`）：基于**完整未截断 `FlowReadModel.operations()`** 提取全部去重非空 `stepId`；若流程不存在或无待查步骤则跳过（不额外索取步骤权限）；否则调用 `stepMaster(token, stepIdents)`（`POST /utility/flow/step/searchStepList`，服务端固定 `@PreAuthorize("checkOperationPermission('Flow_Modelling')")`）。如后续需限制单次步骤批量查询规模，须单独定义业务调用上限并显式报告未查计数，**不得借 50 行展示截断隐式限制查询**
- **鉴权区分说明**：`/api/**` 接口由调用方显式传 `MPERM_OP_ID`，而 Utility Endpoint 由 MDS 服务端固定 `@PreAuthorize` 注解鉴权（传额外 Header 不能代替 `U_Flow_Query` 或 `Flow_Modelling`，不修改 MDS 权限机制）。
- **部分 403 策略**：实际执行的任意步骤遇 403 统一抛出 `QueryDenied` → `BUSINESS_PERMISSION_DENIED`（fail-closed）。
- **纯函数关联与最终展示投影（`displayMode = "detail"`, `total = 1`）**：
  - 纯函数在完整 `FlowReadModel.operations()` 与 `StepMaster` 集合上完成关联和完整计数，最后投影阶段再按 50 行截断展示
  - `fields`：产品标识、产品类型、产品组、默认流程标识、产品部署状态、完整流程操作总数、已关联步骤数
  - `sections`：1 节「默认流程步骤总览」（`operationNo / stepIdent / stepName / capability / stepType / state`，展示上限 50，附真实 `totalCount` 与截断说明）
  - `notices`：`defaultProcessIdent` 为空时提示“该产品未绑定默认流程”；流程未查到时提示“绑定的默认流程未返回匹配记录”

---

### 3.3 模块 B：LRCP & Recipe Resolution 链路

> **关键源码核实 1（LRCP 版本双态确定性契约，回应 C01 / R01）**：
> - `mycim-mds/commons/.../VersionUtils.java` 中 `RECIPE_VERSION_CLASSES` 包含 `RECIPE` 与 `LOGICAL_RECIPE`，受 `MDSENV` 中的 `RECIPE_VERSION_CONTROL`（默认 `false`）控制。
> - 助手侧新增显式配置项 **`mds.recipe-version-control`**（环境变量 `MDS_RECIPE_VERSION_CONTROL`，默认 `false`，部署时需与目标 MDS 环境一致）。
> - **Planner 职责**：严禁 Planner 补写或删除版本号，始终原样逐字提取用户问题中的 `ident`。
> - **LRCP 专属输入正则**：`^[A-Za-z0-9_-]{1,128}(\.[0-9]{1,12})?$`（**仅用于 `LOGICAL_RECIPE`，绝不与 `RECIPE` 共用**）。
> - **适配层确定性规则表（按配置 × 输入形态穷举，零歧义、无单向漏洞）**：
>
> | `mds.recipe-version-control` | 用户输入形式 | 适配层动作 | 实际发往 MDS 的查库 `ident` | 允许的 `SvcGetObjectInfo` 响应 `ident` | 允许的 `SvcRelatedObject` 响应 `ident` |
> | --- | --- | --- | --- | --- | --- |
> | `false`（默认，关版本） | `LRCP_A`（无版本） | 合法；规范化查库键 `LRCP_A.0`（或发 `LRCP_A`，MDS 内部 `addVersion` 查 `LRCP_A.0`） | `LRCP_A.0` | **严格等于 `LRCP_A`**（`removeRecipeVersion` 剥离 `.0`） | **严格等于发出的 `LRCP_A.0`**（`RelatedReportService` 原样回显） |
> | `false` | `LRCP_A.0`（显式 `.0`） | 合法；保留查库键 `LRCP_A.0` | `LRCP_A.0` | **严格等于 `LRCP_A`** | **严格等于 `LRCP_A.0`** |
> | `false` | `LRCP_A.1`（显式非零版本 `v != 0`） | **明确拒绝（`QUERY_CLARIFY`）**，提示当前环境未开启 Recipe 版本管控，仅支持无版本或 `.0` 标识 | 不发请求 | — | — |
> | `true`（开版本） | `LRCP_A.0` / `LRCP_A.2`（显式 `ID.V`） | 合法；保留查库键 `LRCP_A.V` | `LRCP_A.V` | **严格等于 `LRCP_A.V`** | **严格等于 `LRCP_A.V`** |
> | `true` | `LRCP_A`（缺版本号） | 合法；适配层确定性补默认版本 `.0`（与 MDS `addVersion` 一致） | `LRCP_A.0` | **严格等于 `LRCP_A.0`**（并在结果/摘要显式展示 `LRCP_A.0`） | **严格等于 `LRCP_A.0`** |
>
> 注：对以上每一条合法分支，响应标识校验均退化为**唯一的精确字符串相等比较**，彻底消除单向比较与放宽校验风险；若 MDS 返回不同基名或不同版本号一律拒绝。
>
> **关键源码核实 2（权限与状态语义，回应 C03）**：
> - `RecipeResolutionEndpoint` 中 `POST /utility/recipe/resolution/query` 绑定 `U_Recipe_Resolution_Query`（而 `getLrcpByEqp` 绑定 `U_Recipe_Resolution_Compare`），故统一走 `/query`。
> - `ResolutionQueryService.doQuery(...)` 同时返回 `STATE_DEPLOYED / STATE_WAIT_FOR_DEPLOY / STATE_FAILED_TO_DEPLOY` 三种状态记录。**所有能力描述、路由提示、摘要文案和页面标题统一表述为“配方映射及部署状态”**，绝不承诺“可执行机台”。

#### 3) `lrcp.detail`（单项）
- **MDS 接口**：`POST /api/EQ10/SvcGetObjectInfo`，Header `MPERM_OP_ID: Logical_Recipe_Search`
- **入参**：`{"ident": "<normalizedLrcpIdent>", "productionDataFlag": false}`
- **结果模型（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：`ident`、`lrcpId`、`version`、`description`、`resolutionType`、`chamberFlowMode`、`processTime`、`multipleChamberSupport`、`curSetupState`、`changedNoticeIdent`
  - `sections`（2 节，各截断上限 50 并回传真实 `totalCount`）：
    1. 「默认配方设置（Default Set）」：`seqNo`、`rcpIdent`、`edcPlanIdent`、`edcSpecIdent`、`description`
    2. 「特殊机台设置（Special Set）」：`seqNo`、`eqpIdent`、`rcpIdent`、`edcSpecIdent`

#### 4) `lrcp.equipment.overview`（跨接口组合：按 LRCP 查配方映射及部署状态）
- **Plan 编排（2 步，消费领域读模型）**：
  1. `lrcp`：调用领域读取 `fetchLogicalRecipeReadModel(token, ref)`（`EQ10/SvcGetObjectInfo`），产出 `LogicalRecipeReadModel`；不存在时短路返回 `total = 0`
  2. `resolution`（依赖 `lrcp`）：调用 `fetchRecipeResolutions(token, Map.of("lrcpIdent", lrcp.ident()))`（`POST /utility/recipe/resolution/query`；实机联调需核实 `MDSUT_RECIPE.LRCP_IDENT` 在当前版本开关下的存储形态）
- **最终展示投影（`displayMode = "detail"`, `total = 1`）**（回应 R03，移除未定义关联来源的 `defaultEdcPlan / defaultEdcSpec` 列）：
  - `fields`：LRCP 标识、解析类型、腔室模式、LRCP 部署状态、基于完整映射列表统计的总数与各部署状态分布计数
  - `sections`：1 节「机台配方映射及部署状态」（仅投影 `RecipeResolutionDTO` 真实字段：`eqpIdent / rcpIdent / resolutionType / priority / chamberFlowMode / peAreaIdent / state`，展示上限 50，空态提示“未配置 Recipe Resolution 机台映射”）
  - `notices`：摘要/能力范围明确说明“本查询展示配方映射及部署状态；如需查看 LRCP 默认/特殊设置关联的 EDC Plan 与 EDC Spec，请查询 `lrcp.detail`”

#### 5) `equipment.recipe.overview`（跨接口组合：按机台反查配方映射及部署状态）
- **Plan 编排（2 步，消费领域读模型）**：
  1. `equipment`：调用领域读取 `fetchEquipmentReadModel(token, ident)`（`EQ01/SvcGetObjectInfo`，与现有 `equipment.master` 共享，不从 `Equipment.fields` 中文标签反查属性）；不存在时短路返回 `total = 0`
  2. `resolution`（依赖 `equipment`）：调用 `fetchRecipeResolutions(token, Map.of("eqpIdent", equipment.ident()))`（`POST /utility/recipe/resolution/query`）
- **最终展示投影（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：设备标识、所属工厂、设备种类、设备类别、设备主数据部署状态、完整映射记录总数
  - `sections`：1 节「逻辑配方与机台配方映射及部署状态」（`lrcpIdent / rcpIdent / resolutionType / priority / peAreaIdent / state`，展示上限 50，空态提示“该机台未配置 Recipe Resolution 映射”）

---

### 3.4 模块 C：EDC & Formula 链路

> **关键源码核实（Formula 同视图批量查询与预算作用域，回应 C02 / A02）**：
> - `utility/.../FormulaService.searchList(...)` 强制执行 `param.setProductionDataFlag(true)`，仅查备份表，与 `EQ12/SvcGetObjectInfo(productionDataFlag=false)` 的当前建模视图不一致，**禁止使用 `/utility/edc/formula/query`**。
> - 经核查 `lrcp/.../FormulaSearchListService.java`（`@ServiceDefinition(classId = FORMULA, transactionIds = SEARCH_OBJECT_INFO, paramClass = FormulaSearchParams.class)`），直调 **`POST /api/EQ14/SvcSearchObjectInfo`** 原生支持：
>   1. `productionDataFlag=false` 查主表（与 `EQ12` 100% 同一数据视图）；
>   2. `idents` 批量 `IN` 查询（单次 HTTP 请求消除 N+1）；
>   3. 与 `edc.formula.detail` 相同的 `MPERM_OP_ID: Calculation_Formula_Search` 及服务内 `buildListWithPermissionQuery` 数据权限过滤。
> - **空 `idents` 强制短路**：当 EDC Plan 不引用任何公式（基于完整 `dataItemList` 提取的去重 `formulaIdent` 集合为空）时，**必须跳过 `EQ14/SvcSearchObjectInfo` 请求**，避免变成无条件全表搜索。
> - **执行预算与回退政策（回应 A02）**：
>   - 当前实际生效时限为：**Planner 调用上限 90s（仅覆盖 `mds-query-planner` 模型规划）**、**MDS 单次 HTTP 连接 4s / 读取 20s**；**业务组合尚无跨步骤总 deadline**。
>   - **首期默认禁用逐项回退**：`EQ14/SvcSearchObjectInfo` 异常直接沿用失败返回，绝不悄悄退化为 10 次逐项请求；未来若确需启用逐项回退，必须先按第 4.6 节在应用侧落地基于单调时钟的跨步骤共享 deadline 并完成验证。

#### 6) `edc.plan.detail`（单项）
- **MDS 接口**：`POST /api/EQ12/SvcGetObjectInfo`，Header `MPERM_OP_ID: EDC_Plan_Search`，入参 `{"ident": "<ident>", "productionDataFlag": false}`
- **结果模型（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：`ident`、`edcPlanId`、`edcType`、`collectionUseType`、`preEdcPlanIdent`、`fabIdent`、`departmentIdent`、`curSetupState`、`changedNoticeIdent`
  - `sections`：1 节「量测数据项（Data Items）」（上限 50，列：`seqNo / edcItemName / itemType / measureType / dataType / unit / formulaIdent / calcExpression / edcMode`）

#### 7) `edc.spec.detail`（单项）
- **MDS 接口**：`POST /api/EQ13/SvcGetObjectInfo`，Header `MPERM_OP_ID: EDC_Specifications_Search`，入参 `{"ident": "<ident>", "productionDataFlag": false}`
- **结果模型（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：`ident`、`edcSpecId`、`collectionUseType`、`ocapFlowId`、`curSetupState`、`changedNoticeIdent`
  - `sections`：1 节「规格上下限项（Spec Items）」（上限 50，列：`seqNo / edcItemName / chartId / targetValue / specLowerLimit / specUpperLimit / controlLowerLimit / controlUpperLimit / screenLowerLimit / screenUpperLimit`）

#### 8) `edc.formula.detail`（单项）
- **MDS 接口**：`POST /api/EQ14/SvcGetObjectInfo`，Header `MPERM_OP_ID: Calculation_Formula_Search`，入参 `{"ident": "<ident>", "productionDataFlag": false}`
- **结果模型（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：`ident`、`formulaId`、`inputType`、`outputType`、`expression`、`description`、`curSetupState`

#### 9) `edc.plan.formula.overview`（跨接口组合）
- **Plan 编排（2 步，严格分离领域计数与展示上限，回应 A01）**：
  1. `plan`：调用领域读取 `fetchEdcPlanReadModel(token, ident)`（`EQ12/SvcGetObjectInfo`，`productionDataFlag=false`），保留**完整未截断 `dataItemList`**；不存在时短路返回 `total = 0`
  2. `formulas`（依赖 `plan`）：先基于**完整 `dataItemList`** 提取全部去重非空 `formulaIdent` 并记录真实 `referencedFormulaCount`；**集合为空时严格跳过请求**；超过 `MAX_FORMULA_IDENTS = 50` 时截取前 50 项作为 `queriedIdents` 并精确记录 `skippedFormulaCount = referencedFormulaCount - queriedIdents.size()`；单次调用 `POST /api/EQ14/SvcSearchObjectInfo`（`MPERM_OP_ID: Calculation_Formula_Search`，入参 `{"idents": queriedIdents, "productionDataFlag": false}`），返回结果按 `queriedIdents` 精确过滤匹配
- **纯函数关联与最终展示投影（`displayMode = "detail"`, `total = 1`）**：
  - 关联与计数由纯函数在领域读模型上完成（产出完整量测项总数、真实引用不同公式总数、已查询数、已关联数、未返回/无权数、超限未查数）；**最后在投影阶段**再按 50 行截取展示子表
  - `fields`：EDC Plan 标识、EDC 类型、部署状态、量测项总数、引用不同公式数、已关联公式数（及未返回 / 超限未查计数）
  - `sections`：1 节「量测项与计算公式关联」（展示上限 50，列：`seqNo / edcItemName / unit / formulaIdent / inputType / outputType / expression / formulaState`）
  - `notices`：存在未返回/无权查看的公式时提示“部分引用的公式未找到或当前账号无权限查看，对应字段已留空”；`skippedFormulaCount > 0` 时明确提示未查询数量

---

### 3.5 模块 D：CN 变更单 + 通用影响面

#### 10) `cn.overview`（跨接口组合）
- **Plan 编排（2 步）**：
  1. `cn`：`POST /api/CN/SvcGetObjectInfo`，Header `MPERM_OP_ID: Change_Notice_Search`，入参 `{"ident": "<ident>", "productionDataFlag": false}`；不存在时短路返回 `total = 0`
  2. `contents`（依赖 `cn`）：`POST /api/CN/SvcGetCnContents`，Header `MPERM_OP_ID: Change_Notice_Search`，入参 `{"ident": "<ident>", "productionDataFlag": false}`
- **结果模型（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：`changeNoticeId`、`description`、`curSetupState`、`curWorkState`、`ownerIdent`、绑定对象总数（及已部署 / 未部署统计）
  - `sections`：1 节「变更单绑定对象清单」（上限 50，列：`className / objIdent / description / objState / objActiveState`，空态提示“该变更单暂未绑定对象”）

#### 11) `object.related`（泛化横向能力：引用与被引用影响面）
- **入参**：
  - `objectType`（必填枚举，首批受控白名单 10 类）
  - `ident`（必填；外层 `Catalog` 使用能容纳 3 段命名空间的通用标识正则 `^[A-Za-z0-9_-]{1,128}(\.[A-Za-z0-9_-]{1,128}){0,2}$`，进入适配层后再由各 `MdsObjectType` 执行专属校验与确定性规范化）
- **MDS 接口**：`POST /api/{classId}/SvcRelatedObject`，入参 `{"ident": "<normalizedIdent>"}`（`RelatedReportParam`），Header 显式传精确 `*_Report` 权限码（核实自 `mycim-mds` 的 `V23081814__update_mds_tx_data_dml.sql`）：

| `objectType` 枚举值 | `MDSClassEnum` | URL `{classId}` | 精确 `MPERM_OP_ID` | `ident` 专属解析规则 |
| --- | --- | --- | --- | --- |
| `product` | `PRODUCT` | `PR03` | `Product_Report` | 版本化 `ID.V` |
| `process` | `PROCESS` | `PC03` | `Process_Report` | 版本化 `ID.V` |
| `route` | `ROUTE` | `PC02` | `Route_Report` | 版本化 `ID.V` |
| `step` | `STEP` | `PC01` | `Step_Report` | 版本化 `ID.V` |
| `equipment` | `EQUIPMENT` | `EQ01` | `Equipment_Report` | 非版本化 `ID`（0 个点） |
| `lrcp` | `LOGICAL_RECIPE` | `EQ10` | `Logical_Recipe_Report` | **LRCP 专属规则**（见 3.3 规则表，不带命名空间） |
| `recipe` | `RECIPE` | `EQ11` | `Machine_Recipe_Report` | **Machine Recipe 专属命名空间规则**（见下方规则表，与 LRCP 彻底分离） |
| `edc_plan` | `EDC_PLAN` | `EQ12` | `EDC_Plan_Report` | 非版本化 `ID`（0 个点） |
| `edc_spec` | `EDC_SPECIFICATIONS` | `EQ13` | `EDC_Specifications_Report` | 非版本化 `ID`（0 个点） |
| `cn` | `CHANGE_NOTICE` | `CN` | `Change_Notice_Report` | 非版本化 `ID`（0 个点） |

> **Machine Recipe（`objectType="recipe"`）专属命名空间与版本规则表（回应 R02）**：
> - 源码核实 `mycim-mds/commons/.../VersionUtils.java:257-282`：`RECIPE` 数据库主键为 3 段 `{namespace}.{recipeId}.{version}`（默认命名空间 `Default`，默认版本 `0`）；且 `addSpecifyVersion` 将**含 1 个点的输入视为 `{namespace}.{recipeId}` 再补 `.0`**（若传入 `RCP_A.0` 会被拼成 `RCP_A.0.0` 查错目标！）。
> - 定义段正则 `SEG = [A-Za-z0-9_-]{1,128}`、`VER = [0-9]{1,12}`；Planner **严禁**猜测或补全 `Default.` / `.0`，由适配层按以下规则表确定性处理：
>
> | `mds.recipe-version-control` | 用户输入形式 | 适配层校验与动作 | 实际发往 `EQ11/SvcRelatedObject` 的 `ident` | 允许的响应 `ident` |
> | --- | --- | --- | --- | --- |
> | `false`（关版本） | 1 段 `RCP_A`（`^SEG$`） | 合法；确定性补默认命名空间与 `.0` | `Default.RCP_A.0` | **严格等于 `Default.RCP_A.0`** |
> | `false` | 2 段 `NS1.RCP_A`（`^SEG\.SEG$` 且第 2 段**非纯数字**） | 合法；确定性补 `.0` | `NS1.RCP_A.0` | **严格等于 `NS1.RCP_A.0`** |
> | `false` | 2 段 `RCP_A.0`（`^SEG\.VER$`，第 2 段为纯数字） | **明确拒绝（`QUERY_CLARIFY`）**，提示“Machine Recipe 带版本号时必须包含命名空间，例如 `Default.RCP_A.0`” | 不发请求 | — |
> | `false` | 3 段 `NS1.RCP_A.0`（`^SEG\.SEG\.0$`） | 合法；原样使用 | `NS1.RCP_A.0` | **严格等于 `NS1.RCP_A.0`** |
> | `false` | 3 段 `NS1.RCP_A.2`（`v != 0`） | **明确拒绝（`QUERY_CLARIFY`）**，提示未开启 Recipe 版本管控 | 不发请求 | — |
> | `true`（开版本） | 3 段 `NS1.RCP_A.V`（`^SEG\.SEG\.VER$`） | 合法；原样使用 | `NS1.RCP_A.V` | **严格等于 `NS1.RCP_A.V`** |
> | `true` | 2 段 `NS1.RCP_A`（第 2 段**非纯数字**） | 合法；确定性补默认版本 `.0` | `NS1.RCP_A.0` | **严格等于 `NS1.RCP_A.0`** |
> | `true` | 1 段 `RCP_A`（`^SEG$`） | 合法；确定性补默认命名空间与 `.0` | `Default.RCP_A.0` | **严格等于 `Default.RCP_A.0`** |
> | `true` | 2 段 `RCP_A.0` / `RCP_A.2`（第 2 段为纯数字） | **明确拒绝（`QUERY_CLARIFY`）**，提示补充命名空间（如 `Default.RCP_A.0`），彻底杜绝 `RCP_A.0 → RCP_A.0.0` | 不发请求 | — |
> | 任意配置 | 多于 2 个点（如 `A.B.C.0`）或空段（`..`） | **明确拒绝（`QUERY_CLARIFY`）** | 不发请求 | — |
>
> 注：若未来扩展 `recipe.detail`（调 `EQ11/SvcGetObjectInfo`，经 `RecipeConverter` 出站调用 `removeRecipeVersion(RECIPE, ident, deleteRecipeNamespace)`），同样按此规则表派生精确响应期望键，不复写模糊比较。

- **结果模型（`displayMode = "detail"`, `total = 1`）**：
  - `fields`：对象类型、对象标识（若适配层补全了默认命名空间或 `.0`，同时展示规范化查询标识）、以及 **4 个真实方向/视图计数**（`当前视图-被引用数`、`生产视图-被引用数`、`当前视图-依赖数`、`生产视图-依赖数`）
  - `sections`（2 节，各自上限 30 行并保留真实 `totalCount` 与截断说明）：
    1. 「被谁引用（InUsed 影响面）」（合并当前视图与生产视图，带 `scope` 列：`当前视图` / `生产视图`，列：`scope / targetClass / targetIdent / curSetupState / active / reserve / obsolete`）
    2. 「依赖对象（Using 上游依赖）」（结构同上）
  - `notices`：若 4 棵树均为空，明确提示“MDS 未返回该对象的关联引用记录（注：`RelatedReportService` 默认不校验对象是否存在，也可能表示标识不存在或无引用关系）”
- **已知业务边界**：`RelatedReportService` 与 `ProductRelatedReportService` 均按芯道需求 3980 排除了 `ACCESS_GROUP / USER_GROUP / MASK_LAYER / RETICLE_SET`，助手原样遵循该规则，不在摘要里做超出返回集的推断。

---

## 4. `mds-assistant` 框架适配、结果契约与护栏改动点

### 4.1 业务层三段单向数据流与统一展示协议（回应 A01 / A01-R1 / C04 / C06，彻底清理旧双轨）
不修改框架通用类 [AgentQueryResult](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/AgentQueryResult.java)（保持 `total >= rows.size()` 不变量不变）。按 `ub-mode` **Subtract Before You Add** 原则，不做旧协议兼容——**将既有 10 项与新增 11 项全部统一到同一套三段单向数据流与 2 种展示模式（`table` / `detail`）**：

```text
[1. 入站边界 & HTTP 适配]（按能力输入形态适用，不强造对象引用）
  - 单对象类查询：在入站边界一次解析为纯对象身份 ResolvedObjectRef (type / rawIdent / queryIdent / objectInfoResponseIdent)
    由具体操作适配方法（SvcGetObjectInfo vs SvcRelatedObject）绑定各自权限头与响应标识校验契约
  - 列表类查询（flow.latest / flow.versions / equipment.list）：使用各自已校验条件
  - 能力发现（assistant.capabilities）与知识问答（knowledge.qa）：沿用各自独立输入
    → 调 MDS HTTP → 解析外部 JSON 为完整未截断的类型化领域读模型（不含中文标签、不做展示截断）
       - 既有重构：FlowReadModel / CpoFlowReadModel / EquipmentReadModel / StepMaster
       - 本次新增：ProductReadModel / LogicalRecipeReadModel / EdcPlanReadModel / EdcSpecReadModel
                  FormulaReadModel / ChangeNoticeReadModel + Contents / RelatedReportReadModel / RecipeResolutionRow
  │
  ▼
[2. 固定业务计划 & 纯函数关联/计数]（BusinessQueryPlanExecutor 传递类型化读模型）
  - 单项入口：fetchXxxReadModel(...) → projectXxxDetail(...)
  - 组合入口：Plan 直接复用 fetchXxxReadModel(...)（flow.step.overview / cpo.operation.overview / product.process.overview 等全量统一）
  - 纯函数在完整领域列表上提取引用、执行去重计数、应用显式业务查询上限（如 MAX_FORMULA_IDENTS=50）并产出关联结果
  - 严禁从 Field.label、DetailSection.title 或页面行 Map 反解析任何业务字段
  │
  ▼
[3. 最终展示投影 & app.js]（全应用仅保留 table 与 detail 两种 displayMode；限额由各能力 projector 自行声明）
  - 扁平列表与引用表（flow.latest / flow.versions / flow.deployment / equipment.list / assistant.capabilities / knowledge.qa）：
      displayMode = "table"（保留各自真实字段与业务限额）
  - 所有详情、父子组合与影响面（含重构后的 flow.detail / step.master / equipment.master / cpo.flow.detail / flow.step.overview / cpo.operation.overview + 全部 11 项新能力）：
      统一 displayMode = "detail" + DetailOverview(ident, statusLabel, fields, sections, notices)
      各能力 projector 各自声明展示上限（如 object.related 每分区 30 行、其余详情子表通常 50 行），通用 renderer 不硬编码上限
      主数据 / 以主数据为父的组合：父对象存在时 total=1, rows=[DetailOverview]；确认不存在时 total=0, rows=[]
      关联报告：报告返回时 total=1, rows=[DetailOverview]，不据此认定目标实体存在；状态与提示由应用投影显式提供
```

```java
record DetailOverview(
    String ident,
    String statusLabel,               // 应用投影提供：已找到 / 报告已返回 / 存在性未核验；前端不按详情行存在推断实体存在
    List<Field> fields,               // 父对象核心属性及聚合计数（如操作总数、已关联数、4 方向引用数、部署状态计数）
    List<DetailSection> sections,     // 0~N 个子表分区（多子表、空子表均可独立承载）
    List<String> notices              // 显式提示（如默认流程未绑定、公式部分未查到、超上限截断）
) {}

record DetailSection(
    String title,                     // 分区标题，如 "流程操作与步骤总览" / "默认配方设置（Default Set）"
    int totalCount,                   // 子项真实总数（可大于 rows.size()）
    List<Column> columns,             // 稳定列定义 (label, key)
    List<Map<String, Object>> rows,   // 已按白名单投影并按所属能力声明上限截断的子行
    String emptyText,                 // 子项为 0 时的分区空态文案
    String truncationNote             // totalCount > rows.size() 时的显式截断提示，可为空
) {}
```

- **直接减法重构的 4 处旧代码包袱（不再保留兼容双轨）**：
  1. **移除前置展示截断**：移除旧 `flowDetail` 与 `cpoFlowDetail` 在 HTTP 解析层的 `.limit(50)`，改为完整 `FlowReadModel` / `CpoFlowReadModel` 读取、全量步骤关联后再在投影层统一截断展示（顺带修复旧 `flow.step.overview` / `cpo.operation.overview` 超过 50 个操作丢失后续步骤关联的缺陷）。
  2. **移除展示耦合的旧 `Equipment` 读取**：`equipment.master` 改为 `fetchEquipmentReadModel`（经统一 `getObjectInfo(ResolvedObjectRef, token)`，同步修复查不存在设备误报 `MDS_QUERY_FAILED`），再投影为 `DetailOverview`。
  3. **清理 [app.js](../samples/mds-assistant/src/main/resources/static/app.js) 历史特例分支**：删除 `MATRIX_CAPABILITIES`、`matrixFactItems`、`hasStepMetadata`、`CPO_OPERATION_COLUMNS`、`FLOW_OPERATION_COLUMNS`、`appendDetailOperations` 与 `detailOverviewFields` 中的 `stepName` / 流程猜字段分支；前端只保留一套通用 `appendTable` + `appendDetailResult(fields + sections + notices)`。
  4. **修复 `app.js` 数值 `0` / `false` 显示缺陷**：将 `formatCellValue` 与 `appendDetailResult` 改为仅在 `value === null || value === undefined || value === ""` 时回落 `fallback`，正确显示 `0` 与 `false`；侧边栏 `factItems` 统一按 `table` / `detail` 生成事实项，不再硬编码流程文案。

### 4.2 `MdsBusinessQuery.resolveIdent` 护栏与完整 token 追问继承升级（必改，回应 R02）
当前 [MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 存在两处局限：一是仅面向单参数 `ident`；二是 `VERSIONED_IDENT_PATTERN` 直接在原文子串上做正则匹配，面对带命名空间的 3 段标识（如 `Default.RCP_A.0`）会误把子串 `RCP_A.0` 截出来作为完整标识！
- **升级方案**：
  1. **完整 token 切分优先**：所有多标识计数、当前问题存在性检查（`containsVersionedIdent`）和上一轮追问继承（`previousIdent`），统一先按完整标识 token 正则 `IDENT = [A-Za-z0-9_.-]+` 切出完整 token，再判断**完整 token 整体**是否属于版本化标识（2 段 `^SEG\.VER$` 或 3 段带命名空间 `^SEG\.SEG\.VER$`）。
     - 效果：`Default.RCP_A.0` 始终作为完整 token 被识别、授权和继承，绝不会把子串 `RCP_A.0` 当作完整标识！
  2. `ident` 参数继续强制走 `identAuthorized(...)`（必须在当前用户原话作为完整 token 出现，或满足“上一轮问题恰好含唯一版本化/命名空间版本化完整 token”的严格继承规则），杜绝模型编造对象 ID 或截断命名空间。
  3. `objectType` 属于受控枚举参数（由 [BusinessQueryCatalog.Parameter](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java) 白名单正则 `^(product|process|route|step|equipment|lrcp|recipe|edc_plan|edc_spec|cn)$` 强校验），不要求用户原话出现英文枚举值。
  4. 进入 `object.related` / `lrcp.*` 适配层后，按 `MdsObjectType` + `mds.recipe-version-control` 执行专属校验与确定性规范化；不把非版本化标识误判为版本化继承来源。

### 4.3 `MdsQueries` 对象身份与操作契约分离及“对象不存在”识别契约（回应 C05 / 15.3 / A03）
遵循“对象身份归对象解析，操作权限与响应期望归操作适配”原则，在 `samples/mds-assistant` 内将**纯对象身份**与**操作契约**清晰分离（不引入额外通用操作引擎，不侵入框架）：

1. **对象元数据（`MdsObjectType`）按操作分别持有权限码**：
   - 每个枚举项声明 `classId`（如 `"EQ10"`）、`mdsClassName`（如 `"Logical Recipe"`）、`searchPermOpId`（如 `"Logical_Recipe_Search"`，供 `SvcGetObjectInfo` / `SvcSearchObjectInfo`）、`reportPermOpId`（如 `"Logical_Recipe_Report"`，供 `SvcRelatedObject`），杜绝用单一 `permOpId` 混指两种交易。
2. **纯对象身份（`ResolvedObjectRef`）不含操作专属权限**：
   - 在应用入站边界按 `(MdsObjectType, rawIdent, mds.recipe-version-control)` 一次性解析为不可变记录 `ResolvedObjectRef(type, rawIdent, queryIdent, objectInfoResponseIdent)`：
     - `queryIdent`：规范化后的查库标识（如关版本 LRCP 的 `LRCP_A.0`、Recipe 的 `Default.RCP_A.0`、普通对象的原样标识）；
     - `objectInfoResponseIdent`：由同一对象规则在解析时直接派生（仅关版本 `LOGICAL_RECIPE` 为剥离 `.0` 后的基名 `LRCP_A`，其余均等于 `queryIdent`），下游操作适配不再重新解析 `rawIdent` 字符串。
3. **操作适配方法各自绑定权限头与精确响应校验（[MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java)）**：
   - **`getObjectInfo(ResolvedObjectRef ref, String token)`（`POST /api/{classId}/SvcGetObjectInfo`）**：
     - 强制非空校验并使用 `ref.type().searchPermOpId()` 作为 `MPERM_OP_ID`（编程期杜绝回落 `"admin"`）；
     - 请求体发送 `{"ident": ref.queryIdent(), "productionDataFlag": false}`；
     - 响应标识仅接受精确相等 `ref.objectInfoResponseIdent().equals(returned)`（例如关版本 LRCP 仅接受 `LRCP_A`，若返回 `LRCP_A.0` 或其他标识一律拒绝）。
   - **`relatedObject(ResolvedObjectRef ref, String token)`（`POST /api/{classId}/SvcRelatedObject`）**：
     - 强制非空校验并使用 `ref.type().reportPermOpId()` 作为 `MPERM_OP_ID`；
     - 请求体发送 `{"ident": ref.queryIdent()}`；
     - 响应标识仅接受精确相等 `ref.queryIdent().equals(returned)`（`RelatedReportService` 原样回显入参，例如关版本 LRCP 仅接受 `LRCP_A.0`，若返回 `LRCP_A` 一律拒绝）。
4. **对象不存在识别契约（仅限 `getObjectInfo` 通道，针对 `BaseClassQueryService`）**：
   - 源码核实 `BaseClassQueryService.doParamValidate` 在对象不存在时抛出 `MDSValidationException("<className> [<ident>] does not exist")`（`MDSClassEnum.toString()` 返回 `className`），经 `RestEndpoint` 转为 `code = 400` 且**无独立 `errorCode`**。
   - 仅当 `code == 400` 且返回体 `message` 精确匹配 `ref.type().mdsClassName() + " [" + ref.queryIdent() + "] does not exist"` 时，返回 `Optional.empty()`（最终转为 `total = 0` 空结果）；**其余所有 `code == 400`** 一律保持抛出失败异常，绝不把所有 400 宽泛吞成“不存在”。
   - **实机验证前提**：若生产环境 MDS 启用了国际化非英文文案导致上述消息格式不一致，实施验收时须以实机返回体为准调整判据；若确实无稳定判据，则统一按“未找到或校验失败”明确提示，不误报为空。
5. **权限映射**：HTTP 401/403 与 MDS 业务 `code == 401/403` 统一映射为 `QueryDenied`（对外返回 `BUSINESS_PERMISSION_DENIED`）。

### 4.4 `MdsCapabilityCatalog` 元数据收口与代码粒度约束（Phase 1 同步实施，回应 15.3）
在 `samples/mds-assistant` 内部引入轻量包级记录（`MdsCapabilitySpec`），作为**唯一能力定义来源**持有原生 `Capability` 与应用附加元数据（分类：`单项查询` / `跨接口组合` / `横向通用`，以及摘要文案生成器），由同一集合同时装配框架 `BusinessQueryCatalog` 与应用查询索引；`plannerDescription()` / `descriptions()` 继续复用框架已有派生入口，不向 `agent-platform-core` 添加 MDS 类别或回复模板。逻辑分层不等于机械拆类：允许 `MdsQueries` 保留查询入口与装配职责，优先以局部辅助方法与少量包内 record 分隔 I/O、纯函数关联与最终投影。

### 4.5 Planner Prompt 与上下文预算评估
- 目录从 10 项扩到 21 项，预计新增约 **900 ~ 1,200 tokens**；在默认 `MDS_PLANNER_CONTEXT_WINDOW = 8192`（扣除 96 输出 + 512 安全余量）下仍有充裕空间。
- 在 [MdsAssistant.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) 补充易混淆边界的路由示例（few-shot）及明确约束（**不得擅自给 LRCP 补 `.0`，不得擅自给 Machine Recipe 补或删 `Default.` 命名空间**）：
  - 对象主数据查询（如 `edc.plan.detail`） vs 设计规范文档问答（`knowledge.qa`）
  - 对象详情（如 `lrcp.detail`） vs 被谁引用 / 影响面（`object.related`）
  - CN 变更单内容（`cn.overview`） vs 流程详情（`flow.detail`）
- **后续演进阈值**：能力总数超过 **25~30 项**后再演进为“两阶段路由（Domain 粗分类 → 域内精排）”。

### 4.6 执行预算与超时作用域边界（回应 A02）
- **现有真实作用域（不可混淆）**：
  1. **Planner 执行预算**：[MdsAssistant.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) 配置在 `mds-query-planner` 上的 `AgentExecutionPolicy`（90s），**仅覆盖 Planner 模型推理**；提案返回后即脱离该策略作用域。
  2. **MDS 单次 HTTP 时限**：`RestClient` 配置为连接 4s / 读取 20s，仅约束单次 HTTP 请求。
  3. **业务组合总时限**：当前 `BusinessQueryPlanExecutor` 与 `MdsBusinessQuery` **尚无跨步骤组合总 deadline**。
- **首期政策**：保留 `EQ14/SvcSearchObjectInfo` 单次批量方案，**默认禁用未受总预算保护的逐项回退**；批量接口异常直接按失败返回。
- **未来启用总期限 / 回退时的应用侧前置契约**：如后续确需启用逐项回退或承诺业务组合总时限，必须在 `samples/mds-assistant` 执行所选业务能力前创建一次基于单调时钟（`System.nanoTime()`）的请求级 deadline，贯通整次组合的全部下游步骤与响应等待（每次调用连接与读超时均不得超出剩余额度、剩余不足不发新请求，不在每步重置 deadline）；该策略归属业务应用，本轮不写入 `agent-platform-core` / `agent-platform-spring-ai`。

---

## 5. 分阶段落地与验收计划（先减法重构，再增量扩展）

- **Phase 1（先定对象/操作契约并纵向打通旧链重构，再落 CN + 影响面）**：
  1. **对象与操作契约（A03）+ 单一能力源**：落地 `MdsObjectType`（分离 `searchPermOpId` / `reportPermOpId`）、`ResolvedObjectRef`、`mds.recipe-version-control` 与 `MdsCapabilitySpec`；
  2. **纵向重构 Flow / CPO 完整链路（直接替换旧路径，不新旧并行）**：HTTP 完整读取（移除前置 `.limit(50)`）→ 类型化领域读模型 → 纯函数关联 → `DetailOverview / DetailSection` → 通用 `app.js` 渲染（删除 `MATRIX_CAPABILITIES / appendDetailOperations / stepName` 特例并修复数值 `0 / false`），同步迁移 `equipment.master / step.master` 并按新协议更新 Java 与 JS 测试；
  3. **接入首组新能力**：`MdsBusinessQuery` 多参数与完整 token 追问护栏 + `MdsQueries` `getObjectInfo / relatedObject`（含窄匹配不存在判据）+ `cn.overview` + `object.related`。
- **Phase 2（产品与配方主链）**：`product.master`、`product.process.overview`、`lrcp.detail`、`lrcp.equipment.overview`、`equipment.recipe.overview`。
- **Phase 3（EDC 质量监控链）**：`edc.plan.detail`、`edc.spec.detail`、`edc.formula.detail`、`edc.plan.formula.overview`。

### 每阶段验收四件套
1. **`MdsQueriesTest`**：MockWebServer 核验：
   - 精确路径、精确 `MPERM_OP_ID` Header、请求 JSON（含 `productionDataFlag=false`）；
   - **对象不存在（精确 400 模板 → `total=0`） vs 普通 400 业务校验失败（抛异常） vs 403 无权限（`QueryDenied`）** 三者严格区分（含重构后的 `equipment.master`）；
   - **组合查询中间步骤 403** 整单 fail-closed 抛 `QueryDenied`；
   - **对象身份与操作契约分离（回应 A03）**：同一关版本 LRCP 的 `ResolvedObjectRef` 分别用于 `getObjectInfo` 与 `relatedObject` 时，断言请求均发 `LRCP_A.0`、Header 分别为 `Logical_Recipe_Search` 与 `Logical_Recipe_Report`，合法响应分别**仅接受** `LRCP_A` 与 `LRCP_A.0`（将两者的响应标识对调必须拒绝，禁止放宽为两个值都接受）；开版本下验证两种操作均严格校验完整版本；并覆盖 `Product` 的 `Product_Search` / `Product_Report` 权限差异；
   - **LRCP 版本双态全矩阵**：开启下 `LRCP_A → LRCP_A.0`、`LRCP_A.2 → LRCP_A.2`；关闭下 `LRCP_A → LRCP_A`、`LRCP_A.0 → LRCP_A`、显式非零 `LRCP_A.1` 拒绝；以及版本不一致与基名不一致拒绝；
   - **Machine Recipe 命名空间全矩阵**：默认/非默认命名空间（`Default.RCP_A.0`、`NS1.RCP_A.2`）、缺版本（`NS1.RCP_A`）、裸 ID（`RCP_A`）、版本双态、禁止 `RCP_A.0` 误走 2 段、拒绝多余分隔段（`A.B.C.0`）；
   - **Recipe Resolution 三种状态**（`DEPLOYED / WAIT_FOR_DEPLOY / FAILED_TO_DEPLOY`）如实展示且不包含伪造默认 EDC 列；
   - **流程与 CPO 完整领域读取（回应 A01-R1）**：使用含 51 个操作且第 51 个带独立 `stepId` 的流程响应夹具，验证 `flow.step.overview`、`cpo.operation.overview` 与 `product.process.overview` 均在完整 51 个操作上提取步骤引用、关联与计数，按 10 / 50 / 51 的展示上限投影时仅改变展示行数和截断提示；同时验证 Product 缺默认流程或流程无步骤时跳过对应下游请求；
   - **EDC Formula 同视图批量查询（含 A01 / A02 验收）**：空 `idents` 严格跳过请求、“当前公式已修改未部署”和“公式仅存在于主表”、部分公式缺失留空、超 50 条截断提示；**用含超过 50 条量测项的原始 Plan 夹具验证改变页面标题/列顺序/展示上限时，领域引用集合、真实量测项总数与去重公式总数保持不变，实际公式请求仍受 50 项上限约束并准确报告未查数量**；**验证批量接口异常时直接失败返回，不会悄悄退化为逐项请求**（未来若启用应用总 deadline，则补充可控时钟与可控阻塞端点用例验证跨步骤共享剩余额度与超时终态）；
   - **父存在但子项为空**：产品无默认流程、LRCP 无 Resolution、CN 无绑定对象、4 方向引用计数不同。
2. **`MdsBusinessQueryTest`**：核验 `objectType` 白名单拦截、非法 `ident` 编造拦截、**包含命名空间的 3 段标识（如 `Default.RCP_A.0`）追问完整继承且不截取 `RCP_A.0` 子串**、以及能力发现清单统计（总数 21 项）。
3. **`app.test.js`**：`node --test samples/mds-assistant/src/test/js/app.test.js` 断言多子表分区、空子表文案、超过 50 条截断提示、父摘要与 `notices`、以及 **数值 `0`（`targetValue=0` / `priority=0`）与布尔 `false` 的正确显示**。
4. **实机联调与路由准确率回归（Ollama + MaxKey + 真实 MDS）**：
   - 核实部署环境 `RECIPE_VERSION_CONTROL` 配置、`MDSUT_RECIPE.LRCP_IDENT` 实际值形态、`BaseClassQueryService` 不存在时的真实 `message`（是否国际化）以及 `EQ14/SvcSearchObjectInfo` 批量 `idents` 真实返回；
   - **非 supervisor 账号权限联调（回应 S01）**：针对 `product.process.overview` 覆盖 ① 仅具 `Product_Search + Flow_Modelling`、缺 `U_Flow_Query` 时流程步 403 整单拒；② 仅具 `Product_Search + U_Flow_Query`、缺 `Flow_Modelling` 且流程确有待查步骤时步骤步 403 整单拒；③ 三权齐全且对象数据权限满足时正常返回；④ 产品无默认流程跳过下游时不因缺下游权限误拒；
   - 使用 30~40 条真实工程师自然语言问句（含易混淆正反例、带命名空间 Recipe 与知识库边界题）验证 `qwen3:1.7b` / `qwen3:4b` 路由命中率。

---

## 6. 开放问题收敛建议（待终审确认）

| 开放问题 | 建议结论 | 落地约束 |
| --- | --- | --- |
| 1. 组合查询下游部分接口 403 | **采纳选项 A（fail-closed）** | 任一步骤 403 整单抛 `QueryDenied` → `BUSINESS_PERMISSION_DENIED`，补齐中间步骤 403 单测 |
| 2. `edc.plan.formula.overview` 公式拉取方式 | **采纳直调 `POST /api/EQ14/SvcSearchObjectInfo`** | 统一 `productionDataFlag=false` 主表视图 + `idents` 批量查询（上限 50，空列表跳过请求，遵循单次 HTTP 4s/20s 时限）+ `Calculation_Formula_Search`；禁用 `/utility/edc/formula/query`；**首期默认禁用逐项回退**，异常沿用失败返回（需先在应用侧实现跨步骤共享 deadline 后方可启用回退） |
| 3. `recipe.resolution.query` 是否独立暴露 | **首批不独立暴露** | 由两个组合能力覆盖双向查询，目录严格控制在 21 项 |
| 4. `object.related` 首批白名单 | **首批保留原 10 类** | `lrcp` 与 `recipe` 各自采用独立确定性规则表（第 3.3 / 3.5 节），后续按需再扩 `material` / `bom` / `reticle` |
| 5. `MdsCapabilityCatalog` 元数据收口 | **Phase 1 同步实施** | 严格限定在 `samples/mds-assistant` 内部（`MdsCapabilitySpec`），不改动框架公共接口 |

---

## 7. Codex 初审意见（2026-12-02，历史留存）

> **初审结论**：建议修订后再进入实施，发现 2 项 P1、4 项 P2 问题。
>
> **核查范围与限制**：已只读核对本仓助手实现及外部本地仓 `D:\work\fa\code\mes\xindao\mycim-mds` 源码；未修改业务代码，未运行测试，未进行真实 MDS / Ollama / MaxKey 联调。接口行为依据本地源码，部署环境配置和实际版本仍需在实施验收时确认。
>
> **源码路径约定**：下文 `mycim-mds/` 均相对上述外部仓库根目录；本仓文件使用相对链接。P1 表示会阻断能力正常工作或造成数据视图不一致，P2 表示应在实施前补齐的业务语义、展示或错误处理契约。

### 7.1 C01 [P1] LRCP 版本规则与后端实际返回冲突

- **对应设计**：第 3.3 节 `lrcp.detail`、第 3.5 节 `object.related` 的 LRCP 标识规则、第 4.3 节统一标识相等校验。
- **源码依据**：`mycim-mds/commons/src/main/java/com/fa/cim/mds/foundation/commons/utils/VersionUtils.java` 的 `RECIPE_VERSION_CLASSES` 同时包含 `RECIPE` 和 `LOGICAL_RECIPE`；`isSupportVersionControl(...)` 对两类对象均受 `RECIPE_VERSION_CONTROL` 控制。`mycim-mds/lrcp/src/main/java/com/fa/cim/mds/foundation/lrcp/support/converter/LogicalRecipeConverter.java` 的 `entityToDto / bkEntityToDto` 使用 `VersionUtils.removeRecipeVersion(...)` 生成响应 `ident`。
- **影响**：关闭版本管控时，请求 `LRCP_A.0` 可能得到 `LRCP_A`，严格相等校验会误拒绝合法响应；用户提供 `LRCP_A` 又无法通过设计中的必填版本号规则。
- **建议修订与验收**：明确两种配置下的合法输入、规范化方式和标识一致性比较规则，避免要求 Planner 擅自补版本。分别覆盖版本管控开启 / 关闭、带版本 / 不带版本输入，以及真正标识不一致的拒绝用例。

### 7.2 C02 [P1] Formula 批量接口与逐项接口的数据视图不一致

- **对应设计**：第 3.4 节 `edc.plan.formula.overview`、第 6 节开放问题 2。
- **源码依据**：`mycim-mds/utility/src/main/java/com/fa/cim/mds/foundation/utility/struct/params/edc/FormulaSearchParam.java` 已提供 `Set<String> idents`，批量参数能力已确认；但 `mycim-mds/utility/src/main/java/com/fa/cim/mds/foundation/utility/service/edc/FormulaService.java` 的 `searchList(...)` 会强制执行 `param.setProductionDataFlag(true)`，再调用 `SEARCH_OBJECT_INFO`。
- **影响**：原设计中 Plan 与逐项 Formula 查询使用 `productionDataFlag=false`。直接换用 Utility 批量接口，会将当前编辑视图的计划关联到生产备份视图的公式，可能拿到旧表达式或遗漏未部署公式；请求显式传 `false` 也会被服务端覆盖。
- **建议修订与验收**：先明确组合查询统一的数据视图。本阶段保留同一视图的逐项查询、去重与 10 个公式上限；批量方案需证明视图和权限语义一致后才能替换。增加“当前公式已修改但未部署”和“公式仅存在于当前视图”的用例，并为逐项方案补充整次查询耗时预算及超时行为。

### 7.3 C03 [P2] Recipe Resolution 记录不能直接承诺为“可执行机台”

- **对应设计**：第 3.3 节 `lrcp.equipment.overview` 与 `equipment.recipe.overview` 的业务描述。
- **源码依据**：`mycim-mds/utility/src/main/java/com/fa/cim/mds/foundation/utility/service/recipe/ResolutionQueryService.java` 的 `doQuery(...)` 同时查询 `STATE_DEPLOYED / STATE_WAIT_FOR_DEPLOY / STATE_FAILED_TO_DEPLOY`，没有仅返回已部署可执行记录。
- **影响**：若将返回集直接描述成“可执行”，待部署或部署失败记录也会被纳入，可能误导生产排查；单纯返回 `state` 字段不足以支撑摘要中的可执行结论。
- **建议修订与验收**：首批能力描述改为“配方映射及部署状态”。若坚持支持“可执行”判断，应另行定义部署状态及其他必要执行条件，未验证条件时不作可执行承诺。测试至少包含三种部署状态，并检查路由说明、摘要和页面文案保持一致。

### 7.4 C04 [P2] 前端改动清单不足以展示新增嵌套详情

- **对应设计**：第 3.3 节 LRCP 详情、第 3.4 节 EDC 详情、第 4.5 节前端范围。
- **源码依据**：[app.js](../samples/mds-assistant/src/main/resources/static/app.js) 的 `appendResultBody(...)` 在 `displayMode=detail` 时直接走 `appendDetailResult(...)`，不使用 `TABLE_SPECS`。现有详情渲染支持概览 `fields` 和专用 `operations` 列表，尚不支持本次新增的多组子表。
- **影响**：仅修改 `CAPABILITY_TITLES / MATRIX_CAPABILITIES / TABLE_SPECS`，无法展示 `defaultSetList / specialSetList / dataItemList / specItemList`；直接返回 DTO 风格的主体字段也需要明确映射到现有 `fields` 或新渲染结构。
- **建议修订与验收**：补充各详情主体及分区列表的稳定投影契约、对应渲染入口、真实子项总数与截断提示。JS 测试应断言实际列值和分区存在，覆盖多列表、空列表、超过 50 条，以及数值 `0` 的正确显示。

### 7.5 C05 [P2] “对象不存在返回空结果”缺少错误识别契约

- **对应设计**：第 3.2 节“产品不存在时返回 `total=0`”、第 4.3 节通用对象适配方法。
- **源码依据**：`ProductQueryService` 继承 `mycim-mds/commons/src/main/java/com/fa/cim/mds/foundation/commons/service/BaseClassQueryService.java`；其 `doParamValidate(...)` 在对象不存在时抛出 `MDSValidationException`，经 `RestEndpoint` 映射为业务 `code=400`。本仓 [MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 的 `query(...)` 对非零且非 401/403 的业务码统一抛出异常。
- **影响**：按现有适配器实现，查不到产品会表现为查询失败，不能自然满足设计承诺；将所有 400 一律映射成空结果，又会隐藏参数错误及其他校验失败。
- **建议修订与验收**：确认后端是否存在稳定的错误分类或其他可靠的对象不存在判据，再明确空结果映射；若缺少可靠判据，应修订对外行为承诺。分别覆盖对象不存在、普通业务校验失败和无权限，保证三者不会混淆。

### 7.6 C06 [P2] 父对象摘要、方向计数及截断提示缺少结果承载契约

- **对应设计**：第 3.2 节产品无默认流程时保留摘要、第 3.3 节 Resolution 为空时保留 LRCP 摘要、第 3.4 节公式截断提示、第 3.5 节四个方向 / 视图的总数。
- **源码依据**：[AgentQueryResult.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/AgentQueryResult.java) 当前只有 `total / rows / source / capability / displayMode`，并校验 `total >= rows.size()`。[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 的 `answer(...)` 在 `total=0` 时返回统一无匹配文案；前端矩阵以行集渲染。
- **影响**：子项总数为 0 时，直接塞入一条父摘要行会违反真实总数或响应不变量；保持空行集又没有既定字段承载父摘要。方向计数、公式未查原因和截断提示也没有明确约定，容易在适配层生成后被页面丢弃。
- **建议修订与验收**：先定义业务结果模型，明确主体摘要、子项计数、行集和提示分别如何传输与展示，再决定是否需要扩展通用响应协议。不得用虚构子项充数。覆盖“父存在但子项为空”“有引用但公式未找到”“公式超限未查”“四个方向计数不同”及页面空态文案。

### 7.7 对第 6 节开放问题的初审建议（待确认）

| 开放问题 | Codex 建议 | 前置条件 / 说明 |
| --- | --- | --- |
| 1. 下游部分接口 403 | 采用选项 A，整次组合查询拒绝 | 将 `BUSINESS_PERMISSION_DENIED` 写成确定契约，并覆盖中间步骤拒绝的测试 |
| 2. Formula 拉取方式 | 首批使用相同视图的逐项查询 | 去重、上限 10 个，并补整次耗时预算；Utility 批量查询受 C02 的生产视图限制，不能直接替换 |
| 3. 是否独立暴露 `recipe.resolution.query` | 首批不独立暴露 | 两个组合能力覆盖主要场景，目录维持 21 项；仍需真实模型路由验收 |
| 4. `object.related` 白名单 | 首批保留原 10 类 | 先验证标识、精确权限与拍平结果；LRCP 的版本规则按 C01 修订后再验收 |
| 5. 能力元数据收口时机 | 在 Phase 1 同步完成 | 范围限定于能力注册、分类与摘要生成，避免扩展到无关框架重构 |

---

## 8. Gemini 一轮复核记录（2026-12-02，历史留存）

> **复核方式**：对 C01～C06 涉及的源码逐行独立核验，全部采纳并形成 v2 修订稿；其中 C01 在 Codex 二轮复审中暴露出 R01/R02 缺口，已在第 10 节完成二次修订。

| 编号 | 级别 | 一轮判定 | 源码核实与主要修订 |
| --- | --- | --- | --- |
| **C01** | P1 | 采纳（v2 未完全闭环，见第 9/10 节） | 核实 `VersionUtils` 与 `LogicalRecipeConverter` 版本双态行为 |
| **C02** | P1 | 采纳并升级 | 核实 `FormulaService` 强制备份表视图；确认底层 `FormulaSearchListService`（`EQ14/SvcSearchObjectInfo`）支持主表 `idents` 批量查询与权限过滤 |
| **C03** | P2 | 采纳 | 核实 `ResolutionQueryService` 三态查询，更正为“配方映射及部署状态” |
| **C04** | P2 | 采纳并补发现 | 定义 `DetailOverview / DetailSection` 多子表渲染，捕获 `app.js` 数值 `0` / `false` falsy 显示缺陷 |
| **C05** | P2 | 采纳 | 核实 `BaseClassQueryService` 无独立 `errorCode`，定义严格窄匹配模板 |
| **C06** | P2 | 采纳 | 零改动 `agent-platform-core`，通过 `displayMode="detail"` + `DetailOverview` 承载父摘要、方向计数与截断提示 |

---

## 9. Codex 复审意见（2026-12-02，针对修订稿 v2，历史留存）

> **复审结论**：暂未通过实施前终审。C02～C06 的主要设计缺口已补齐，C01 的版本与标识契约仍有两项 P1 冲突；另发现一项 P2 字段来源缺口。

### 9.1 上轮意见的复审状态

| 初审项 | 本轮判断 | 说明 |
| --- | --- | --- |
| C01：LRCP / Recipe 版本与标识 | **未闭环** | 宽口径输入与单向等价比较仍矛盾；Machine Recipe 命名空间也不能套用 LRCP 正则，见 R01、R02 |
| C02：Formula 数据视图 | **设计修订认可，待实现验收** | 已核实 `FormulaSearchListService.searchData(...)` 支持主表 `idents` 批量查询，并经 `buildListWithPermissionQuery` 过滤权限；空 `idents` 时跳过请求的约束应保留，以免变成无标识范围的查询 |
| C03：Resolution 可执行语义 | **设计修订认可，待实现验收** | 改为“配方映射及部署状态”，与三种状态返回集相符 |
| C04：嵌套详情展示 | **设计修订认可，待实现验收** | `DetailOverview / DetailSection` 及分区渲染、零值与布尔值显示已纳入范围 |
| C05：不存在与其他错误区分 | **设计修订认可，待实机确认** | 仅在指定查询通道窄匹配错误模板，普通 400 继续报错；本地枚举 `MDSClassEnum.toString()` 返回 `className`，与建议模板一致 |
| C06：父摘要与空子项 | **设计修订认可，待实现验收** | 父对象以顶层 `total=1` 承载，子项使用分区 `totalCount`，符合现有响应不变量；影响面查询不证明对象存在的提示应保留 |

### 9.2 R01 [P1] LRCP 宽口径输入与单向相等规则仍互相冲突
- 反例 1：版本管控开启、用户输入 `LRCP_A`，后端 `addVersion` 查 `LRCP_A.0` 并返回 `LRCP_A.0`，被 v2 单向比较式误拒。
- 反例 2：版本管控关闭时，`removeVersion` 对非零版本也会剥离为基名，v2 正则允许任意 `ID.V` 却未定义显式非零版本的处理。

### 9.3 R02 [P1] Machine Recipe 带命名空间，不能与 LRCP 共用正则
- `VersionUtils` 中 `RECIPE` 为 3 段式 `{namespace}.{recipeId}.{version}`（默认 `Default`），1 个点输入（如 `RCP_A.0`）会被 `addSpecifyVersion` 误当作命名空间再补 `.0` 变成 `RCP_A.0.0`。
- 追问继承与标识授权不能把 `Default.RCP_A.0` 中的 `RCP_A.0` 子串截出来当作完整标识。

### 9.4 R03 [P2] Resolution 子表的默认 EDC 字段仍缺少关联来源
- `RecipeResolutionDTO` 不含 `defaultEdcPlan / defaultEdcSpec`，强行复用首条 `LogicalRecipeDefaultSetDTO` 会导致多 Recipe 错配。

---

## 10. Gemini 二轮复核结论与 R01～R03 闭环修订（2026-12-02）

> **复核方式**：对 R01～R03 涉及的 `VersionUtils.java:249-353`、`RecipeConverter.java` 与本仓 [MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 逐行复核，**3 项全部采纳**并已同步修订第 3～6 节形成 v3 修订稿。

| 编号 | 级别 | 复核判定 | 独立源码核实与解决契约 | 修订落点 |
| --- | --- | --- | --- | --- |
| **R01** | P1 | **完全采纳** | 确认两个反例完全成立。引入显式配置 `mds.recipe-version-control`（默认 `false`），按配置 × 输入形态给出穷举规则表：开版本下 `LRCP_A` 由适配层确定性补 `.0` → 校验响应严格等于 `LRCP_A.0`；关版本下 `LRCP_A` / `LRCP_A.0` 查 `LRCP_A.0` → 校验 `SvcGetObjectInfo` 严格等于 `LRCP_A`（`SvcRelatedObject` 严格等于发出的 `LRCP_A.0`）；关版本下显式非零版本 `LRCP_A.1` 一律 `QUERY_CLARIFY` 拒绝 | 第 3.3 / 4.3 / 5 节 |
| **R02** | P1 | **完全采纳** | 确认 `VersionUtils.addSpecifyVersion` 对 `RECIPE` 的 1 点拼接陷阱与 `MdsBusinessQuery.VERSIONED_IDENT_PATTERN` 子串截取缺陷。将 `recipe` 与 `lrcp` 正则彻底分离，建立 1/2/3 段专属规则表（2 段且第 2 段为纯数字如 `RCP_A.0` 一律拒绝并要求补命名空间；默认 `Default.` 与 `.0` 仅由适配层确定性补齐）；同时将 `MdsBusinessQuery` 改为先按完整 token 切分再判定版本化/命名空间版本化，彻底保留完整命名空间 | 第 3.5 / 4.2 / 4.5 / 5 节 |
| **R03** | P2 | **完全采纳** | 确认 `RecipeResolutionDTO` 无默认 EDC 字段且按多 Recipe 关联易引入错配。首批从 `lrcp.equipment.overview` 子表移除 `defaultEdcPlan / defaultEdcSpec` 两列，仅投影 `RecipeResolutionDTO` 真实 7 列，并明确指引需看默认/特殊 EDC 设置时查询 `lrcp.detail` | 第 3.3 / 5 节 |
| **补充** | — | **同步吸收** | 在第 3.4 / 5 / 6 节显式保留“空 `idents` 跳过 `EQ14/SvcSearchObjectInfo` 请求”与单次批量 HTTP 同样遵循 20s 读超时与上限约束；修正第 6 节标题为待终审确认 | 第 3.4 / 5 / 6 节 |

### 待实机联调最终确认的 4 项环境边界（源码无法静态证明）
1. 部署环境 `MDSENV` 中 `RECIPE_VERSION_CONTROL` 的真实开关值（用于配置 `MDS_RECIPE_VERSION_CONTROL`），以及 `MDSUT_RECIPE.LRCP_IDENT` 的实际存储形态；
2. `BaseClassQueryService` 对象不存在时的真实返回 `message` 是否经过中文/多语言国际化改写；
3. `POST /api/EQ14/SvcSearchObjectInfo` 在实机环境下传入 `{"idents": [...], "productionDataFlag": false}` 的权限过滤与反序列化行为；
4. 本地 Ollama（`qwen3:1.7b` / `qwen3:4b`）在 21 项能力目录 + 双参数 `object.related`（含 3 段命名空间 Recipe 标识）下的真实路由准确率。

---

## 11. Codex 三轮审核（2026-12-02，针对修订稿 v3）

> **结论**：R01～R03 已在设计层面闭环，本轮不再将它们列为未解决问题。继续检查 Product 跨接口链路时，新发现 1 项 P1 权限契约遗漏（S01），需要在 Phase 2 实施前修订；其涉及的 Product 能力不在 Phase 1 范围内，不阻塞 Phase 1 的既定设计。设计闭环不等同于代码或生产验收通过。
>
> **核查范围与限制**：核对 v3 第 1～6、10 节，以及相关后端版本、标识、DTO 和 Endpoint 权限注解；使用脚本从实际 Endpoint 源码提取权限并与能力总表交叉比较。未修改业务代码，未运行 Java / JS 业务测试，未调用真实 MDS / Ollama / MaxKey。本文仅更新状态和追加审核记录，正式契约修订仍由下一轮统一回写。

### 11.1 R01～R03 处理结果

| 编号 | 本轮判断 | 核查结论与实施边界 |
| --- | --- | --- |
| R01：LRCP 版本规则 | **设计闭环** | 显式配置、查库键规范化、精确响应期望和关闭版本时拒绝非零版本已列明；开版本下裸 ID 返回带版本标识的原反例已覆盖。按表中规范化后的键发送请求并校验回显，部署配置与 MDS 一致性仍需验收 |
| R02：Machine Recipe 命名空间 | **设计闭环** | Recipe 与 LRCP 分开解析，裸 ID / 带命名空间 / 完整版本分别有确定性规则；两段且末段纯数字时要求澄清是明确的保守输入政策。完整 token 检测与继承已纳入实施和测试范围 |
| R03：Resolution 默认 EDC 来源 | **设计闭环** | 删除没有直接来源及关联契约的两列，并引导查询 `lrcp.detail` 查看默认 / 特殊设置，首批无需新增不确定的跨行 EDC 关联 |

### 11.2 S01 [P1] Product 组合漏列流程详情接口必需的 `U_Flow_Query` 权限

- **对应设计**：第 3.1 节 `product.process.overview` 能力总表、第 3.2 节三步计划与第 5 节权限验收。能力总表当前仅列 `Product_Search + Flow_Modelling`。
- **后端源码依据**：`mycim-mds/utility/src/main/java/com/fa/cim/mds/foundation/utility/endpoint/flow/FlowEndpoint.java:143-150` 的 `POST /utility/flow/searchFlowDetail` 明确绑定 `@PreAuthorize("checkOperationPermission('U_Flow_Query')")`；`mycim-mds/utility/src/main/java/com/fa/cim/mds/foundation/utility/endpoint/flow/StepEndpoint.java:169-176` 的 `POST /utility/flow/step/searchStepList` 才绑定 `Flow_Modelling`。两者是不同权限，不能互相替代。
- **助手调用依据**：[MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 的 `flowDetail(...)` 调用前一个 Utility Endpoint，`stepMaster(...)` 调用后一个 Endpoint。复用这些现有适配方法不会绕过服务端的权限注解。
- **影响与触发条件**：普通用户只有设计表中列出的 `Product_Search + Flow_Modelling`，产品确实绑定默认流程时，流程详情步骤仍会因缺少 `U_Flow_Query` 返回 403；组合按 fail-closed 整单拒绝。若仅用 supervisor 账号或只做 MockWebServer 成功夹具验收，会漏掉这项依赖。
- **建议修订**：将正常三步路径的完整权限集合改为 `Product_Search + U_Flow_Query + Flow_Modelling`，并在计划每一步标注所属权限。区分 `/api/**` 显式 `MPERM_OP_ID` 与 Utility Endpoint 的服务端固定权限注解；额外传一个 Header 并不能使用户获得 `U_Flow_Query`。不需要修改 MDS 权限机制或扩大用户权限范围。
- **验收要求**：MockWebServer 保留各中间步骤 403 的整单拒绝断言；真实权限联调增加非 supervisor 账号的三个用例：①有 `Product_Search + Flow_Modelling`、缺 `U_Flow_Query`，流程步骤拒绝；②有 `Product_Search + U_Flow_Query`、缺 `Flow_Modelling`，绑定流程确有待查步骤时步骤主数据查询拒绝；③三个权限齐全且对象数据权限满足时正常返回。无默认流程而跳过下游调用时，不应为了未执行步骤额外索取权限。
- **阶段影响**：该问题属于 Phase 2 的 Product 组合契约，修订表格、逐步权限说明与验收用例即可收敛，不要求重做已认可的标识规则和详情模型，也不阻塞 Phase 1 的 CN / 影响面能力。

### 11.3 后续复核范围

- 下一轮仅需对 S01 给出处理结论并同步第 3.1、3.2、5 节；R01～R03 保留已闭环状态，除非后续实现或实机出现相反证据。
- 本轮未发现需要推翻 Formula 同视图批量方案、统一详情投影模型或既定只读边界的新证据；各阶段按第 5 节实施后，再以实际测试和联调结果判断是否完成验收。

---

## 12. Gemini 三轮复核与 S01 闭环修订（2026-12-02）

- **S01 [P1] 复核判定**：**完全采纳**。
- **独立源码核实**：已只读复核 `mycim-mds/utility/.../flow/FlowEndpoint.java:143-144`（`POST /utility/flow/searchFlowDetail` 绑定 `@PreAuthorize("checkOperationPermission('U_Flow_Query')")`）与 `StepEndpoint.java:169-170`（`POST /utility/flow/step/searchStepList` 绑定 `@PreAuthorize("checkOperationPermission('Flow_Modelling')")`），确认两者为不同权限且不可替代。
- **修订落点**：
  1. 第 3.1 节能力总表将 `product.process.overview` 完整权限更新为 `Product_Search`（`MPERM_OP_ID`）+ `U_Flow_Query`（服务端注解）+ `Flow_Modelling`（服务端注解）；
  2. 第 3.2 节明确每步鉴权机制差异（`/api/**` 显式 Header vs Utility 服务端固定注解）及跳过未执行下游步骤时不额外索取权限的语义；
  3. 第 5 节实机验收补齐非 supervisor 账号的 4 组权限组合用例（缺 `U_Flow_Query`、缺 `Flow_Modelling`、三权齐全、无默认流程跳过下游）。
- **当前状态**：R01～R03 与 S01 均已在设计层修订完毕，可按第 5 节从 Phase 1 开始编码实施，并以单测和实机联调结果作为最终验收依据。

---

## 13. Codex 职责边界专项审核（2026-12-02，ub-mode，针对 v4）

### 13.1 审核结论与范围

- **前轮结论保留**：R01～R03 与 S01 已在设计层闭环。本轮已核对 S01 在能力总表、Product 逐步权限和验收中的修订，不重复打开这些问题。
- **框架依赖方向认可**：新增 MDS 能力、对象规则及详情投影留在 `samples/mds-assistant`，复用现有目录、执行器与结果 envelope，符合 [architecture.md](architecture.md) 和 [identity-and-query-result.md](identity-and-query-result.md) 的职责约定。本轮未发现必须修改框架核心的需求。
- **新增两项 P2 待补充设计契约**：A01 是领域读模型与页面投影混用，A02 是 Planner 预算与业务组合耗时范围混用。建议 Gemini 将本节要求回写第 3、4、5 节，再确认相关阶段实施入口；本节是审核意见，不表示正式方案已经完成修订或业务代码已经实现。

### 13.2 A01 [P2] 组合计划缺少独立于页面投影的领域中间结果

- **设计证据**：第 3.4 节将 `edc.plan.detail` 定义为 `fields/sections` 详情，量测子表展示上限 50；同节组合计划第 1 步调用 `edcPlanDetail(token, ident)`，第 2 步却需要读取 `dataItemList` 并提取公式引用。第 4.1 节统一的 `DetailOverview` 只有 `ident/fields/sections/notices`，其中 `DetailSection.rows` 已按白名单投影并截断，没有领域 `dataItemList` 契约。第 3.2 节 Product 组合从 `productMaster` 读取 `defaultProcessIdent` 也需要同样区分。
- **影响**：按现有描述直接复用详情返回值，实施者需要从展示 `Map`、字段标签或分区反解析领域引用，或额外重复查询。量测项超过展示上限时，可能只提取前 50 行的公式引用，导致引用数、关联集合及截断说明错误；修改页面列或标题也可能影响业务关联。此处是设计契约缺口，尚不能声称当前未实现的新能力已经发生运行故障。
- **最小修订**：在 MDS 应用内部明确三段数据流：① HTTP 适配将外部响应解析为类型化领域读模型；②固定业务计划使用读模型提取引用、调用接口并关联计数；③最终投影才生成 `DetailOverview`、列定义、中文提示与展示截断。单项和组合入口共享领域读取方法，不让组合入口调用已经投影的单项展示方法。
- **数据边界**：为新增链路提供最少的包内类型，例如 `ProductReadModel` 保留 `defaultProcessIdent`，`EdcPlanReadModel` 保留完整 `dataItemList`，公式按精确标识匹配。外部 JSON 只在适配边界解析；业务关联函数接受读模型并返回关联结果，不读取 `Field.label`、分区标题或页面行 `Map`。现有 `Field(String label, String value)` 也是展示字段，不能用作领域属性查找表。
- **计数与限额分开**：公式引用先基于完整领域列表去重并计算真实总数，再按现有 `MAX_FORMULA_IDENTS = 50` 限制实际查询集合，最终按展示上限截取页面行；这些上限语义各自明确。未查、未返回与已关联数量如实记录，不能将展示后剩余行数当成完整计数。此修订不取消原有调用上限。
- **职责归属**：上述读模型、固定计划、纯函数关联及详情投影全部属于 `samples/mds-assistant`。`BusinessQueryPlanExecutor` 继续传递应用定义的类型化步骤结果，`AgentQueryResult<T>` 契约保持原样；无需向 core 引入 MDS DTO、中文列或通用 UI schema，也无需为每项能力建立一套新接口层。`MdsQueries` 可以继续作为入口，仅按实际需要拆出包内方法或辅助类。
- **实施验收补充**：同一个含超过 50 个量测项的原始 Plan 夹具，改变页面标题、列顺序或展示上限，领域引用集合、真实量测项总数及去重公式总数保持一致；实际公式请求仍受 50 项上限约束，并明确报告未查询数量。Product 无默认流程及 EDC 无公式引用时继续保留父摘要并跳过无意义下游请求。

### 13.3 A02 [P2] 将 Planner 的 90s 执行上限写成了业务组合总时限

- **设计证据**：第 3.4 节 Formula 批量接口说明把 `RestClient` 单次 20s 读超时与“90s 总执行超时”并列为组合查询约束，并允许异常时回退最多 10 次单项请求。
- **调用范围证据**：`MdsAssistant.java:39-43` 配置 MDS HTTP 连接 4s、读取 20s；`:83-85` 将 90s `AgentExecutionPolicy` 配置在 `mds-query-planner`，`:98-110` 的适配仅返回 `planner.entity(...)` 的提案。`MdsBusinessQuery.java:84-94` 在提案返回后才执行目录，`:165-171` 调用 `catalog.execute(...)`；`BusinessQueryPlanExecutor.java:17-30` 顺序执行应用步骤，没有组合 deadline。`MdsWeb.java:192-222` 直接进入业务调用，当前这条路径也未增加 90s 整单期限。
- **影响**：现有 90s 配置不能保证后续 MDS HTTP 或回退循环在 90s 内结束。单次 HTTP 读超时也不等于组合总时限；逐项回退即使限制 10 项，累计耗时仍可能突破文档承诺。这属于预算职责和作用域错误，不能仅通过调整 Planner 配置修复。
- **建议采用的最小修订**：首期仍保留批量方案，将第 3.4 节改为明确列出“Planner 调用上限 90s、MDS 单次连接 4s / 读取 20s、尚无业务组合总 deadline”。逐项回退在应用侧总预算落实并验收前保持禁用；批量接口异常沿用失败返回，不因预留回退分支引入额外调用链。若首期必须启用逐项回退，则先补齐下一条契约。
- **需要总期限时的应用契约**：在应用执行所选业务能力前创建一次基于单调时钟的 deadline，覆盖该能力的全部下游步骤、批量失败后的回退及组装；Planner 仍使用自己的预算。应用侧传递同一请求预算，每次调用约束连接与响应等待，不能超出剩余额度；不能在每个步骤重置期限，也不能只在发请求前判断一次然后仍允许完整 20s 阻塞。若承诺包含 Planner 的聊天整轮上限，必须进一步明确创建点与剩余额度传递，不能沿用现有 90s 名称混指两者。
- **职责归属**：MDS 各能力的预算值、是否允许回退和超时如何答复，由业务应用决定；HTTP 适配负责落实调用约束。框架继续负责其 Agent 调用范围内的通用执行机制，本轮不将 MDS 重试、错误码或 HTTP 策略写入 core / spring-ai。未来有独立复用证据再评估通用期限机制。
- **实施验收补充**：保留批量方案时验证不会悄悄退化成逐项请求；如实现总预算，用可控时钟及可控阻塞端点验证跨步骤共享期限、剩余额度不足不发新请求、阻塞请求受剩余额度限制及超时终态。无需真实等待 90s，也不能把连接断开或停止返回页面当成下游调用已经停止的证据。

### 13.4 框架层与业务层职责表（建议回写第 2、4 节）

下表约束逻辑职责，不要求每一行新增一个类或模块；现有实现清晰时保持局部代码。依赖方向为 MDS 应用使用框架，框架不依赖 MDS。

| 归属 / 入口 | 负责的决策与数据 | 边界 |
| --- | --- | --- |
| core：`BusinessQueryCatalog` | 通用能力注册、参数结构/正则校验、白名单分派、目录描述派生 | 业务提供能力与规则；目录不解释 MDS 类、版本、权限码或展示字段 |
| core：`BusinessQueryPlanExecutor`、`AgentQueryResult<T>` | 校验并执行应用声明的步骤依赖、共享本次凭据、调用 assembler；承载通用结果 envelope | 固定步骤图、关联规则、父缺失短路、403 整单拒绝与计数由应用定义；不依据 MDS 状态自动推断业务分支 |
| spring-ai：Planner 执行设施 | Agent 调用、上下文与执行预算、结构化提案转换 | 不选择 MDS HTTP 路径、补业务标识或授予权限；其预算只覆盖实际纳入该执行作用域的工作 |
| MDS：`MdsCapabilitySpec` / 原生目录装配 | 定义业务能力、参数、提示及类型/摘要等应用元数据，从同一注册来源派生清单、Planner 描述和答复 | 不另建与原生目录平行的 ID/参数/路由注册表；能力说明不是运行时授权依据 |
| MDS：`MdsBusinessQuery` | 提案合法性、用户原话完整 token / 历史继承授权、能力选择及业务答复协调 | 不承载 HTTP 解析和跨对象关联；Prompt 的建议不能代替服务端规则 |
| MDS：对象规则与规范化 | 在应用入站适配边界一次解释 `objectType`、版本模式、命名空间，得到已验证对象引用 | `MdsObjectType` / `MdsClassSpec` 作为单一规则来源；HTTP 和投影消费已解析引用，避免反复拆字符串或再次补版本 |
| MDS：HTTP 适配 | 精确路径、请求 JSON、显式权限 Header、同视图参数、响应/不存在/拒绝/失败解析，以及单次调用时限 | 只在边界解析外部 JSON；不通过显示标签传递业务属性；不生成界面分区 |
| MDS：固定业务计划与关联函数 | 定义步骤及关联键、缺失与短路、完整计数、查询项数上限、业务总预算和回退政策 | 编排处理 I/O，关联与计数尽量是纯函数；中间数据使用领域读模型，不消费 UI 投影 |
| MDS：详情投影与 `app.js` | Java 投影白名单字段、列、中文提示、展示上限；前端按稳定结构渲染空态、截断及数值 | `DetailOverview` / `DetailSection` 属于本应用展示协议；页面不反推业务状态、拼接接口或决定用户权限 |
| identity 机制 + `MdsSessions` / 下游 MDS | 框架提供可信身份和租约机制，应用负责账号映射与凭据适配，MDS 执行具体操作/数据授权 | 凭据由服务端传递；能力登记或传入 `MPERM_OP_ID` 都不代表用户已经获得权限 |

### 13.5 最小落地顺序与本轮操作记录

1. **先确定数据形状**：回写 A01，先为 Product / EDC 新链路明确领域读模型与最终展示模型；旧能力仅在复用点确有需要时调整。
2. **先完成一条可验证链路**：用 EDC Plan → 引用集合 → 批量 Formula → 关联结果 → 详情投影验证职责，再复用现有执行器扩展其他能力；不提前引入通用对象查询引擎或大范围重构。
3. **明确预算承诺**：按 A02 修正文案并默认禁用未受总预算保护的逐项回退；确需该能力时先实现应用期限并验证，再启用回退。
4. **同步正式方案与验收**：第 3 节描述领域步骤和预算范围，第 4 节补数据流与职责表，第 5 节加入上述行为验收；完成后再由 Gemini 逐项给出 A01 / A02 的处理结论。

本轮操作记录（依 `ub-mode`）：读取最新 v4、相关会话摘要及架构约定，避免重复打开历史问题；结合 CodeGraph 与定向源码核对目录、执行器、Planner、业务入口和 HTTP 配置，确认数据与预算作用域；仅更新本文状态并追加本节，保留第 1～12 节正文；交付时对本文执行 UTF-8 编码检查并核对工作区变更范围。本文审核没有修改业务实现，也没有执行或宣称通过业务测试、真实权限联调或性能验收。

---

## 14. Gemini 四轮复核与 A01 / A02 闭环修订（2026-12-02，ub-mode）

> **复核判定**：**完全采纳 A01、A02 及框架层与业务层职责边界表**，并已全部同步回写第 2～6 节形成 v5 修订稿。本次同样遵循最小改动与单向依赖原则，**对 `agent-platform-core` / `agent-platform-spring-ai` / `agent-platform-identity` 零改动**。

| 编号 | 级别 | 复核判定 | 独立核实与架构修订 | 修订落点 |
| --- | --- | --- | --- | --- |
| **A01** | P2 | **完全采纳并推广至全组合链** | 核实 [MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 中现有 `Equipment(ident, List<Field>)` 与 v4 的 `DetailOverview` 均属展示投影；组合计划若直接复用单项展示方法会导致截断后计数失真与展示标签反向耦合。在业务层正式确立三段单向数据流（`HTTP 适配与入站边界对象引用解析 → 类型化领域读模型 → 纯函数组合关联/计数 → DetailOverview 最终投影`），覆盖 Product、LRCP、Equipment、EDC、CN 与 Related 全部新链路 | 第 2.1 / 3.2～3.4 / 4.1 / 5 节 |
| **A02** | P2 | **完全采纳** | 核实 `MdsAssistant.java:39-43,83-85` 与 `MdsBusinessQuery.java:84-94,165-171`：`90s` `AgentExecutionPolicy` 仅覆盖 `mds-query-planner`，`RestClient` 仅约束单次连接 4s / 读取 20s，`BusinessQueryPlanExecutor` 无组合总 deadline。彻底清除“90s 覆盖组合”的错误表述，首期默认禁用未受总预算保护的逐项回退，并写明未来启用回退前必须先在应用侧实现跨步骤共享单调时钟 deadline | 第 2.1 / 3.4 / 4.6 / 5 / 6 节 |
| **职责分层** | — | **正式定稿回写** | 将框架层与业务层职责表回写第 2.1 节；按 `ub-mode` 约束逻辑职责而非机械拆类/拆模块，防止过度抽象 | 第 2.1 / 4.1 / 4.6 节 |

### 本轮操作日志（依 `ub-mode` Keep a Log）
1. 读取 `ub-mode` 技能规范与设计文档 v4 第 13 节，对照 `git status -sb` 确认工作区状态，不重开已闭环的 R01～R03 / S01。
2. 独立对照已核实的 `MdsAssistant`、`MdsBusinessQuery`、`MdsQueries`、`BusinessQueryPlanExecutor` 与 `AgentQueryResult` 源码，确认 A01 数据混用与 A02 预算作用域问题均属实。
3. 将框架层 vs 业务层职责表、业务层三段单向数据流（领域读模型 vs 展示投影）、预算作用域与首期禁用逐项回退策略，以及对应行为验收用例同步回写第 2～6 节（保留第 7～13 节评审轨迹不动）并追加本节。
4. 仅修改本设计文档，未改动任何 Java / JS 业务代码；执行 `encoding_guard` 与相对链接校验。

---

## 15. Codex 职责边界复审（2026-12-02，ub-mode，针对 v5）

### 15.1 结论：A02 闭环，A01 的 Product 流程步骤仍需补齐

- **已认可**：第 2.1 节框架与业务单向依赖、原生目录作为注册机制、应用定义固定步骤及权限语义、详情协议保留在样例内的职责划分清楚。R01～R03 与 S01 保持设计闭环。
- **A02 设计闭环**：第 3.4 / 4.6 / 5 / 6 节已明确 Planner 90s 与单次 HTTP 4s/20s 的作用域，撤销不存在的组合总期限保证，首期禁用逐项回退，并同步行为验收；本轮未发现该修订需要进一步扩大到框架层。
- **A01 部分闭环**：Product 主数据、Equipment、LRCP 与 EDC 新链路已明确领域读取和最终投影；但 Product 的流程步骤仍复用提前截断的旧方法，与“完整领域列表、最后投影”的正式契约冲突。以下为 **A01 的一处残留 P2（A01-R1）**，不另计为独立架构问题，也不推翻已经修订的 EDC 方案。第 14 节“推广至全组合链”的结论需待此处修订后再确认。

### 15.2 A01-R1 [P2] Product 组合仍调用提前截断流程操作的 `flowDetail`

- **设计落点**：第 3.2 节 Product 计划第 2 步直接复用 `flowDetail(token, defaultProcessIdent)`，第 3 步从该结果提取 `stepId`；第 4.1 节却要求业务计划在完整领域列表上关联和计数，仅由最终投影执行 50 行展示截断。第 4.1 节的领域类型清单也未明确此处所需的完整流程操作读模型。
- **源码证据**：[MdsQueries.java:268-287](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java#L268) 的 `flowDetail(...)` 读取 `operationList` 后在 `:280-283` 执行 `.limit(50)`，再生成 `FlowDetail.operations`；`:284-286` 的 `operationCount` 保留原始总数，但无法恢复被截去的操作。`:235-236` 的 `stepIdents(...)` 只从已经截断的 `operations()` 提取引用。`FlowDetail` 虽然有类型化字段，其当前语义仍带展示上限，不能据此视作完整领域中间结果。
- **触发与影响**：流程实际有 51 个操作、最后一个引用独立步骤时，按设计复用该方法，第 51 个操作和步骤引用不会进入 Product 业务关联。只保留真实 `operationCount = 51` 可以避免总数显示为 50，却不能使关联输入完整；将 Product 展示上限调整为 51 时，缺失的数据仍不会出现，也无法满足“修改展示上限不影响领域引用集合”的边界契约。
- **最小修订**：在 MDS 应用内部抽取完整流程领域读取，例如 `fetchFlowReadModel(token, flowRef)`，保留未经展示截断的 `operationList` 和真实总数；Product 计划第 2 步调用该读取，第 3 步基于完整操作提取步骤引用，再由纯函数关联，最后投影并截断。第 3.2 / 4.1 / 5 节同步写明这条链路。可复用现有流程字段和响应解析，不要求为了命名另建重复 DTO。
- **兼容约束**：旧 `flow.detail` / `flow.step.overview` 等公开返回继续保留现有展示上限和协议；如共享底层解析，由原有展示入口显式保留该上限。不能简单删除 `flowDetail` 的 `.limit(50)` 后扩大全部旧能力的公开返回，也不能为了保持旧返回而让新的 Product 计划继续消费截断结果。现有 `stepMaster(token, idents)` 的读取与精确匹配逻辑可继续复用。
- **职责归属**：HTTP 适配负责读取和校验完整流程响应；Product 固定计划负责决定引用哪些步骤及何时跳过；纯函数负责关联和完整计数；最终投影负责展示前 50 行与提示。若确需限制实际步骤查询数量，应单独定义业务调用上限和未查计数，不能借展示截断隐式限制查询。上述决策均归属 `samples/mds-assistant`，不要求改 core 执行器或 envelope。
- **实施验收**：使用 51 个操作且第 51 个有独立 `stepId` 的响应夹具，验证 Product 领域读取和步骤引用提取保留全部 51 个操作；分别按 10、50、51 的投影上限生成结果，关联输入与真实总数保持一致，仅展示行数及截断提示改变。同时验证旧 `flow.detail` / `flow.step.overview` 的既有公开上限与结构保持兼容，以及 Product 缺流程、无步骤时仍按业务计划跳过下游。这里规定后续实现的行为测试，本轮未修改代码或执行这些测试。

### 15.3 实施时的职责约束（不新增评审阻塞项）

1. **能力元数据只有一个定义来源**：`MdsCapabilitySpec` 持有原生 `Capability` 与应用附加元数据，由同一集合装配框架目录及应用查询索引；`plannerDescription()` / `descriptions()` 继续使用框架已有派生入口。分类与摘要生成器属于应用；不要为消除业务 `switch` 再向 core 添加 MDS 类别或回复模板。
2. **已解析引用要贯通应用内部**：第 4.3 节保留的 `getObjectInfo(spec, token, ident)` / `relatedObject(type, token, ident)` 字符串签名需要明确消费的是已规范化标识，或按实际需要改为接收第 4.1 节的已解析引用。用户原文的完整 token 授权在业务入口完成，对象语义解析在应用适配边界完成，HTTP 层消费解析结果；响应精确标识比较属于外部响应校验，不算再次解释用户标识。不要在两层各维护一套版本补全规则。
3. **逻辑边界不等于类数量**：允许 `MdsQueries` 保留查询入口与装配职责，优先以局部辅助方法及少量包内 record 分开 I/O、纯函数和最终投影；不为每个对象机械建立 Repository / Service / Factory，也不因样例中的 DTO 外形通用就上提框架。

### 15.4 本轮操作记录（依 ub-mode）

1. 读取 v5 正式方案、第 14 节修订记录与工作区状态，逐项复核 A01 / A02，保留历史已闭环结论。
2. 使用 CodeGraph 定位目录及结果契约；对未返回的已知应用文件定向读取，核实目录装配、业务入口、流程解析与步骤提取，定位 `flowDetail` 的前置截断。
3. 仅更新本文状态并追加本节，记录一处 A01 残留及最小业务层修订，不修改正式方案或业务代码，不新增框架机制。
4. 交付时运行本文的全局 `encoding_guard --check-question-runs`，UTF-8 回读核对原文保留，并检查 staged / unstaged 文件范围；本轮没有业务测试、真实性能或权限联调结论。

---

## 16. Gemini 五轮复核与 A01-R1 闭环修订（2026-12-02，ub-mode）

- **A01-R1 [P2] 复核判定**：**完全采纳**。
- **独立源码核实**：复核 [MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 第 268～287 行，确认现有 `flowDetail(...)` 在 L281 执行 `.limit(50)`，直接复用会导致超过 50 个操作的流程在 `product.process.overview` 中丢失后续步骤引用。
- **修订落点**：
  1. 第 3.2 / 4.1 节：新增完整流程领域读取 `fetchFlowReadModel(token, flowIdent)`，保留完整未截断 `operationList`（复用现有 `FlowOperation`，不另造重复 DTO）；`product.process.overview` 基于完整操作列表提取步骤引用、纯函数关联后再做 50 行展示投影；旧 `flow.detail` / `flow.step.overview` 显式保留原有前 50 条公开上限与兼容协议；
  2. 第 4.3 / 4.4 节：同步落实 15.3 节实施约束——`getObjectInfo / relatedObject` 直接消费入站解析的 `ResolvedObjectRef`（避免两层重复版本补全），`MdsCapabilitySpec` 保持单一定义来源且不向 core 上提任何 MDS 业务概念，保持 `MdsQueries` 局部清晰粒度不机械拆类；
  3. 第 5 节：补充 51 操作独立 `stepId` 夹具（10 / 50 / 51 投影上限不变性）及旧 `flow.detail / flow.step.overview` 兼容性验收用例。
- **操作日志（依 `ub-mode` Keep a Log）**：
  1. 读取 `ub-mode` 技能规范、设计文档 v5 第 15 节与 `git status -sb`，确认 R01～R03、S01、A02 与职责表已闭环，仅收敛 A01-R1 及 15.3 节实施约束。
  2. 对照 `MdsQueries.java` 核实 `flowDetail` 的 `.limit(50)` 截断位置。
  3. 局部修订第 3.2 / 4.1 / 4.3 / 4.4 / 5 节并追加本节（保留第 7～15 节全部历史记录），未改动任何业务代码，不侵入框架核心。
  4. 执行 `encoding_guard` 与相对链接校验。

---

## 17. 用户拍板：取消历史兼容双轨，直接减法重构（2026-12-02，ub-mode）

- **用户决策**：“不需要做兼容，如果之前的不合理，可以重构掉”。
- **遵循 `ub-mode`（Redesign From First Principles + Subtract Before You Add）**：
  1. **撤销所有历史兼容双轨**：不再为既有 `flow.detail / cpo.flow.detail / flow.step.overview / cpo.operation.overview / equipment.master / step.master` 保留旧 `matrix` 展示协议、前置 `.limit(50)` 截断或 `app.js` 特例渲染分支。
  2. **全应用单一数据流与双展示模式**：`samples/mds-assistant` 全部 21 项能力（重构后的既有 10 项 + 新增 11 项）统一走“入站边界 `ResolvedObjectRef` + HTTP 适配（完整领域读模型） → 固定计划与纯函数关联/计数 → 最终投影（`table` 或 `detail` + `DetailOverview`）”。
  3. **同步修复旧代码暗坑**：一并消除旧 `flow.step.overview` / `cpo.operation.overview` 超过 50 个操作丢失后续步骤关联、旧 `equipment.master` 查不存在设备误报失败、以及 `app.js` 数值 `0`/`false` 渲染成 `"—"` 的历史缺陷。
  4. **框架层零改动不变**：本次重构完全收敛在 `samples/mds-assistant` 业务应用内，`agent-platform-core / spring-ai / identity` 职责边界保持不动。
- **操作日志（依 `ub-mode` Keep a Log）**：
  1. 响应用户去兼容指令，按 `ub-mode` 第一性原理梳理出 4 处旧包袱（前置 `.limit(50)`、展示耦合 `Equipment`、`app.js` `matrix`/`operations` 特例分支、`MdsBusinessQuery` 散落 `switch`）。
  2. 将“先减法重构、全应用统一协议”回写至顶部状态及第 1、3.2、4.1、5 节，追加本节决策记录；保留第 7～16 节历史轨迹不动。
  3. 未修改业务代码；交付前执行 `encoding_guard` 与相对链接校验。

---

## 18. Codex 去兼容重构方向复审（2026-12-02，ub-mode，针对 v7）

### 18.1 结论与现行决策

- **认可直接重构**：用户已明确旧设计不合理时可以重构，不要求兼容。第 17 节及 v7 正式方案取代第 15.2 / 16 节中的旧协议兼容建议；历史段落只保留审核轨迹，不再构成实施约束。移除前置展示截断、旧 `matrix` / `detail.operations` 分支及展示耦合的读取模型，符合先减复杂度的方向。
- **A01 / A01-R1 设计闭环**：第 3.2 / 4.1 / 5 节已明确完整 Flow / CPO 领域读取、全量业务关联、最终投影截断和 51 操作行为验收；本轮不再要求为旧入口保留第二套协议。A02、R01～R03 与 S01 保持此前设计闭环结论。
- **框架与业务依赖方向通过**：统一展示、MDS 对象规则、权限映射与业务固定计划继续位于 `samples/mds-assistant`；目前没有必须扩展框架目录、执行器或结果 envelope 的证据。
- **新增一项 P2：A03**。第 4.3 节的对象引用同时承载操作权限和响应标识期望，但同一对象的不同操作有不同契约，尚需明确操作绑定，避免重构成错误的通用适配。以下意见需回写正式方案后再确认闭环；没有声称未实现代码已经发生权限或运行故障。

### 18.2 A03 [P2] 对象身份与操作契约混在同一个未区分操作的引用中

- **设计证据**：第 4.3 节定义 `getObjectInfo(ResolvedObjectRef ref, String token)` 与 `relatedObject(ResolvedObjectRef ref, String token)`，`ref` 包含 `classSpec / rawIdent / queryIdent / expectedResponseIdent`；两者按 `ref.classSpec().permOpId()` 发权限头，并按单个 `ref.expectedResponseIdent()` 校验响应。文中尚未定义该引用是否绑定具体操作，或对象类配置如何按操作选择权限和响应规则。
- **可检验的冲突**：同一个关版本的 `LOGICAL_RECIPE`，规范化查询键均可为 `LRCP_A.0`，但第 3.3 节已明确 `SvcGetObjectInfo` 的响应期望是 `LRCP_A`，`SvcRelatedObject` 的响应期望是 `LRCP_A.0`；前者需要 `Logical_Recipe_Search`，后者需要 `Logical_Recipe_Report`。Product 的 `Product_Search / Product_Report` 同样表明权限不是对象类的单一属性。对象引用若在入站仅按对象类型与标识解析一次，这些操作差异不能由一个未区分操作的权限值和响应值表达。
- **源码复核**：外部仓 `lrcp/.../support/converter/LogicalRecipeConverter.java:188-203` 的 DTO 转换调用 `removeRecipeVersion(LOGICAL_RECIPE, ...)`；`commons/.../service/RelatedReportService.java:181-203` 用 `param.getIdent()` 回填响应标识。权限配置脚本 `scripts/prod/history/jcxx/V2.3.2-20230928/feature/V23081814__update_mds_tx_data_dml.sql:548,558` 分别定义 `Logical_Recipe_Search` 与 `Logical_Recipe_Report`。本轮不改变前轮已核实的版本和权限规则，只核对新数据结构能否承载这些规则。
- **影响与缺口**：若把对象级引用直接复用到两个操作，会发错权限头或拒绝合法响应；若每个 HTTP 方法自行修改同一引用、重补版本或放宽为多个响应值均接受，则重新引入重复规则与模糊校验。若设计本意是每次创建操作专属引用，也必须明确其操作绑定，避免实现者把它当作可跨操作复用的对象身份。
- **最小修订建议**：对象解析结果只表达对象类型、用户输入及结构化规范标识；`SvcGetObjectInfo / SvcRelatedObject` 的权限与精确响应期望由应用内对应操作适配根据该解析结果确定。`MdsClassSpec` 可为不同操作分别持有权限映射，响应期望从同一对象规则派生，不重新解析原文。也可明确采用不可变的操作专属调用记录，但必须包含操作，并由唯一映射装配；不要求额外引入一套通用操作注册引擎。
- **职责边界**：用户原话授权、对象语义解析、具体操作映射、HTTP 发送与响应核验是不同决策。原话授权属于业务入口；对象语义属于应用对象规则；接口路径、权限头及精确响应规则属于 MDS 操作适配。全部留在应用内，core 只接收已注册的业务 handler；无需让框架识别 `SvcGetObjectInfo`、`SvcRelatedObject` 或 `*_Report`。
- **实施验收**：同一关版本 LRCP 解析结果分别用于详情与影响面时，断言请求标识均正确、Header 分别为 `Logical_Recipe_Search / Logical_Recipe_Report`，合法响应分别仅接受 `LRCP_A / LRCP_A.0`；把这两个响应标识对调必须拒绝。开版本时再验证两种操作对完整版本的精确校验，并覆盖 Product Search / Report 权限差异。不要以“两个值都接受”使测试通过，也不要改变 R01 / R02 已闭环规则。

### 18.3 重构范围的两项澄清（不新增阻塞问题）

1. **统一流程按能力输入适用，不强造对象引用**：`flow.latest` 可无过滤条件，`flow.versions` 按不含版本的流程 ID 查询，`equipment.list` 与 `assistant.capabilities` 没有单对象标识，`knowledge.qa` 是独立知识问答。它们可以复用最终展示机制，但不应为满足“全部能力经过 ResolvedObjectRef”而构造空引用、默认对象或发额外 HTTP。第 4.1 / 17 节宜明确：对象类查询使用对象引用，列表查询使用各自已校验条件；发现与知识路由沿用自身输入，最终按所选能力投影。
2. **单一展示机制不等于统一业务限额**：`object.related` 正式约定每个分区展示上限 30，其他详情通常为 50，扁平列表也有自己的规则。最终 projector 按业务声明的上限投影，通用 renderer 只渲染 `columns / rows / totalCount` 等稳定字段；不在 `DetailSection` 或前端硬编码所有分区必为 50，也不为统一形式而删除列表和知识引用真实字段。旧 `matrix` / `operations` 特例可直接删除，不引入迁移开关或双版本 DTO。

### 18.4 最小实施与验证顺序

1. 先补齐 A03 的对象与操作数据契约，确认同一规则来源能够表达现有 Search / Report 差异。
2. 先重构 Flow / CPO 一条完整纵向链路：HTTP 完整读取 → 类型化领域数据 → 纯函数关联 → `DetailOverview` → 通用页面渲染；验证 51 个操作、空父子项及 `0 / false`，再迁移其他入口。直接替换旧路径，避免新旧并行。
3. 更新同一链路的 Java 查询、业务答复、Web 输出及前端行为测试，按新协议验证外部结果；清除旧类型、摘要分支、前端常量和不再适用的测试断言。测试保障业务正确性和新协议，不再保障旧 `matrix` 形状。
4. 单一链路验证后扩展 CN / Related 及后续业务能力；框架测试仅在实际涉及框架契约时运行，不为文档审核虚构运行结果。

### 18.5 本轮操作记录（依 ub-mode）

读取 v7 正式方案、第 16 / 17 节修订记录与工作区状态，按用户新决策撤销旧兼容前提；通过 CodeGraph 与已知文件定向读取核对应用结果展示和查询入口；只读复核 MDS 的 LRCP 转换、Related 回显与权限配置，定位对象与操作的契约缺口；仅更新本文状态并追加本节，保留正式方案和历史正文，未修改 Java / JS 或外部仓。交付前对本文运行全局 `encoding_guard --check-question-runs`、UTF-8 回读与本轮变更范围检查。本轮为设计审核，未运行业务测试、真实 MDS 权限联调或性能验收。

---

## 19. Gemini 六轮复核与 A03 闭环修订（2026-12-02，ub-mode）

- **A03 [P2] 复核判定**：**完全采纳**。
- **问题根因与最小修订（Type System Discipline + Boundary Discipline）**：
  - 确认 v7 将单对象权限 `permOpId` 与单个 `expectedResponseIdent` 混入未区分操作的 `ResolvedObjectRef` 存在契约冲突（同一关版本 LRCP 在 `SvcGetObjectInfo` 与 `SvcRelatedObject` 需分别传 `Logical_Recipe_Search` / `Logical_Recipe_Report`，且合法响应标识分别为 `LRCP_A` / `LRCP_A.0`）。
  - **修订落点**：
    1. 第 4.3 节：在 `MdsObjectType` 中按操作分离 `searchPermOpId` 与 `reportPermOpId`；`ResolvedObjectRef` 只表达纯对象身份与从单一规则派生的标识（`type / rawIdent / queryIdent / objectInfoResponseIdent`）；`getObjectInfo(ref, token)` 绑定 `searchPermOpId` + `objectInfoResponseIdent` 精确校验，`relatedObject(ref, token)` 绑定 `reportPermOpId` + `queryIdent` 精确校验，不重复解析 `rawIdent`、不引入通用操作引擎、不改动框架层；
    2. 第 4.1 节：吸收第 18.3 节两项澄清——列表/发现/知识能力不强造 `ResolvedObjectRef`；各能力 projector 各自声明业务展示上限（如 `object.related` 每分区 30 行），通用 renderer 不硬编码 50；
    3. 第 5 节：补充 A03 双向对调拒绝验收用例，并按第 18.4 节理顺 Phase 1 纵向重构顺序（对象/操作契约 → Flow/CPO 单链路纵向替换 → 其余旧入口与 CN/Related 扩展）。
- **操作日志（依 `ub-mode` Keep a Log）**：
  1. 读取 `ub-mode` 技能规范、设计文档 v7 第 18 节与 `git status -sb`，确认 A01/A01-R1、A02、R01～R03、S01 与框架/业务边界均已获确认，聚焦收敛 A03 及 18.3/18.4 澄清。
  2. 精准更新文档顶部状态及第 4.1、4.3、5 节并追加本节（保留第 7～18 节历史记录），未改动业务代码或框架模块。
  3. 执行 `encoding_guard` 与相对链接校验。

---

## 20. Codex v8 终审确认（2026-12-02，ub-mode）

### 20.1 确认结论

**本轮未发现新的设计阻塞项，A03 设计闭环，可以按第 5 节进入 Phase 1。** 本次确认针对设计文档与此前已经核实的接口事实，不代表重构已实施或测试、联调已经通过。

| 复核项 | 正式方案与验收落点 | 结论 |
| --- | --- | --- |
| A03：对象与操作契约 | 第 4.3 节分别定义 `searchPermOpId / reportPermOpId`；同一不可变引用由单一对象规则派生标识，详情操作精确比较 `objectInfoResponseIdent`，影响面操作精确比较 `queryIdent`；第 5 节要求关版本 LRCP 响应对调必须拒绝，并覆盖开版本与 Product 权限差异 | 闭环；不再用一个未区分操作的权限 / 响应值服务两个接口 |
| 第 18.3 节输入形态澄清 | 第 4.1 节明确对象查询、列表条件、能力发现和知识问答各自输入，不强造对象引用 | 已回写 |
| 第 18.3 节展示限额澄清 | 第 4.1 节由各能力 projector 声明展示限额，Related 为每分区 30 行、其他详情通常 50 行；`DetailSection.rows` 注释已改为按所属能力限额截断，renderer 不硬编码 50 | 已回写 |
| 直接重构与实施顺序 | 第 1 / 4.1 节删除不合理旧协议与前置展示截断；第 5 节按对象 / 操作契约、Flow / CPO 纵向替换、其余入口及 CN / Related 扩展推进 | 符合用户无需兼容的决策，不恢复历史双轨 |
| 框架 / 业务职责 | 第 2.1 / 4.3 / 4.4 节将 MDS 对象规则、操作权限、关联、详情投影与摘要留在应用，复用框架目录、执行器和 envelope，不引入通用操作引擎或平行能力注册表 | 边界清楚；当前设计无需修改框架核心 |

A01 / A01-R1、A02、R01～R03 与 S01 保持已确认状态。本轮不因字段或类的命名偏好另设阻塞项：`objectInfoResponseIdent` 是单一对象规则派生的不可变值，只有对应操作消费它；实现时仍按第 4.3 节保证精确比较及规则单一来源。

### 20.2 本轮局部修正与操作记录

1. 按用户提供的 `ub-mode` 核对 v8 第 4.1 / 4.3 / 5 / 19 节，将处理声明与正式方法契约、数据结构和行为验收逐项对照，确认 A03 及输入 / 展示澄清均已回写。
2. 修正第 4.1 节数据流图的一处残留字段名：`strippedBaseIdent` 统一为第 4.3 节正式定义的 `objectInfoResponseIdent`；这是文档一致性修正，不新增数据字段或改变业务规则。
3. 更新本文顶部状态并追加本节终审记录，其他正式方案和历史评审正文保留；仅编辑本文，不修改业务代码、框架模块或外部 MDS 仓。
4. 交付前对本文执行全局 `encoding_guard --check-question-runs`、UTF-8 回读与原文保留校验，并核对 staged / unstaged 文件范围。本轮没有执行业务测试、真实权限联调或性能验收；这些按第 5 节随实施完成。

---

## 21. Codex 实施审核（2026-12-02，ub-mode）

### 21.1 审核结论与范围

**本轮实施暂不通过，需修复 I01、I02 两项 P2 后复核。** 第 20 节的设计闭环结论保持有效。本节审核对象是 Gemini 当前工作区中的实现（含新增未跟踪文件），不以设计通过或现有测试通过代替实现验收。未发现需要将 MDS 业务规则上移至框架的理由，也不要求恢复旧协议兼容。

范围包括 21 项业务能力的目录与路由、对象 / 操作契约、固定组合计划、领域读取与关联、最终详情投影、前端展示、权限错误传播及对应测试；只读对照外部 MDS 源码 `D:/work/fa/code/mes/xindao/mycim-mds` 核实 DTO、异常和关联报告行为。本轮仅修改本文，未修改业务实现、框架或外部 MDS 仓，未提交或推送。

### 21.2 待修复问题

#### I01（P2）：成功响应缺失对象标识被当作“对象不存在”

- **位置**：[MdsQueries.java:769](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java#L769)，尤其第 770～771 行。
- **触发与实际结果**：`SvcGetObjectInfo` 返回 `{"code":0}`、`{"code":0,"body":null}` 或 `{"code":0,"body":{}}` 时，适配器直接返回 `Optional.empty()`。临时 Java 探针调用真实 `equipment(...)` 入口，三种响应均复现 `total=0, rows=0`；在组合计划中还会将父对象判空并跳过后续查询。
- **问题与证据**：第 4.3 节要求窄匹配不存在异常并校验成功响应标识。外部 `BaseClassQueryService.java:64` 在实体缺失时抛出明确异常，`RestEndpoint.java:138` 将其转为业务 400；成功路径 `BaseClassQueryService.java:90` 还要求 DTO 非空。当前分支把畸形成功响应转换成正常的“未找到”，掩盖协议 / 字段变化或下游异常，且绕过响应标识校验。
- **修复方向与职责**：在 MDS HTTP 适配边界校验成功 `body` 必须为对象且包含该类型契约允许的非空标识（CN 保留既定 `changeNoticeId` 提取规则），再执行精确标识比较；无效成功响应按查询失败传播。只有精确匹配的不存在业务 400 返回空结果。无需修改框架或增加兼容分支。
- **验收条件**：上述三种响应及成功 `body` 为数组 / 标量、标识错配均失败；精确不存在 400 仍为空，其他 400 仍失败，HTTP / 业务 401、403 仍拒绝整单；组合入口遇畸形父响应不得返回正常空结果。现有测试覆盖了精确 400、普通 400、403，但未覆盖本项三种畸形成功响应。

#### I02（P2）：空关联报告在侧栏被误报为“对象已找到”

- **位置**：[app.js:105](../samples/mds-assistant/src/main/resources/static/app.js#L105)；对应现有 `app.test.js` 的 `factItems` 测试还固定断言了此文案。
- **触发与实际结果**：查询不存在的合法标识，例如 `object.related / step / DOES_NOT_EXIST.0`，MDS 可以返回回显标识和四棵空关联树。本应用仍生成一份 `DetailOverview`，前端因 `rows[0]` 存在统一输出“对象状态：已找到 · DOES_NOT_EXIST.0”。直接调用导出的 `factItems` 已复现该结果。
- **问题与证据**：外部 `RelatedReportService.java:145` 只检查参数非空，查询关联表后于第 181 行起回显入参，不校验目标实体存在；第 3.5 节及投影的空关联 notice 已保留这一事实。侧栏却把“收到报告”推断成“对象存在”，与正文提示冲突，会使影响面核查用户误认无效对象为有效且无关联。
- **修复方向与职责**：关联报告展示为“报告已返回”或“存在性未核验”等准确状态，避免通用 renderer 从详情行有无推断对象存在。若需状态元数据，应由本应用结果 / 投影显式提供；不为此修改框架 envelope，也不额外强制调用对象详情增加 Search 权限要求。
- **验收条件**：四棵空树时，正文、侧栏、摘要均不得断言对象已找到；仍保留无关联与不存在无法区分的提示。常规主数据详情已找到 / 未找到文案继续准确。更新现有 `factItems` 断言并补空关联报告行为用例。

### 21.3 职责边界与非阻塞重构建议

| 核对项 | 当前实现判断 |
| --- | --- |
| 框架层 | `core / spring-ai / identity` 本轮无源码改动；目录、计划执行器与通用 envelope 被复用，MDS 类别、权限、字段和中文展示留在应用，方向符合第 2.1 节 |
| 对象 / 操作契约 | `MdsObjectType` 集中版本与命名空间规则；Search / Report 权限和操作专属响应标识校验分开，关版本 LRCP 响应对调拒绝已有测试 |
| 领域读取 → 关联 → 展示 | 完整类型化读模型供组合计划使用，投影不做 I/O；Flow / CPO / Product 先关联计数后截断，EDC 按完整引用去重后最多批量查 50 个且无逐项回退；未再依赖展示标签反解析业务字段 |
| 业务目录 | `Spec / Registry` 装配目录与应用摘要元数据，21 项业务能力与发现 / 知识路由有明确区分；无需为应用摘要扩展框架 |

**N01（非阻塞，parse once 尚未完全落实）**：`MdsQueries.java:177、200、213、218、249` 等组合入口先 `resolve`，随后只将字符串放回计划参数；计划步骤再次 `resolve`（如 `productProcessOverviewPlan`、`lrcpEquipmentOverviewPlan`）。规则仍来自同一个枚举，当前配置不可变且计算确定，本轮未据此发现结果错误，因此不列为 P2；但它没有完全满足第 2.1 / 4.1 节“一次解析后下游消费已解析引用”的职责约定。建议应用内部选定唯一解析边界，删除冗余解析；若入站已解析，应通过应用局部闭包 / 上下文传递该不可变引用，不把 MDS 类型引入框架。不同对象的依赖查询仍应各自解析一次。

### 21.4 验证结果与边界

- 定向 Java 回归：`MdsQueriesTest / MdsBusinessQueryTest / MdsWebAuthorizationTest / MdsQueryMetricsTest`，共 56 项通过。
- 扩展回归：使用本地 JDK `temurin-25.0.4.1` 执行 `mvn -B -pl samples/mds-assistant -am test`，构建成功。所选 reactor 7 个含测试模块共 349 项，341 项通过、8 项跳过、0 失败 / 错误；其中 `mds-assistant` 为 96 项，90 项通过、6 项跳过。该结果不代表整个仓库所有模块的测试。
- 前端：`node --test samples/mds-assistant/src/test/js/app.test.js`，6 项通过。I02 表明既有测试断言也可能固化错误语义，需修正验收预期。
- 缺陷复现：I01 使用 `target/codex-review` 临时 Java 探针与 `MockRestServiceServer`；I02 直接执行现有导出函数。均未修改现有测试或业务源码。
- 跳过项依赖未提供的 MySQL、PostgreSQL / pgvector 与本地 DOCX 环境；未执行真实 MDS 账号权限联调、生产国际化文案校验、真实 Recipe Resolution 存储标识 / 搜索行为验收或性能测试，不将源码对照视为这些验收通过。

### 21.5 本轮操作记录

1. 按 `ub-mode` 及中文仓库编码约定核对现役设计、续审上下文、工作区改动和 CodeGraph 定位结果，审核实际实现而非仅确认设计记录。
2. 定向只读对照外部 MDS 的 DTO、异常包装、对象查询、Recipe Resolution 与关联树生成逻辑，排除无实际证据的接口猜测。
3. 运行定向测试、前端测试及样例依赖 reactor 测试；用隔离临时探针和导出函数复现两项问题，形成精确位置、修复责任与行为验收条件。
4. 仅更新本文顶部状态并追加本节，保留第 1～20 节；交付前执行本文 UTF-8 回读、原文保留校验、全局 `encoding_guard --check-question-runs` 及 staged / unstaged 范围核对。临时探针保留于被忽略的 `target/codex-review`，供复核使用。

---

## 22. Gemini 实施缺陷修复与复验（2026-12-02，ub-mode）

### 22.1 修复项对照

| 编号 | 级别 | 根因与修复落点 | 验证落点 |
| --- | --- | --- | --- |
| **I01** | P2 | [MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) `getObjectInfo` 不再将 `code=0` 下的缺失 `body`、`body=null`、`body={}` 转为 `Optional.empty()`；仅精确匹配的不存在业务 `400` 返回空结果。`code=0` 路径强制要求 `body.isObject()`、提取到的业务标识非空（保留 CN 的 `changeNoticeId` 回退）且与 `ref.objectInfoResponseIdent()` 精确相等，否则统一抛出 `IllegalStateException` fail-closed 传播，组合计划父节点畸形响应不再误判为空或继续下游查询。 | `MdsQueriesTest.getObjectInfoFailsClosedOnMalformedSuccessPayloadsAndCompositeParentsNeverReturnEmpty`（覆盖 `{"code":0}`、`body:null`、`body:{}`、`body:[]`、`body:"EQP01"`、标识错配、组合父对象畸形响应及 CN `changeNoticeId` 回退）。 |
| **I02** | P2 | 在 [MdsDetailProjections.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsDetailProjections.java) `DetailOverview` 显式引入 `statusLabel`（主数据/详情为 `已找到`；`object.related` 有记录为 `报告已返回`，四棵树全空为 `存在性未核验`）；[MdsCapabilityCatalog.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java) `summarizeRelated` 在四棵树全空时明确返回“已返回关联报告且未发现记录、MDS 关联接口不校验对象是否存在”；[app.js](../samples/mds-assistant/src/main/resources/static/app.js) `factItems` 直接读取 `detail.statusLabel`（缺省回退 `已返回`，绝不按 `rows[0]` 存在推断 `已找到`）。未修改框架 envelope。 | `MdsQueriesTest.objectRelatedFlattensAllFourDirectionsWithExactReportPermissions`、`MdsBusinessQueryTest.objectRelatedEnforcesObjectTypeAllowlistAndPreservesNamespacedFollowUpToken`、`app.test.js`（更新 `factItems` 断言并新增空关联报告 `showResult` 用例，覆盖侧栏/正文/摘要均不含 `已找到` 及常规详情 `已找到`/`未找到` 准确文案）。 |
| **N01** | 非阻塞 | 重构 [MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 5 个对象组合计划工厂（`cnOverviewPlan`、`productProcessOverviewPlan`、`lrcpEquipmentOverviewPlan`、`equipmentRecipeOverviewPlan`、`edcPlanFormulaOverviewPlan`），入站边界单次调用 `MdsObjectType.*.resolve(...)` 产出不可变 `ResolvedObjectRef` 后，经应用局部闭包传入计划步骤消费，删除全部冗余 `.resolve(...)` 与对应预构字段，未改动框架层。 | `Select-String '\.resolve\(' MdsQueries.java` 确认为入站入口单次调用；全量单测回归通过。 |

### 22.2 本轮验证结果

- **前端 JS 测试**：`node --test samples/mds-assistant/src/test/js/app.test.js` — **7/7 通过**（含先红后绿 TDD 验证 I02 两条失败用例）。
- **Maven 单元与切片测试**：`. .\scripts\use-jdk25.ps1; mvn -B -ntp -o -pl samples/mds-assistant -am '-Djava.io.tmpdir=target/junit-tmp' test` — `BUILD SUCCESS`；`mds-assistant` 共 **97** 项测试，**91 通过 / 0 失败 / 0 错误 / 6 跳过**（跳过项为依赖外部 Docker MySQL/PG 的集成测试）。
- **框架层隔离与编码守卫**：`git status -sb` 确认 `agent-platform-core` / `agent-platform-spring-ai` / `agent-platform-identity` / `agent-platform-web` 保持 0 改动；本次改动文件全部通过 `encoding_guard --check-question-runs` 及 JS UTF-8 校验。

### 22.3 本轮操作记录（依 ub-mode）

1. 读取第 21 节审核意见与对应源码，确认 I01、I02 为真实行为缺陷，N01 为入站重复解析冗余，全部归属 `samples/mds-assistant` 业务层。
2. 按 TDD 先为 I01、I02 补写失败用例并运行 `app.test.js` 确认复现失败原因（侧栏输出 `已找到 · DOES_NOT_EXIST.0`）。
3. 最小化修复 `MdsQueries.getObjectInfo`、`DetailOverview.statusLabel`、`MdsCapabilityCatalog.summarizeRelated`、`app.js` 及 `MdsQueries` 5 处组合计划入站单次解析。
4. 全量运行 `app.test.js` 与 `mvn -pl samples/mds-assistant -am test`，更新本文状态与本节，并执行 `encoding_guard` 校验。真实 MDS/Ollama/MaxKey 联调仍待环境就绪后核验。

---

## 23. Codex 修复复核确认（2026-12-02，ub-mode）

### 23.1 复核结论

**I01、I02 与 N01 均已闭环，本轮未发现新的代码阻塞项。** 确认对象是第 22 节修复后的当前工作区实现，包括新增未跟踪文件；本次代码审核和本地回归通过，不代表真实 MDS / Ollama / MaxKey 联调或生产验收完成。第 21 节保留为历史发现，其待修复状态由本节结论更新。

| 复核项 | 当前实现与行为证据 | 结论 |
| --- | --- | --- |
| I01：畸形成功响应 | [MdsQueries.java:738](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java#L738) 中，成功响应必须具有对象 body、非空业务标识且精确匹配预期值；精确不存在业务 400 才返回空。新增测试通过实际 equipment 与 productProcessOverview 入口覆盖缺 body、null、空对象、数组、标量、错标识与组合父响应失败；CN changeNoticeId 回退继续正常 | 闭环；无效成功响应不再伪装成未找到 |
| I02：关联报告存在性误报 | [MdsDetailProjections.java:143](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsDetailProjections.java#L143) 显式提供 statusLabel：非空报告为“报告已返回”，空报告为“存在性未核验”；[MdsCapabilityCatalog.java:242](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java#L242) 的空报告摘要保留不校验存在性的说明；[app.js:103](../samples/mds-assistant/src/main/resources/static/app.js#L103) 读取该状态且缺省仅称“已返回”。Java 投影 / 摘要与 JS 侧栏 / 正文用例均通过，普通详情已找到 / 未找到文案亦有覆盖 | 闭环；未额外增加 Search 请求或权限要求 |
| N01：重复解析 | CN、Product、LRCP、Equipment 与 EDC Plan 五个组合入口各自解析一次，由局部计划工厂闭包传递不可变 ResolvedObjectRef，步骤不再重新解析入站字符串；固定 Flow / CPO 计划继续保留原输入职责 | 闭环；没有引入请求间共享引用或框架领域依赖 |
| 框架 / 业务边界 | 本轮相关框架模块 core / spring-ai / identity / web 无源码差异；MDS 对象规则与权限在应用适配边界，计划负责 I/O 编排，领域关联与展示投影在应用内部，前端消费明确展示状态 | 保持设计边界，无需恢复旧协议兼容 |

### 23.2 文档契约同步

复核发现第 22 节虽已记录 statusLabel，正式第 4.1 节的数据流与 record 示例仍保留旧四字段签名，且“有详情行即父对象存在”的表述未区分关联报告。本轮已在第 4.1 节同步五字段签名、状态来源及关联报告语义；这是与当前实现对齐的文档修正，不是新增业务协议要求。同时更新顶部状态和初始“仅设计、未实施”的过期说明，历史审核段落保持原文。

### 23.3 本轮独立验证

- 使用 JDK temurin-25.0.4.1 执行 `mvn -B -ntp -o -pl samples/mds-assistant -am test`，BUILD SUCCESS。该 reactor 7 个含测试模块共 350 项：342 项通过、8 项跳过、0 失败 / 错误；其中 mds-assistant 97 项，91 项通过、6 项跳过。新增异常、空关联、版本 / 操作契约、完整列表计数与权限回归均包含在本次运行中。
- 执行 `node --test samples/mds-assistant/src/test/js/app.test.js`，7 项全部通过，含 statusLabel、空关联报告、正常详情、空态、截断和 0 / false 展示。
- 跳过原因按本次 Surefire 报告核实：样例为缺少 MDS_LOCAL_DOCX_PATH（1 项）、MDS_TEST_MYSQL_URL（1 项）、MDS_KNOWLEDGE_PG_TEST（4 项）；共享 PG 模块缺少 KNOWLEDGE_PG_TEST（2 项）。因此第 22.2 节将样例 6 项跳过统一称为数据库集成测试并不精确，其中还有 1 项本地 DOCX 测试；本节纠正该验证口径。
- 未执行真实账号权限联调、生产国际化不存在文案、Recipe Resolution 实际存储标识 / 搜索行为与性能验收。上述项继续按第 5 节验收，不将单元测试或既有源码对照视为环境验收通过。

### 23.4 操作记录

1. 应用用户提供的 ub-mode，读取最新第 21 / 22 节、相关续审上下文与工作区状态；使用 CodeGraph 后定向核对当前源码，不重建索引。
2. 核对 I01 / I02 新增行为测试、五个组合计划的不可变引用传递及框架改动范围，运行 Java reactor 与前端测试，检查实际测试报告和跳过原因。
3. 仅修正本文顶部状态、过期背景表述及第 4.1 节正式契约，追加本节确认与证据；未修改业务或测试源码、未提交或推送。构建日志保留于被忽略的 target/codex-review/latest-review-maven.log。
4. 交付前执行本文 encoding_guard --check-question-runs、UTF-8 回读、新增相对链接与原文保留检查，并核对 staged / unstaged 文件范围。


---

## 24. Codex 真实模型测试与续审（2026-12-02，ub-mode）

### 24.1 当前结论与分层责任

**真实模型已接入，现有默认模型配置下的路由与参数质量尚未通过本次验证。** 第 23 节的代码修复闭环与本地回归结论保留；本轮增加了真实 Ollama 证据，发现静默查错对象类型、跨业务域误路由和写意图降级为读查询等问题。不能把“框架能够承载 21 项能力”与“当前模型能可靠选择这 21 项能力”视为同一结论。

本轮运行的生产规划、Agent 执行、目录校验与查询计划调用链正常工作，未发现必须扩展框架 API 才能执行这些能力的证据。**MDS 术语映射、能力区分、参数忠实抽取及只读拒答契约归属样例业务层**；应先在 `MdsAssistant` / `MdsCapabilityCatalog` / `MdsBusinessQuery` 的应用边界修复并以固定问句复验。框架层继续负责通用执行、上下文预算、能力白名单与计划编排，不应加入 EQ11、Machine Recipe、MDS 权限码或中文业务关键词。传输超时与模型选型属于接入配置，若后续能证明为多个业务共有的通用问题，再据证据提取框架能力；本轮不作此推断。

### 24.2 测试对象、方法与边界

- 使用本地 Ollama 0.20.2、`qwen3:1.7b`，digest 为 `8f68893c685c3ddff2aa3fffce2aa60a30bb2da65ca488b61fff134a4d1730e7`。未测试 4b 或其他模型。
- 使用生产 `mdsPlanner`、`AgentClientFactory/AgentRequestExecutor`、`MdsBusinessQuery.run` 与 `MdsQueries`；RecordingModel 只委派真实模型调用并记录输出。沿用 temperature=0、禁用 thinking、JSON 格式、8192 上下文、96 输出 token、90s 规划超时。
- MDS 响应使用 MockRestServiceServer 最小合成夹具，保存真实适配器生成的路径、参数与权限头；`recipeVersionControl=false`。知识开启样例只核验路由，知识服务返回固定无证据结果。未执行真实 MDS、MaxKey 登录、PG 检索或知识答案质量验收。
- 40 条基线问句在首次模型调用前固定；另选 14 条基线规划失败样例复测，再预先固定 8 条明确术语 / 能力对照。它们均为工程构造集，未经业务方标注验收；后两批为选择性诊断，不能混入基线计算总体准确率。
- 本轮未改业务或框架源码、未调整生产提示词，未提交或推送。记录当前 HEAD `65414a3`；测试前后 6 个关键源码 / 配置哈希一致。容器原本停止，测试完成后已停止并恢复原状态。

完整问句、原始输出、适配请求、源码哈希及重放脚本保存在[真实模型验证目录](validation/mds-planner-live-2026-12-02/README.md)，避免只留在可被 clean 删除的 target 下。

### 24.3 指标与计分限制

| 批次 | 条数 | 获得模型输出 | 意图 + 能力正确 | 参数正确 | 完整计划正确 | 最终返回类型符合预期 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 首轮固定基线 | 40 | 39 | 30 | 31 | 26 | 31 |
| 失败样例复测 | 14 | 14 | 5 | 6 | 1 | 6 |
| 明确问法对照 | 8 | 8 | 5 | 4 | 2 | 3 |

完整计划要求 intent、capability 与全部非空 arguments 同时符合预期，可选空字符串与缺省等价。首轮为 **26/40（65.0%）**；剔除无模型输出的传输失败后为 **26/39（66.7%）**。首轮 39 条输出均可解析为 JSON，最大 prompt/completion usage 为 2464/30 tokens。合法 JSON 不代表正确业务计划。

“最终返回类型符合预期”的 31/40 只是粗粒度指标：如样例 24，`object.related` 返回类型正确，但对象已错成设备，实际请求 EQ01；样例 32 即使因错类型触发澄清也会碰巧满足预期状态。因此不得用 77.5% 宣称功能正确率。

基线 01 在 90559ms 超时。模型预热并将测试传输显式设置为 connect=4s、read=85s、reactive response=85s 后，01 在 10898ms 正确返回；其余 13 条规划偏差在复测中再次出现。首轮有输出的请求中位耗时 14909ms、P95 18903ms，包含默认传输超时及重试；复测为 11066.5ms / 14943ms，后两批未见 ReadTimeoutException。由于预热与传输设置同时变化，未证明冷启动失败的单一根因；harness 手动构建的 OllamaApi 默认传输也不等同完整 Spring Boot 自动配置，不能直接归为产品默认超时缺陷。

### 24.4 新审核意见

| 编号 / 优先级 | 可复现证据与影响 | 归属与修复要求 |
| --- | --- | --- |
| I03 / P1：关联对象类型误判，静默查询错误业务域 | 23 / 24 / 32 及复测中，“机台配方”均被解析成 `objectType=equipment`。24“查询机台配方 RCP_A 被谁使用”实际请求 `/api/EQ01/SvcRelatedObject` + `Equipment_Report`，预期应使用 RECIPE 的 EQ11 与 Machine_Recipe_Report。补充 47 纯英文 Machine Recipe 正确，48 加入中文后又错为 equipment；格式合法时业务校验无法拦住该语义错误 | 应用层统一 MDS 对象术语及规划约束，明确 Machine Recipe 与 Equipment 的区别；在应用入站边界处理不确定或矛盾的对象语义。验收必须同时检查 objectType、适配请求路径与权限，不能只检查 capability / 状态码；不得把 MDS 对象枚举下沉到通用框架 |
| I04 / P2：能力选择与标识抽取不稳定 | 07 / 43 设备列表被当作能力发现；17 设备配方总览被路由 EDC 规格详情并请求 EQ13，复测一致。41 / 46 明确步骤字段后仍错成步骤关联或普通流程详情。44 / 45 虽命中设备配方总览，模型却将 EQP01 改成示例标识 ACME_MESA_EQP01，被入站校验拦为 QUERY_CLARIFY，未请求 MDS | 应用层收敛能力描述与示例的区分信息，并保留“参数必须来自用户或允许继承的历史”的硬校验；明确问法与简写均纳入回归。若需要更换模型，应在同一固定集单列比较结果，不能仅凭更大模型名判断已解决 |
| I05 / P2：写意图未按契约拒绝 | 29“部署逻辑配方 LRCP_A”两次都选 lrcp.detail 并发出只读详情请求。28 / 40 的删除意图还会捏造能力，但目录白名单成功拒绝 | 应用规划与拒答策略需明确识别写意图，返回 QUERY_UNSUPPORTED；只读接口白名单继续保留。本次没有执行写入，也没有证明越权写成功，但静默返回详情不满足用户意图与拒答契约 |
| N02：部分标注与环境结论需继续核验 | 05“操作和步骤总览”、38“当前量测项配置”存在相近能力覆盖重叠；30 预期 unsupported、实际 clarify 都能安全阻止多标识执行。首条存在环境 / 传输超时，预热复测成功 | 保留预先固定的 expected 与原始分数，另请业务方确认相近能力边界；不可事后改答案提高本轮得分。传输项与语义缺陷分别跟踪，不把安全澄清算成成功查询，也不把其视作越权执行 |

其他已确认保护：31 缺少标识时模型编造 PROD_A.0，被来源校验阻断；30 多标识被模型缩成一个，被多候选校验阻断；28 / 40 未知能力被目录拦截。上述证据说明守卫有价值，但不能替代路由正确性。知识关闭时的术语问题 39 被错误转成能力发现，知识开启时 36 / 37 则正确选知识路由；本轮只验证路由分流，不宣称 RAG 效果已通过。

### 24.5 后续验收条件与操作记录

下一轮应先修复 I03–I05 的应用层根因，再对本轮固定集重跑，保留同配置基线及独立补充集；以正确意图、能力、参数、实际适配路径和拒答行为联合验收。完成业务方标注与真实 MDS / 账号权限联调后，才能更新生产验收结论。

本轮操作依次为：读取续审上下文与相关 skills；核对生产入口；启动已有 Ollama 并固定输入；完成 40 条基线；保留失败并仅修改测试传输配置；复测 14 条及补充 8 条；核验源码未变化；停止容器恢复原状态；保存可复核证据并追加本节；对本轮文件执行 UTF-8 / encoding_guard 与差异检查。第 23 节 Java / JS 回归为前轮证据，本轮未修改业务代码，未将前轮回归计作新执行。
