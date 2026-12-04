# MDS 服务能力盘点与 MCP 化建议（2026-12-03）

> **状态**：基于当前本地源码工作区的只读盘点，供 `mds-assistant` 扩展和 MCP 服务架构复核；不是生产实例已启用接口清单，也不是上线验收。源码来自 `D:\work\fa\code\mes\xindao\mycim-mds` 与本仓库 `samples/mds-assistant`。盘点时外部仓 HEAD 为 `5b912e5a1ae995a0b0af2bb136b65d8f4ebd2b9b`，且工作区有未提交/未跟踪改动；本文计数对应当时实际检查的工作区，不应解释为干净 HEAD 的统计或生产部署清单。部署版本及运行时开关仍需联调确认。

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

MDS MCP server 本身不必内嵌 LLM Planner：MCP 客户端发现固定工具并决定调用；服务端每次调用仍按服务端注册表、认证身份和业务授权验证。MCP `tools/list` 返回工具不等于授权，也不能只依赖客户端隐藏工具。`FULL/LEXICAL/HYBRID`、`Recall@K` 和 Prompt 的 `includedIds` 只适用于 `mds-assistant` 同时运行内部 Planner 的场景，不自动适用于远端 MCP 客户端。

目前 `MdsCapabilityCatalog` 定义 Planner 的业务能力描述和字符串参数，不是已经完成的 MCP JSON Schema。core 的 `CapabilityDescription` 目前也不足以充当 schema 出口：其参数描述未带出 `Parameter.format`，且没有结构化输出形状契约。MCP 落地时应在唯一业务能力定义中补齐实际需要的协议无关类型、必填、格式/枚举/长度及必要输出投影约束，由 MCP adapter 转换为 JSON Schema；暴露元数据与执行 scope 必须从同一冻结快照产生，不得维护平行语义/路由注册表。不要预建协议不要求的输出字段。若无需 Web Planner，MCP-only 服务不应为兼容保留内部 LLM 规划和候选路由。

### 4.3 三层责任

| 层 | MDS MCP 服务职责 |
| --- | --- |
| 通用框架 / MCP 适配 | MCP 传输、协议生命周期、通用认证桥接、请求隔离、限时/并发治理；通用能力目录与请求执行约束（如由 Agent 调用能力目录） |
| MDS 应用 | MCP 工具语义与 schema、MDS 对象类型/标识解析、只读操作白名单、显式权限映射、MaxKey/OIDC 身份到 MDS 账号/会话的可信绑定、Utility 注解授权、业务组合计划、结果投影与审计 |
| MDS 服务 | 最终对象级数据可见性与操作权限裁决 |

本仓已有通用 `agent-platform-mcp-adapter` 的 stateless WebMVC 传输和认证/业务凭据桥接；当前 `samples/mds-assistant` 尚未装配为 MDS MCP 服务，其 Web 登录经 `MdsSessions` 取得 MDS 会话的方式与通用 MCP bearer/broker 身份模型不能未经验证直接等同。接入时应优先复用可复用 transport/认证边界，并由业务侧实现经过确认的用户到 MDS 凭据映射；不得退化成共享管理员令牌。

## 5. 重新审视路由复杂度与落地阶段

当前分级路由稿适用于当前 21 项业务能力的 Prompt/候选治理，但它把 Large 主要描述为“多域分派”，没有覆盖“单一 MDS 治理域内有 513 个底层只读交易组合、并逐步扩展业务工具”的场景。修正结论：**单域能力规模、查询计划复杂度和治理域数量是三条正交轴，不用一个 Small/Medium/Large 开关代替。**

1. **目录小且完整可放入预算**：`FULL`，用于保留全部可见业务能力的基线。
2. **业务目录适中**：先用本地 `LEXICAL` 候选选择，不凭底层交易总数直接切换 HYBRID。
3. **大型单域 MCP 业务目录**：先将未筛选 MDS 交易隔离在应用适配白名单外，不将 513 个原始只读 class-transaction 组合直接暴露。按真实需求形成有限的原子业务工具与固定组合工具。只有产品同时保留内部 Planner，且实际工具目录的预算、候选 Recall@K、歧义率或延迟出现问题，才评估元数据分层候选检索；MCP-only 路径按客户端工具发现/调用体验和服务端执行安全评估，不引入 Planner 候选筛选。任何分层都只是候选筛选，不是授权；低置信/歧义可澄清，候选筛选不能缩小对象权限。没有评测证据时不预先增加分类模型、向量数据库或动态规划执行器。
4. **多治理域共享 MCP 入口**：只有出现身份、凭据或授权边界独立的第二治理域后，才设计域分派。MDS 的 74 个对象类和多个模块仍是一个 MDS 服务域，不因模块数就推成多租户/多域联邦。
5. **复杂组合**：继续由业务应用定义固定计划。已有同步 executor 可支撑当前线性依赖；只有出现多业务复用且被真实使用的通用并发、超时、取消或部分结果语义，才抽取对应的框架机制。模型不生成可执行依赖图。

### 分阶段交付

- **Stage 0：建立可靠清单。** 固化只读交易白名单，逐项核验 MDS 版本、权限/Utility 注解、DTO、视图、最大返回量和敏感字段；业务负责人按使用频率与风险确定首批，而不是按代码行数或组合数量选取。
- **Stage 1：MCP 垂直切片。** 选一项单操作能力和一项跨接口组合，接通 MCP 调用身份 → MDS 用户凭据 → 业务权限 → 固定执行计划 → typed projection；验证无凭据/403/超时/父对象缺失/部分关联的实际行为。复用唯一业务目录，不复制 Web 处理器。
- **Stage 2：扩充原子业务工具。** 依据确认的高频只读任务增加每一项能力，保持 ID、参数、对象解析、来源和授权规则可测；每个 tool 都有单操作调用与权限契约测试。
- **Stage 3：扩充有证据的组合工具。** 只为跨接口答案确实不可替代、且顺序与关联规则稳定的问法增加固定 plan；记录下游调用次数上界、批处理上限、短路条件及全单/部分失败策略。
- **Stage 4：按对应入口的证据升级。** 仅内部 Planner 的 Prompt 预算或候选召回持续不达标时，才评估分层 lexical；语义问法缺口经对照证明且数据范围获批后才评估 HYBRID。MCP-only 根据工具发现/调用体验和服务端资源、安全证据决定是否调整已登记工具的分组或 schema，不因工具数本身增加候选路由。共享治理域增加时再评估域分派。任何阶段都不自动开放写交易或模型自由组合。

## 6. MCP 服务验收矩阵

| 维度 | 必须验证 |
| --- | --- |
| 工具目录（MCP 面） | `tools/list` 的工具 ID/说明/参数及必要输出 schema 与启动期冻结的 exposed scope 来自同一能力快照；启动时拒绝 `null`/空白/未登记 ID；空暴露集可表示全部禁用，若部署要求至少一项由业务装配校验。`tools/call` 在协议外层 envelope 解析后、能力专属参数解析/schema 校验前先按 tool ID 校验获准暴露范围，以通用错误拒绝未暴露/未登记能力；获准后再做该工具参数/schema 校验，最后由 executor 复核 scope/业务参数并在校验通过后才取凭据（无参数探测 oracle）；请求处理代码拿不到 raw handler 或目录全量 unscoped executor；不存在动态 URL、class、transaction、权限码或计划图入参 |
| 认证授权（共用执行面） | 未认证请求拒绝；调用人可信身份只能来自服务端认证上下文；MDS 凭据严格绑定该身份；`MPERM_OP_ID` 显式映射且无 `admin` 回落；Utility endpoint 各自授权与错误码映射有效 |
| 数据正确性（共用执行面） | 返回标识与请求一致；生产/建模视图明确；字段投影白名单生效；业务空值、合法缺关联、显式列表截断标志和真实总数准确 |
| 组合完整性（共用执行面） | 每个依赖调用按固定次序执行；真实关联键；父缺失短路；任何子步骤 `401/403`、HTTP 200 包装错误码、超时、`5xx` 或解析异常均整单 fail-closed（不伪装为空关联）；单批上限、整体下游调用数上限与整单截止时间受控 |
| 隔离与资源（共用 / MCP 面） | 并发调用之间无身份/凭据/参数串扰；请求参数与负载上限、每请求/整单超时、下游连接池/并发上限及返回投影体积有界；请求取消语义经验证 |
| MCP 协议与客户端联调（MCP 面） | 在目标 MCP 客户端真实联调 `tools/list`、`tools/call`、参数校验错误、结构化结果、错误对象和超时行为；服务端每次 `tools/call` 均独立校验暴露白名单、schema 与业务授权；结果与错误对象不泄漏 token、会话凭据、权限头或原始未投影对象 |
| 内部 Planner 路由与预算质量（仅保留内部 Planner 时适用） | 使用业务确认黄金集报告候选 Recall@K、目标能力/参数准确、澄清拒绝、端到端结果和延迟；验证模型输入 Token 预算有界、裁剪后 `includedIds` 与实际 Prompt 一致，并单独报告 FULL 是否可装入预算；不将此类指标套用于 MCP-only，也不以 513 个底层交易组合数推断模型质量 |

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
