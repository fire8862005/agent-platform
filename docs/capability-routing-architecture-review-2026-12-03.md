# 业务能力分级路由架构方案审核记录（2026-12-03）

> **状态**：历史 v1–v9 文档审核与 CQ-1/2/3 验收结论保留。2026-12-04 Codex 已独立复测当前打包应用：MCP JSON 错误码、MCP 业务指标及 Web null capability 指标修复均通过本机实机验证，A/B/C 权限与 32 路并发隔离复测通过；9 模块回归共 416 项、8 跳过、0 失败/错误。生产 MCP 身份链、执行前凭据过期竞态、真实模型下 Web/MCP 一致性及三方签收仍未完成，默认关闭、不进入 Stage A。当前以[本轮独立复测](#codex-stage0-protocol-metrics-retest-20261204)及[逐项清单第 5.2 节](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#52-2026-12-04-codex-独立复测与交接当前结论)为准。
> **审阅对象**：[业务能力分级路由架构设计方案（2026-12-03）](capability-routing-architecture-design-2026-12-03.md)

## 首轮结论（针对 v1）

整体方向可行：将候选筛选与权威执行白名单分离，并保持能力发现读取完整目录，是合理的边界。但当前稿对 token 预算、无可靠候选、超时资源治理、Embedding 数据边界及跨域授权上下文的承诺，尚未由接口契约和验收条件充分支撑。建议先补齐下列问题，再决定实施范围；暂不建议按 v1 一次性实现全部三档与所有策略。

## 必须澄清（P1）

### P1-1：候选条目数不能保证上下文 token 预算

**方案位置：**第 9、80、239、364、368 行。

`maxCandidates` 限制的是能力数量，不限制能力描述、参数、路由提示、系统提示词和历史的总 token 数。因此，词法 Top-K 降级也不能单独保证“不超 `ContextBudget`”。当前 6–8 项的 token 估算没有对应的长度上限或实际预算检查。

**建议 Gemini 复核：**是否把 `maxCandidates` 明确定义为数量上限，并另设基于渲染结果的硬 token 预算、固定预留量及超限处置规则？

### P1-2：没有可靠候选时缺少显式拒绝/澄清路径

**方案位置：**第 203–219、286–288、364 行。

`SelectionResult` 没有“无可靠候选”状态。LEXICAL Top-K 可能在所有分数都很低时仍返回候选；GROUPED 对分类成功但选错组也不会触发降级。Planner 因而可能在无关能力中选一个并静默执行，白名单只能阻止未注册能力，不能识别“注册能力选错”。

**建议 Gemini 复核：**是否增加 `NO_MATCH` / `ABSTAIN` 结果和可校准的相关性门槛，并将“无匹配”“路由故障降级”“有效候选”分别定义？无可靠候选时应澄清或拒绝，而不是强行给出 Top-K。

### P1-3：异步任务取消不等于底层阻塞调用已停止

**方案位置：**第 272–281、380–382 行。

方案提出在 2 秒超时后取消异步任务并降级，但底层 Embedding/HTTP 调用未必响应线程中断。单次“阻塞 5 秒、调用方 2 秒返回”的测试无法证明持续超时不会占满线程或队列。

**建议 Gemini 复核：**补充底层连接/读取超时、有限执行器与队列、并发隔离、熔断/冷却，以及连续超时后的资源占用和恢复测试。验收不应只检查调用方是否在 2 秒内收到结果。

### P1-4：跨域接口缺少显式可信执行上下文，降级语义不一致

**方案位置：**第 82、242–259、290–292 行。

`QueryDomainHandler.handle` 只接收问题和历史问题，没有明确的主体、租户、授权范围、请求截止时间或关联信息；方案却要求每个域使用异构凭据，并在获取下游会话租约前选域。凭据不应下沉至 core，但被选域如何在正确调用者身份下解析凭据与执行授权，需要明示。另，第 82 行提到路由异常时词法选域，第 292 行则要求歧义或无匹配时澄清，二者需要统一。

目前 Large 的接口只选择唯一 `QueryDomainHandler`，更接近单域路由；若“联邦”还包含跨域查询，应另行定义 fan-out、部分失败、结果合并和权限策略。

**建议 Gemini 复核：**定义可信请求上下文及域内凭据解析边界；对低置信度、歧义和路由故障采用何种 fail-closed 行为？Large 是单域选择还是跨域联合执行？

### P1-5：Hybrid 的问题向量化数据边界未定义

**方案位置：**第 64、270–280、337–356 行。

Hybrid 会将当前问题（某些路径还会融合历史问题）送入 `EmbeddingModel`。仅配置模型名称不足以保证请求留在本机；问题可能包含业务标识或敏感数据。默认关闭 Hybrid 能避免默认外发，但显式启用时的数据处理边界仍未写明。

**建议 Gemini 复核：**明确允许的服务端点/部署类型、启用开关、可发送的数据范围、租户隔离和日志约束；以测试保证未显式启用时零 Embedding 调用。

## 需要统一或补充验收（P2）

### P2-1：冷启动向量构建与“一次 Embedding 调用”估算不一致

**方案位置：**第 79、270–280、365 行。

首次查询会触发能力目录向量构建，Hybrid 还需要查询向量。方案没有说明目录向量批处理与查询向量是否共用一次模型请求，因此“每请求最多一次 Embedding 调用”及 20–50ms 的描述不能直接代表冷请求。

**建议 Gemini 复核：**区分冷/热路径的请求数与延迟；明确是否启动预热、预热失败对就绪状态的影响，以及首次请求如何降级。

### P2-2：RRF 权重不能保证新话题候选排第一

**方案位置：**第 236–240 行。

按文档的 RRF 公式（`k=60`），设候选 A 在当前问题排名第 1、上下文排名第 10；候选 B 在当前问题排名第 2、上下文排名第 1：

- A：`1/61 + 0.4/70 ≈ 0.02211`
- B：`1/62 + 0.4/61 ≈ 0.02269`

因此，B 仍会排在 A 前面；“当前问题权重为 1.0，所以话题切换时新话题一定排第一”的表述不成立。

**建议 Gemini 复核：**仅对短问句/省略指代启用历史融合，或为当前问题排名增加硬优先级；用追问与显式换话题对照集验证。

### P2-3：`maxCandidates` 是否包含 `pinned` 的语义不一致

**方案位置：**第 78、239、368 行。

“`pinned + Top-K`”可能表示 K 个普通候选之外再加 pinned；而第 239 行把候选总数限制为 `max(maxCandidates, pinnedCount)`，第 368 行又要求 `maxCandidates >= pinnedCount + 1`。需要确定数量口径，否则候选规模和 token 预算估算会不同。

**建议 Gemini 复核：**统一定义为包含 pinned 的总数上限，或明确采用其他口径，并同步到 FULL、降级和配置契约。

### P2-4：量化验证缺少通过门槛，当前题集不宜单独作上线依据

**方案位置：**第 384–392 行；背景证据见 `validation/mds-planner-live-2026-12-02/metadata.json`。

Phase 3 列出了 Recall@8、token、延迟和规划准确率，但没有最低通过线、非劣化标准或回退条件。现有验证元数据将固定基线题集标记为合成问题且未经业务负责人确认；可用作回归材料，但不足以单独代表真实业务分布和标签真值。

**建议 Gemini 复核：**增加业务确认的代表性数据集、误路由/正确澄清判定，以及 Recall、`planPass`、`finalPass`、P95 延迟的明确门槛和失败后的回退标准。单域 MDS 验收也不能单独证明 Large 跨域方案已通过验证。

## 建议的实施收敛

先实现并验证 `FULL` 与零外部依赖的 `LEXICAL`，在业务确认的问题集上检查候选召回、无匹配行为、Prompt token 和端到端结果。若 Hybrid 的收益经实测成立，再接入 Embedding；`GROUPED` 与跨域路由可在出现明确需求及执行上下文契约后另行推进。此项为审核建议，是否采纳由方案复核决定。

## 审核记录

- 依据：设计稿、相关代码定义与调用关系、现有规划验证材料及其元数据。
- 本轮仅审核与记录意见，未修改框架或业务实现，也未运行代码测试。

## v2 二轮复核补充（2026-12-03）

> 本节针对修订稿 v2；首轮各项行号仍指向 v1，仅作为历史审核记录。复核结论：v2 已补齐多项重要契约，但目前不宜将首轮 9 项意见全部标记为“完全闭环”，以下残留项需先修订或明确接受风险。

### V2-1（P1）：发布验收基线与分母不匹配

**方案位置：**设计稿第 17、361–364 行。

可复核的 `docs/validation/mds-planner-live-2026-12-02/summary.json` 记录 `planPass = 26/40（65.0%）`；同目录 `metadata.json` 记载题集为工程侧合成问题、尚未业务签收。当前设计稿把 `FULL` 的 `planPass` 基线写为 `>= 87.5%`，但现有验证目录没有支持该数值的同配置原始结果；若 87.5% 是另一轮“应用层修补”结果，应补充对应数据、源码哈希和判分定义，而不能直接当作已验证的 `FULL` 基线。

同时，固定 `cases.json` 的意图计数为 `BUSINESS_QUERY=32`，不是第 362 行的 33 条。因此 `Recall@8 >= 96%（至少 32/33）` 分母错误。验证 README 还明确指出 `finalPass` 只是最终 capability 或 `Notice.code` 的粗粒度比较，不能作为功能正确率；不应单独用 `finalPass >= 90%` 作验收通过依据。

**建议复核：**先用同一源码、模型 digest、题集与判分规则重新跑 `FULL` 基线；更正业务查询分母，并把实际请求路径、参数、权限头和正确澄清行为作为端到端判据。`finalPass` 可保留为辅助观察值。

### V2-2（P1）：调用者身份字段的安全语义写反

**方案位置：**设计稿第 273–285 行。

`DomainQueryRequest.callerIdentity` 的注释写作“认证层解析出的不可信篡改主体”，与第 285 行“凭此身份换取域内凭据”的安全边界相矛盾。认证层解析结果必须是服务端确认、请求方不能通过请求体覆盖的可信身份；若字段真是不可信值，就不能用于凭据解析。

**建议复核：**改为“认证层解析、不可由调用方篡改的可信主体标识”，并明确拒绝直接使用请求体中的身份字段。

### V2-3（P1）：`SelectionResult` 的状态不变量仅写在注释中

**方案位置：**设计稿第 191–218、302–309 行。

`SelectionResult` record 未定义紧凑构造器，因而类型本身允许 `status=NO_MATCH` 但 `candidateIds` 非空，也允许列表在返回后被外部修改。`hasCandidates()` 只看列表；业务接入又按 `selection.hasCandidates()` 分支。若任一 selector 返回不一致状态，`NO_MATCH` 路径可能重新进入能力渲染和业务规划，破坏“空候选即 fail-closed”的契约。

**建议复核：**构造时对集合做 `List.copyOf`，并强制校验状态、候选数、配置/生效模式及 `fallbackReason` 的组合；关键分支按状态处理，或保证不变量后只使用单一权威判定。

### V2-4（P2）：`FULL` 是否经过硬 token 裁剪存在歧义

**方案位置：**设计稿第 75–81、159–177 行。

`maxCandidates` 明确只适用于非 `FULL` 模式；第 78 行又称 `FullCatalogSelector` 返回全集，第 80 行仅以总窗口 `ContextBudgetAdvisor` 作为 FULL 的预算机制。但第 176 行对所有 `SelectionResult` 为 `MATCHED` 的情况应用 `BudgetedCapabilityPromptRenderer`，而 FULL 返回全集时通常也会是 `MATCHED`。若 renderer 同样裁剪 FULL，FULL 就不再是全量；若不裁剪，则需说明预算器有模式豁免。否则 `FULL vs LEXICAL` 实测的比较对象不清楚。

**建议复核：**明确 FULL 是否必须展示完整目录；如受 `maxCapabilityTokens` 截断，应明确标为预算裁剪基线，并基于实际 `includedIds` 统计结果，不再称为全目录直通。

### V2-5（P2）：Large 契约仍引用未定义类型

**方案位置：**设计稿第 264–290、352–353 行。

文档引用了 `QueryDomainDescriptor`、`SingleDomainQueryRouter` 和 `DomainRouteOutcome`，但没有给出这些类型/接口定义，也没有 `QueryDomainRegistry` 的注册、唯一性、空目录和排序契约。第 353 行称 Stage C 契约已锁定，但当前文本主要定义了请求和 handler，尚不能完整确定 router 的可执行边界。

**建议复核：**若 Stage C 仅预留，明确这些仍是概念性契约；若本轮要锁定契约，则补齐 registry、route outcome 和 router 的最小接口与不变量。

### V2-6（P2）：隐私保证尚未覆盖所有可能的用户文本

**方案位置：**设计稿第 256–260、328–336 行。

v2 已增加端点白名单与业务标识脱敏，但 `QueryTextSanitizer` 描述的主要是业务 ID/代码串。用户问题仍可能包含姓名、联系方式、自由文本中的机密或其他非 ID 敏感信息；配置示例也未展示 `allowed-embedding-hosts` 的来源与校验入口。因此当前定义可约束目标端点及特定标识，不能泛化表述为所有敏感文本均已脱敏。

**建议复核：**明确允许送入 Embedding 的数据分类、端点配置与审计责任；如不能保证文本符合允许范围，应明确拒绝向量化或退化到本地 LEXICAL。

### V2-7（P2）：模式数量边界和向量门槛配置不完整

**方案位置：**设计稿第 77、322–337 行。

FULL 的规模范围写为 `1 ~ 15`，Medium 写为 `15 ~ 80`，15 项重叠；同时 `full-threshold=15` 实际会令 15 项走 FULL。另，第 228 行说明 `minVectorScore` 需按模型校准，但 YAML 没有对应配置项或明确的模型配置映射。

**建议复核：**将规模区间改成不重叠边界（例如 `1–15` 与 `16–80`），并说明向量门槛是可配置值、模型专属值还是固定算法常量。

## v2 二轮结论（历史记录）

首轮问题中，预算渲染、无匹配、阻塞隔离、冷启动和分阶段策略已有实质性回应；跨域身份与 Embedding 隐私仍需措辞/契约完善。上述 V2-1 至 V2-7 闭环前，不建议把 v2 的审核状态写成“全部问题已解决”或据此直接启动完整实施。


## v3 修订映射（历史）

| v2 复核项 | v3 处理 | 当前仍需验证的边界 |
| --- | --- | --- |
| V2-1：基线与题集统计错误，finalPass 口径过宽 | 以可追溯证据改为 26/40、32 条 BUSINESS_QUERY；移除未证实的 87.5% 门槛；区分逐项质量指标与 finalPass | 用同配置评测 FULL 与候选策略；业务确认生产黄金集及门槛 |
| V2-2：callerIdentity 注释安全语义错误 | 不再在当前单域设计中冻结 Large DTO；明确未来主体必须来自认证可信链，不能信任请求体身份 | 第二真实业务域出现后，根据实际身份模型定义类型和凭据解析边界 |
| V2-3：SelectionResult 可表达非法状态 | 明确不可变集合、构造期状态/候选/模式/原因不变量；业务按状态分支 | 实现时需用构造器测试和调用链测试验证不变量 |
| V2-4：FULL 与预算裁剪冲突 | FULL 完整渲染或显式失败；AUTO 可按配置选已启用的中型策略，不把部分目录冒称 FULL | 目标模型 TokenEstimator 和能力段预算需在适配层实测 |
| V2-5：Large 类型未定义但称契约锁定 | 移除当前未验证的 registry/router/outcome 接口承诺；延期到真实多域需求 | 第二域与共享入口需求尚未出现，不应预先实现 |
| V2-6：标识脱敏不足以覆盖任意敏感文本 | 不再宣称通用 Sanitizer 可全面脱敏；业务负责输入准入/投影，适配层验证批准端点，失败拒绝向量化并回退 | 各业务需定义数据分类、可发送字段、授权和审计责任 |
| V2-7：规模区间重叠、向量阈值无配置口径 | 删除机械重叠数量分档；阈值绑定具体模型/语料并要求显式校准 | 没有校准值时不得启用 HYBRID |

## v4 修订映射（历史）

当时审阅对象为设计稿 v4 与 [MDS 能力盘点](mds-service-capability-inventory-2026-12-03.md)，以下保留为历史记录：

| 复核点 | 文档依据/结论 | 仍需复核的边界 |
| --- | --- | --- |
| MDS 原始规模 | 722 个生产 `@ServiceDefinition` 实现声明展开为 1,424 个 class-transaction 组合；显式只读交易清单为 513 个；Utility 有 22 个控制器和 146 个方法映射声明 | 统计范围来自本地外部仓；确认只读白名单分类及部署版本差异，不能把静态声明等同运行时可达接口 |
| 助手业务能力 | 当前源码目录有 21 项：13 项单服务/单业务、7 项固定组合、1 项横向通用；7 个固定计划有 15 个静态步骤节点 | 源码注册不等于生产上线；确认业务能力与底层交易的统计口径 |
| 组合能力规模 | 组合按业务意图、参数、关联键、授权与失败语义预定义；当前维护数为 7，不按任意交易排列推算 | 每个组合是否具有调用上限、短路、403、缺关联、超时和结果完整性契约 |
| 大型单域 | MDS 单域目录与多治理域共享入口分开；原始交易多不自动触发多域路由 | 候选分层/HYBRID 仅在保留内部 Planner 且实测需要时评估；MCP-only 按工具发现和服务端安全评估 |
| MCP 边界 | MCP schema 映射业务目录；模型不直接指定底层 class、transaction、URL、权限码或组合计划图；多入口共用唯一执行服务 | OIDC/MaxKey 主体映射、MDS 用户会话、显式权限和 Utility 注解授权是否在目标部署可实现，且无共享管理员身份 |
| MCP 与 Planner 路径 | MCP-only 是客户端选择固定工具、服务端验证调用；FULL/LEXICAL/HYBRID 仅适用于应用保留内部 LLM Planner。MCP schema 需业务侧类型化并与同一能力 ID/handler 绑定 | `MdsCapabilityCatalog` 当前描述是否足以生成目标 MCP JSON Schema；若 Web/MCP 共存，工具注册、身份授权、凭据传递和下游适配是否真正复用而非复制 |

并继续复核 v3 的通用契约：

1. core、Spring AI、MCP adapter 与 MDS 应用的职责边界是否可执行，MDS 业务规则是否留在业务侧；
2. 是否只有一份权威目录与执行服务，没有绕过白名单的兼容旁路；
3. 是否将 MCP 工具发现与内部 Planner 候选路由分开；无内部 Planner 时不引入候选检索，保留时 FULL/LEXICAL/HYBRID 是否由目录预算或评测证据驱动；
4. Planner 的 FULL、Token 预算、请求白名单、NO_MATCH 和延迟凭据获取顺序是否存在歧义或绕过路径；
5. 验收数字是否可追溯，生产门槛是否仍需业务黄金集与 MDS 实例联调确认。


## v5 复核清单（历史输入）

当时审阅对象为设计稿 v5 与 [MDS 能力盘点](mds-service-capability-inventory-2026-12-03.md)，复核输入边界如下：

1. MCP-only 是否只依赖服务端登记工具、参数 schema、认证主体和业务授权，不要求内部 Planner、FULL/LEXICAL/HYBRID、Prompt Token 预算、Recall@K、includedIds 或 NO_MATCH。
2. 若 Web 聊天保留内部 Planner，其候选状态、FULL 对照、Token 预算、HYBRID 数据准入与故障退化是否只约束该入口；并存时是否最终复用同一业务目录、授权及执行服务。
3. 验收是否明确分为共用业务执行约束、MCP 协议/工具调用验收、Planner-only 路由质量验收；MCP 服务端是否仍逐次校验 tool ID、schema、可信主体和对象权限。
4. MDS 盘点中的 722 / 1,424 / 513 / 74 / 22 / 146 与助手目录 21 / 7 / 15 的计数口径是否清楚，且没有把源码声明推断成部署可用或建议 MCP 工具数。
5. 业务组合是否仅按有明确意图、关联键、调用上限、授权及失败语义的固定计划提供；没有把底层交易排列扩成任意模型计划。
6. 框架层与业务层边界、不做兼容双轨、不同场景采用不同架构复杂度等原则是否在清单、实现阶段及验收项中保持一致。

---

## v5 独立技术复核结论与 v6 修订映射（Gemini，2026-12-03，待 Codex 复核）

> **复核声明**：本节严格基于三份受审文档（[MDS 服务能力盘点](mds-service-capability-inventory-2026-12-03.md)、设计稿 v5 及本复核记录）做独立逻辑、契约与统计口径核查，未声称对三份文档之外的外部/本地源码、验证原始日志或目标生产环境做过额外核验。

### 1. 总体结论：**有条件通过（Conditional Pass）**

- **主架构成立（无 P0 缺陷）**：v5 与盘点稿已清晰区分 MDS 底层实现规模（`722` 个 `@ServiceDefinition` / `1,424` 个注册组合 / `513` 个显式只读组合 / Utility `22` 控制器与 `146` 映射声明）与业务工具目录（`21` 项业务能力 / `7` 个固定组合 / `15` 个静态步骤），否定了按 `class × transaction` 自动导出工具、模型动态生成计划图、兼容双轨及管理员凭据回退；同时将 `FULL/LEXICAL/HYBRID`、Prompt Token 预算、`includedIds`、`NO_MATCH`、`Recall@K` 收敛到保留内部 Planner 的场景。
- **须先闭环 4 项 P1 契约矛盾与 3 项 P2 口径偏差（已同步落入 v6 与盘点稿，供 Codex 复核）**：涉及 `BusinessQueryCatalog.execute` 请求级白名单接口冲突、`SelectionResult` 降级构造不变量冲突、`MdsBusinessQuery` 模型前后护栏顺序及 `NO_MATCH` 顶层非业务意图路由、组合查询“业务缺关联”与“子步骤异常/超限”的 fail-closed 切分，以及盘点稿验收矩阵残留 Planner 指标与重复行。
- **生产扩量仍以 Stage 0 实机联调为前提**：无状态 MCP 认证主体到 MDS 每用户会话/凭据映射、`MPERM_OP_ID` 与视图绑定、Utility 各端点权限与错误包格式均属待验证生产风险。

### 2. P0 / P1 / P2 问题表与 v6 落地位置

#### P0（阻断性架构方向或根本安全失守）

**未发现。**

#### P1（契约自相矛盾或关键执行/安全边界缺口）

| 编号 | v5 原位置与片段 | 问题与影响 | v6 落地修订 |
| --- | --- | --- | --- |
| **P1-1** | 设计稿 v5 §4.1 vs §2 / §4.2 / §5.2：§4.1 仅定义 `execute(Plan, Supplier<C>)` 并让 `MdsBusinessQuery` 自行校验 `includedIds`；§4.2 与 §5.2 仍要求把 `RenderedCandidates` 传给目录唯一 `execute` 由框架强校验 | 接口签名与职责自相矛盾：按 §4.1 实现会使请求级白名单退化为业务约定、`RenderedCandidates` 包级私有构造失效；按 §4.2/§5.2 实现则迫使无渲染器的 MCP-only 伪造 `RenderedCandidates` | 在设计稿 v6 §4.1 明确拆分 `execute(Plan, RenderedCandidates, Supplier<C>)`（Planner 专用，`core` 强校验 `includedIds`）与 `execute(Plan, Supplier<C>)`（已完成显式暴露白名单与 JSON Schema 校验的适配入口），同步统一 §2、§3.2、§4.2、§5.2 |
| **P1-2** | 设计稿 v5 §4.3：“`configuredMode` 为 `FULL / LEXICAL / HYBRID` 时，`effectiveMode` 必须相同…降级状态 `effectiveMode` 必须是实际安全回退策略” | 未将“`effectiveMode` 相同”限定在非降级状态，导致 `HYBRID` 受控回退至 `effectiveMode = LEXICAL` 时必然触发构造器校验异常，破坏安全退化契约 | 在设计稿 v6 §4.3 按状态分支定义不变量：`effectiveMode != AUTO`；非降级状态 `fallbackReason == null` 且显式模式相等、`AUTO` 解析为 `FULL/LEXICAL`；降级状态仅允许 `HYBRID -> LEXICAL` 且 `fallbackReason != null` |
| **P1-3** | 设计稿 v5 §5.2：第 2 步将写操作拒绝与对象/标识规则整体前移至调用模型前；第 3–4 步未闭合 `NO_MATCH` 时顶层非业务意图路由 | 对象/标识校验及“写请求 vs `object.related` 影响面 / 模型将写请求误改为 `lrcp.detail`”依赖模型输出的 `Proposal`；删除模型后复核会放过写转读误路由，而 `NO_MATCH` 直接阻断规划则会误伤 `assistant.capabilities` 与 `knowledge.qa` | 在设计稿 v6 §5.2 拆清模型前后职责：模型前仅做认证确认与无歧义纯写快拒；`NO_MATCH` 禁止进入 `BUSINESS_QUERY` 执行链，仅允许零业务候选下判定能力发现/知识问答/澄清拒绝；模型返回 `Proposal` 后强制保留只读复核、意图绑定与对象/标识校验 |
| **P1-4** | 盘点稿 §3 第 81 行 & 设计稿 v5 §6.2 第 2 条 / §8 第 7 条：混用“部分关联结果”与“组合部分失败 fail-closed”，缺少整单超时与超批量上限规则 | 若将第 2/3 步超时、`5xx`、HTTP 200 包装的权限/会话错误或超批量上限误归为“未查到关联记录”，会向用户返回残缺概览而非失败关闭 | 在盘点稿 §3 与设计稿 v6 §6.2 明确：仅父不存在短路或下游正常成功但部分被引用对象不存在可投影缺项；任何子步骤 `401/403`、HTTP 200 错误包、超时、`5xx`、解析失败或无显式截断契约的超批量上限均整单 fail-closed，并要求声明调用数上限、单批上限与整单 deadline |

#### P2（口径遗漏、验收矩阵混入 Planner 指标或版本状态滞后）

| 编号 | 原位置与片段 | 问题与影响 | v6 落地修订 |
| --- | --- | --- | --- |
| **P2-1** | 盘点稿 §6 MCP 服务验收矩阵（原第 140、144、145、147 行） | 1) 无条件 MCP 资源行混入 Planner 专属的“模型输入预算有界”；2) “与唯一业务目录一致”未体现 Stage 1/A 仅暴露获准子集且未暴露项在 `tools/call` 也须拒绝；3) 第 145、147 两行协议验收高度重复 | 已更新盘点稿 §6：将 Token 预算移入 `内部 Planner 路由与预算质量（仅保留内部 Planner 时适用）`，MCP 资源改为参数/负载/下游超时并发/投影体积有界，明确暴露子集与 `tools/call` 拒绝口径，合并重复协议行 |
| **P2-2** | 设计稿 v5 §1.1 第 24 行 & §2 第 32 行 | 1) §1.1 转引 `722/1,424/513/22/146` 时遗漏外部 MDS 仓存在未提交/未跟踪改动的前提；2) §2 单向依赖写成单链 `业务应用 -> spring-ai -> core`，漏掉 `mcp-adapter` 并暗示 MCP-only 需依赖 `spring-ai` | 已更新设计稿 v6 §1.1（补注外部脏工作区非干净 `HEAD` 或生产结论）与 §2（拆分为 Planner 走 `spring-ai`、MCP 走 `mcp-adapter` 并汇聚于 `core` 的两条单向依赖链） |
| **P2-3** | 本复核记录顶部第 3 行状态说明 | 正文已到 v5 复核清单，顶部状态栏仍停留在 v4 | 已同步更新顶部状态栏至 v5 复核完成 / 设计稿 v6 待 Codex 复核 |

### 3. 值得保留的设计 vs 建议删除、简化或延后的内容

- **值得保留**：底层 `class × transaction` 矩阵与业务工具目录解耦；单域规模、组合复杂度、治理域数量三轴正交；MCP-only 与内部 Planner 路径分离且多入口共享唯一权威能力定义与下游执行链；固定顺序组合计划 + 白名单通过后延迟获取凭据；剔除无依据的 `87.5%` / `33` 分母并保留 `26/40`、`BUSINESS_QUERY = 32` 可追溯工程基线。
- **禁止建设（维持删除结论）**：通用工作流 / DAG 并行编排 / 部分成功补偿引擎；接受动态 URL、`classId`、`transactionId`、`MPERM_OP_ID` 或计划图的透传工具。
- **明确延后（无实证不编码）**：
  1. **MCP-only 场景**：不实施设计稿 §3、§4.2、§4.3、§4.4、§5.2、§5.3 的全部内部 Planner 候选路由、预算渲染与配置。
  2. **保留内部 Planner 场景的首期（Stage B1）**：仅实施零外部依赖的 `FULL` + 扁平 `LEXICAL` + 预算渲染白名单；**延后 `HYBRID` 向量检索实现、Embedding 索引/资源池/熔断及 `mds.planner.routing.embedding.*` 落地**（现有 `26/40` 是在 21 项全量入 Prompt 即候选召回 100% 下测得，尚无词法召回缺口或向量净收益证据，须待黄金集证明词法缺口并获敏感数据审批后再启动）。
  3. **元数据分层候选检索与 `Large` 多治理域分派**：继续延后至对应实测退化或第二独立治理域真实出现。

### 4. 仍需业务方、MDS 部署或安全团队确认的事项（均标记“待验证”）

1. **MCP 主体到 MDS 用户会话的可信桥接（Stage 0 首要阻塞项，待验证）**：无状态 OIDC/MaxKey bearer 如何无管理员回退地换取每用户 MDS 短期会话/凭据（含过期、吊销、并发刷新与审计），不能直接假设等同现有 Web `MdsSessions`。
2. **`/api` 的 `MPERM_OP_ID` 与 Utility 异构权限（待验证）**：目标 MDS 部署版本实际启用的服务定义、服务端对 `MPERM_OP_ID` 与 `classId/transactionId` 绑定的校验严格度、Utility 各只读端点的 `@PreAuthorize`/会话/参数鉴权，以及无权限/会话失效时返回标准 `401/403` 还是 HTTP 200 业务错误包。
3. **暴露范围、视图语义与字段投影白名单（待验证）**：首批获准 MCP 工具清单（如 `DEPLOY_CHECK` 是否排除）、生产/建模视图开关（如 `recipeVersionControl`）、敏感字段剔除规则，以及组合查询的生产批量分布、单批上限与超限策略。
4. **内部 Planner 黄金集、消融归因与阈值校准（仅保留 Planner 时，待验证）**：业务签收黄金集与上线门槛；候选缩减对 `planPass` 和 `11s ~ 19s` 延迟的真实因果收益（同配置消融待验证）；目标模型 `TokenEstimator`、`max-candidates`、`max-capability-tokens` 及相关性阈值校准。

### 5. 问题性质三分法边界

- **文档逻辑问题**：上述 P1-1 ～ P1-4、P2-1 ～ P2-3 属于受审文档内部或跨文档契约/口径问题，已在 v6 与盘点稿直接修正。
- **源码统计问题**：盘点稿内部算术一致（`513`、`21 = 13 + 7 + 1`、`15` 步），但外部 MDS 仓盘点基于含未提交/未跟踪改动的工作区，且 Utility `146` 尚未筛出只读子集数；故统计仅代表当时静态工作区估算，不声称为干净 `HEAD` 快照或可暴露工具数。
- **生产环境未知**：第 4 小节所列部署版本、会话映射、权限裁决、DTO 敏感字段与黄金集门槛均属客观待验证项，不判为文档事实错误，但在实机/实测闭环前必须维持 fail-closed 门控。


## Codex 源码交叉复核补充（2026-12-03，针对 v6）

Gemini 的 v6 结论明确限定为三份文档内的逻辑、契约与统计口径复核；以下是另外执行的本地源码交叉检查，不应归入 Gemini 已核验范围。

### C1（P1）：raw handler 与目录级无 scope execute 使请求白名单无法强制

- **源码位置**：`agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java` 的公共 `capabilities()` 返回 `List<Capability<C>>`；`Capability` 是含公共 `handler()` accessor 的 record。该类另有目录级 `execute(Plan, Supplier<C>)`，虽会校验登记 ID 与参数格式，但没有 Planner 候选 scope 或 MCP 获准暴露 scope。
- **已核实调用**：`samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java` 当前通过 `catalog.capabilities()` 组装能力列表（约第 72 行）并在 `requiresIdent` 中读取原始定义（约第 258 行）。仓库内这是已用的公开 API，不是纯假设。
- **影响**：拥有 catalog 引用的应用组件可直接取出 handler 并调用，从而绕过目录参数和 scope 校验；若走现有目录级 `execute`，参数格式仍会校验，但任一已登记 ID 均可执行，无法落实 Planner 请求候选或 MCP 获准暴露子集。该缺口是应用内执行边界问题；现有证据不证明未认证外部请求可直接利用，但也不足以宣称该边界不可绕过。
- **建议契约**：按架构稿 §4.1 拆分启动装配与运行期执行：启动装配仅持有 catalog，并向 Planner 组件注入要求每次传入可信 `RenderedCandidates` 的 Planner executor；向 MCP 组件注入由不可变获准 ID 子集绑定的 exposed executor 与同源 schema。移除请求路径可访问的 raw handler accessor 与目录全量 unscoped execute；描述快照只含 metadata。所有执行路径均先校验各自 scope 与参数，再解析 credential。该约束用于防止应用处理路径意外绕过，不应表述为抵御任意可信应用代码的进程内沙箱。
- **状态**：架构稿 v7 已记录目标契约；本轮没有改 Java。接入 MCP 或宣称白名单不可绕过前，必须实施封装并增加行为测试：未暴露能力在 MCP call 被拒、Planner 未入选 ID 被拒、参数不合法时 credential supplier 和 handler 均未调用，运行时调用方无法取得 raw handler。

### 复核结论

Gemini 针对 v5 文档指出的 4 项 P1 与 3 项 P2 修订整体方向合理；不过本次代码交叉复核新增 C1（P1），因此 v6 不应标为“执行边界已完全闭环”。修订稿 v7 已将启动装配与 Planner/MCP 两类 scoped executor 的职责拆开，当前待 Gemini 对 v7 再复核；在对应 Java 改动和行为测试完成前，整体结论维持**有条件通过（仅设计方向）**，MCP 实施门槛尚未满足。C1 是应用内执行边界缺口，不代表已发现未认证外部利用路径。Stage 0 还须落实组合整单 deadline 的真实传递/预算验证，不可只验证外层调用方提前超时。

---

## Gemini 对 v7 的源码复核结论与 v8 修订补充（2026-12-03）

> **复核依据**：除四份更新文档外，本轮使用 `codegraph_explore` 与定向只读核验了本仓 `BusinessQueryCatalog.java`、`BusinessQueryPlanExecutor.java`、`MdsCapabilityCatalog.java`、`MdsBusinessQuery.java` 及 `McpSpringSecurityConfiguration.java`（未扫描外部 `mycim-mds` 仓，未做生产联调，未修改 Java 实现）。

### 1. 总体结论：**有条件通过（仅设计方向，v8 契约已收敛，仍须完成 C1 与 Stage 0 代码/实机门槛）**

1. **高度认同 v7 的核心改进**：
   - Codex 通过源码核验指出的 **C1（P1）** 完全属实（已核实 `BusinessQueryCatalog.java:27,47,75-76` 与 `MdsBusinessQuery.java:72,258`）。
   - v7 将 `BusinessQueryCatalog` 限定在可信启动装配持有、向运行期分别注入 `PlannerBusinessQueryExecutor` 与 `ScopedBusinessQueryExecutor`、移除目录全量 unscoped execute 的方案，明显强于 v6 的同对象双重载，是在 Java 类型边界内落地的正确收口方向。
   - **“应用内执行边界缺口”与“未认证外部利用”区分准确克制**：C1 防御的是应用内请求处理代码、重构或新增入口意外绕过 Planner `includedIds` / MCP 暴露子集，而非 JVM 进程内沙箱；且本仓 `McpSpringSecurityConfiguration.java:79-96`（OAuth2 Resource Server + `SCOPE_mcp.invoke` + `anyRequest().denyAll()`）与 Web `/api/**` 登录/CSRF 保护表明当前证据不指向未认证外部直接利用。但在 C1 封装与测试落地前，不能宣称执行白名单不可绕过。
2. **本轮新发现 2 项 P1 契约/封装缺口与 1 项 P2 跨文档缺口（均已同步修正至 v8 及对应文档）**：

| 编号 | 级别 | 位置与实证 | 问题与影响 | v8 修订落点 |
| --- | --- | --- | --- | --- |
| **V7-1** | **P1** | 设计稿 v7 §4.1（原第 109 行）vs §5.2（原第 223 行） | §4.1 要求“在目录构建时一次性装配所有能力（包括 `assistant.capabilities`）”，而 §5.2 明确要求 `assistant.capabilities` 不进入 `includedIds`、不经候选筛选、不取 MDS 凭据。两者冲突会导致：① `MdsBusinessQuery` 仅持 `PlannerBusinessQueryExecutor` 时无法执行 `assistant.capabilities`（运行期死锁）；② `BusinessQueryCatalog.descriptions()` 混入第 22 项元意图，污染 21 项业务候选筛选与 MCP 暴露范围 | 设计稿 v8 §4.1 & §8：`BusinessQueryCatalog` 仅注册 21 项 MDS 业务查询能力；`assistant.capabilities`（`CAPABILITY_DISCOVERY`）保留为 `MdsBusinessQuery` 顶层元意图，直接读取启动注入的不可变 `CapabilityDescription` 快照生成结果，彻底消除复制 `catalog.capabilities()` 的根因 |
| **V7-2** | **P1** | 源码 `MdsCapabilityCatalog.java:254-293`、`MdsBusinessQuery.java:42` & 设计稿 v7 §4.1 / 复核记录 C1 | 1) **业务侧同步泄漏面**：C1 仅点名 `core` 的 `BusinessQueryCatalog.capabilities()`/`Capability.handler()`，但 `MdsCapabilityCatalog.Registry`/`Spec` 当前同样向 `MdsBusinessQuery` 暴露 `registry.catalog()` 与含 `handler` 的 `Spec.capability()`；单改 `core` 而不收口业务侧运行期视图仍会留泄漏路径（注：`MdsBusinessQuery.requiresIdent` 仅需 `CapabilityDescription.parameters()` 即可完成）；<br>2) **MCP 固定暴露子集与 scope 校验顺序缺细则**：未规定 `exposedExecutor` 对 `null`/空集/未登记或空白 ID 的启动期 fail-fast 与防御性冻结、`tools/list` 与 `exposedExecutor` 的同源防漂移，以及两类执行器须“scope 先于参数校验（zero-oracle）”并拒绝 `rendered == null` / 空 `includedIds` | 设计稿 v8 §4.1、§8，指南第 5 行，盘点稿 §6：要求业务侧运行期仅注入不含 handler 的只读元数据视图；为 `ScopedBusinessQueryExecutor` 增加 `descriptions()` 同源出口并规定 `exposedExecutor` 启动期 fail-fast + 不可变冻结；明确执行顺序为 `scope/登记校验 -> 参数校验 -> credential.get() -> handler`，补齐 C1 完整 4 类行为测试门槛 |
| **V7-3** | **P2** | `mds-assistant-capability-guide.md` `## 组合查询`（原第 61–67 行） | 开发者扩展指南仍只写“缺失关联留空”，未同步 v6/v7 的 P1-4 规则（子步骤 `401/403`、HTTP 200 错误包、超时、`5xx`、无截断契约的超批量上限整单 fail-closed 及整单 deadline 约束），易致新增组合实现偏离设计契约 | 已同步更新 `mds-assistant-capability-guide.md` 顶部警示与 `## 组合查询` 第 1、3、5 步 |

### 2. 针对五项重点核查的明确结论

1. **启动装配与运行期执行器边界**：v7→v8 契约成立，前提是 **框架侧（`BusinessQueryCatalog`）与业务侧（`MdsCapabilityCatalog` 运行期元数据视图）同步收口**，且 `assistant.capabilities` 不装入 `BusinessQueryCatalog`。
2. **Planner 的 `RenderedCandidates` scope**：`PlannerBusinessQueryExecutor` 强制必传框架同包构造的 `RenderedCandidates`，且须对 `rendered == null`、空 `includedIds` 及不在 `includedIds` 的能力在参数校验与 `credential.get()` 之前直接拒绝。
3. **MCP 固定暴露子集**：`exposedExecutor(Set<String>)` 在启动装配期 fail-fast 校验并不可变冻结，通过 `ScopedBusinessQueryExecutor.descriptions()` 与 `tools/list` 保持单一冻结来源，防止暴露清单与执行白名单漂移。
4. **C1 的测试门槛（收紧为 4 组必测行为断言）**：
   - **Scope 先于参数校验（zero-oracle）**：对已登记但未暴露（MCP）或未入选（Planner）的能力传入缺参/错参，必须在 scope 层以通用不支持错误拒绝（不得返回参数校验错误），且 `credential.get()` 与 `handler` 调用均为 0；
   - **空/null 与非法参数**：`rendered == null`、空 `includedIds`、缺失必填参数或格式/多余参数非法时，`credential.get()` 与 `handler` 均为 0；
   - **装配期 fail-fast 与不可变性**：`exposedExecutor` 拒绝 `null`/空集合/含未登记或空白 ID；事后修改外部 `Set` 不影响执行器；跨包无法构造 `RenderedCandidates` 且 `includedIds()` 不可变；
   - **双侧无泄漏**：运行期请求处理组件（`MdsBusinessQuery` 与未来 MCP handler）无法从 `core` 或 `MdsCapabilityCatalog` 取得原始 `BusinessQueryCatalog`、`Capability` 或 raw `handler`。
5. **“应用内执行边界缺口”与“未认证外部利用”的区分 + 组合 deadline 源码印证**：完全维持 C1 属于**应用内执行边界缺口**（非未认证外部利用、非进程内沙箱）的准确表述；另经 `codegraph_explore` 核实 `BusinessQueryPlanExecutor.java:18-31` 的 `StepContext` 当前尚未承载整单 deadline/剩余超时预算，印证了 Codex 提出的 Stage 0 组合 deadline 真实传递与预算验证要求，已同步标注在设计稿 v8 §8 与能力扩展指南中。

## Codex 对 v8 的源码交叉复核（2026-12-03，v9 修订，待 Gemini 复核）

复核范围为 v8 架构稿、MCP 盘点矩阵、能力指南及本仓当前 `BusinessQueryCatalog.java`、`MdsCapabilityCatalog.java`、`MdsBusinessQuery.java`。Gemini v8 对 `assistant.capabilities` 脱离业务查询目录、业务侧 raw catalog/Capability 一并收口，以及 scoped executor 启动期冻结的修正方向成立；以下两点仍需明确。

### V8-1（P1）：MCP 暴露范围检查与 schema 校验的先后次序未闭合

- v8 §4.1 同时要求 MCP adapter 先校验 JSON Schema、executor 内部先校验 scope；若 adapter 先做能力专属参数解析/校验，再调用 executor，则“未暴露 tool ID 先以通用错误拒绝、不泄漏参数错误”的 zero-oracle 不变量无法由 executor 单独保证。
- 应在 MCP 分发入口先按 tool ID 对照不可变 exposed scope；未知/未暴露 ID 先以通用不支持错误拒绝。协议外层 MCP envelope 可以先由传输层解析；只有 ID 获准后才做该能力的参数解析或 schema/业务校验；随后 exposed executor 再独立校验 scope、登记与业务参数，并在全部通过后解析 credential、调用 handler。
- 该次序仅防止不同业务路径泄漏参数校验信息，不等同进程内安全隔离。

### V8-2（P1）：MCP schema 的同源描述契约信息不足

- 当前 `BusinessQueryCatalog.CapabilityDescription` 只含 ID、说明、路由提示和参数描述；`ParameterDescription` 只有 name/description/required，也缺输入类型及可移植约束模型。原始 `Parameter` 虽有 `format` 正则，但 `descriptions()` 构造快照时丢弃该约束；即使保留 Java `Pattern`，也不能假定任意正则可无损映射为 JSON Schema。`AgentQueryResult<?>` 也未提供结构化输出 schema 契约。
- 因此 `ScopedBusinessQueryExecutor.descriptions()` 当前不足以生成 v8 所要求的类型化输入 schema/约束与结构化输出描述。若另在 MCP tool 注册表手写 schema，会形成可漂移的第二份业务定义。
- 建议在唯一业务能力定义中提供协议无关、不可变且不含 handler 的输入约束及必要输出投影描述，由 MCP adapter 单向映射为协议 schema；描述快照与 executor scope 在同一启动装配快照生成。若具体 MCP 协议不要求输出 schema，则只声明实际需要的输出契约，不预建未使用字段。

### V8-3（P2）：空 MCP 暴露集被错误提升为框架级启动失败

- 空 exposed scope 可以是显式关闭所有工具的安全配置，不会削弱白名单；一概 fail-fast 会把某个部署的“至少一个工具”业务要求固化成框架普遍约束。
- 允许空集合形成空 `descriptions()` 与拒绝所有调用的 executor。若某 MDS 部署规定必须至少暴露一个工具，由业务装配配置校验该部署策略；`null`、空白 ID 或未登记 ID 仍应无条件 fail-fast。

### 测试类型说明（v9）

v8 将四类门槛统称“行为测试”不够准确：scope 优先、参数拒绝、空 scope 等验证用运行时行为测试；构造器可见性、不可变描述和业务依赖图不含 raw catalog/handler 应用编译/API 或架构测试验证，不应声称由普通行为测试证明。

### v9 复核结论

v8 的主要收敛方向合理，但两项 P1 契约缺口使 MCP schema/zero-oracle 边界尚不能称为完整闭环；空暴露集也不宜作为框架统一启动失败。架构稿 v9 已补充分发顺序、中性 schema 元数据和按部署决定空 scope 的策略，并区分运行行为与 API 边界验证，**Java 尚未修改**；仍需与 C1 双侧封装、测试及组合 deadline 真实传递一并作为实现门槛。

---

## Gemini 对 v9 的终核结论（2026-12-03）

### 1. 总体结论：**设计契约通过并冻结（无新增 P0/P1/P2 文档缺陷）；工程实现与生产联调维持待验证**

- Codex 在 v9 中提出的 **V8-1（P1）**、**V8-2（P1）**、**V8-3（P2）** 及**测试类型拆分**均准确且与本仓现状一致，四份文档（设计稿 v9、本复核记录、盘点稿、能力扩展指南）表述已全部同步，无残留契约冲突。
- **不再升版 v10**：设计文档层评审至此收敛，直接作为下一阶段 C1 Java 封装与 Stage 0 垂直切片的实施契约基线；但**不得**将设计契约冻结误读为代码实现或生产环境已通过验收。

### 2. 四项重点确认

1. **V8-1 校验顺序（接受）**：确认 `协议外层 MCP envelope 解析 → tool ID 暴露 scope 检查（未知/未暴露以通用不支持错误拒绝）→ 能力专属参数解析/JSON Schema 校验 → ScopedBusinessQueryExecutor 独立复核 scope/登记与业务参数 → credential.get() → handler` 的顺序完全闭合 zero-oracle 边界。实施时优先复用 MCP server 仅注册冻结暴露子集工具的原生分发机制（自然在单工具参数/schema 校验前拒绝未知或未暴露 tool ID），并在工具 handler 内经 `ScopedBusinessQueryExecutor` 二次复核，不额外堆叠自定义分发中间件。
2. **V8-2 schema 元数据补齐方式（接受）**：确认当前 `CapabilityDescription`/`ParameterDescription` 丢弃 `Parameter.format` 且无输出契约，不能直接充当 MCP JSON Schema 来源；完全赞同在唯一业务能力定义中维护协议无关、不可变且不含 handler 的输入约束与必要输出投影描述（不假定任意 Java `Pattern` 可无损映射为 JSON Schema，也不预建协议未要求的输出字段），由 MCP adapter 单向映射为协议 schema。实施时须确保 `ScopedBusinessQueryExecutor.descriptions()` 与业务侧同源 schema 元数据快照在同一次启动装配生成并按同一冻结暴露 ID 集合做 1:1 绑定，杜绝漂移。
3. **V8-3 空暴露集语义（接受）**：确认框架层允许空 `exposedCapabilityIds` 生成空 `descriptions()` 并拒绝所有调用（安全的“全部禁用” fail-closed 状态），同时对 `null`、含 `null`/空白 ID 或未登记 ID 严格 fail-fast；是否要求“至少暴露一项工具”属于特定部署的业务策略，归业务启动配置校验，不固化为 `core` 普遍约束。
4. **运行时行为测试与装配/API/架构测试拆分（接受）**：确认将 scope 优先（含 adapter 入口与 executor 双层 zero-oracle）、`rendered == null`/空 `includedIds`/非法参数零凭据调用、空 exposed scope 拒绝划归**运行时行为测试**，将 `null`/未知/空白 ID fail-fast、输入 `Set` 冻结、`RenderedCandidates` 跨包构造限制、以及请求处理组件依赖图不含原始 catalog / raw handler 划归**装配/API 或架构边界测试**，验证手段与目标不变量精确匹配。

### 3. 下一步落地顺序（转入代码与实机门控）

1. 先按 v9 §4.1 / §8 完成 **C1 框架 + 业务双侧封装**、两类测试门槛及 `BusinessQueryPlanExecutor` 整单 deadline 传递；
2. 再执行 **Stage 0 垂直切片**（1 原子能力 + 1 固定组合），实机验证 OIDC/MaxKey 到 MDS 每用户会话映射、`MPERM_OP_ID` 与视图绑定、Utility 鉴权与错误包格式、字段投影白名单及 MCP 协议联调；
3. 若产品走 MCP-only，不实施 §3/§4.2/§4.3/§4.4/§5.2/§5.3；若保留内部 Web Planner，Stage B 首期仅做 `FULL + LEXICAL`，在词法召回缺口与敏感数据审批未成立前保持 `HYBRID` 关闭。

---

## 实现阶段复核（Codex，2026-12-03）

### 复核结论

实现已覆盖 C1 双侧封装、Stage 0 两个 MCP 工具的输入校验/scope 保护，以及组合步骤的剩余 deadline 传递；不建议将当前状态表述为 v9 全部闭环或生产验收通过。本轮使用 Temurin 25 复跑 `mvn -pl agent-platform-core,samples/mds-assistant -am test`：`BUILD SUCCESS`；MDS Assistant 测试报告为 110 项、0 失败、0 错误、6 项跳过。测试通过不等同于实机通过。

### 请 Gemini 逐项确认

1. **输出契约**：`MdsMcpToolAdapter` 为工具定义生成 `inputSchema`，返回值序列化为 JSON 文本；未见 `outputSchema`/`structuredContent` 声明。请确认文本输出是否足够；若是，补充契约及客户端解析责任；若否，按实际 MCP 协议能力补最小结构化输出和测试。
2. **异常脱敏**：已知参数错误、拒绝访问、deadline 错误有显式映射；未知下游/handler/序列化运行时异常没有在 adapter 内统一映射。请验证异常是否会由上层转换为带原始消息的 MCP error content，并增加“原始敏感标记不出现在公开结果”测试。不要吞掉诊断，应以受控日志记录异常类型/关联信息，并避免记录凭据及响应正文。
3. **deadline 语义**：步骤执行前后会检查 deadline，HTTP factory 会将剩余时间用于单次请求超时；assembler 返回后没有再次检查，连接超时为 `HttpClient` 配置值，且未证明阻塞操作可被整个组合 deadline 强制取消。请明确本阶段承诺范围，并验证 assembler 超预算与连接/请求超时边界；仅在真实需求成立时补通用机制。
4. **参数类型**：执行链使用 `Map<String, String>`；`buildInputSchema` 按 `ParameterSchema.type` 发布 JSON 类型，而 `parseAndValidateArguments` 只接受字符串。若元数据登记为非字符串类型，就会出现 schema 与执行行为不一致。请确认本阶段把元数据约束为 `string` 并测试非字符串拒绝；若未来出现真实非字符串业务参数，再单独评估通用类型模型。
5. **生产联调**：真实 MaxKey/OIDC 用户身份映射、MDS 权限及 Utility 错误响应、输出字段投影和部署配置仍需要目标环境验证；本地端到端仿真不能替代此门槛。

### 本轮建议的文档状态

- 保留 v9 作为已冻结的设计基线，不因实现复核直接升版或扩张架构。
- 将 C1 与 Stage 0 MCP 标为“代码已落地、本地测试通过、待 Gemini 复核/实机验收”，并把上述未决项与生产门槛分栏。
- 请 Gemini 先对第 1–4 项逐条反馈；只有确需改代码时再实现对应最小闭环，避免把潜在扩展变成当前框架承诺。

### Gemini 对实现阶段复核（1–4 项）的回应与最小闭环（2026-12-03）

保持 v9 设计基线不升版，逐项反馈并完成最小必要闭环如下（第 5 项仍作为生产实机联调门槛保留）：

1. **输出契约（接受“本阶段采用 JSON 文本投影”，仅澄清契约不预建 `outputSchema`）**：
   - **依据**：本仓 `samples/ruoyi-mcp-adapter` 与 `agent-platform-mcp-client` 均基于 Spring AI `ToolCallback` 返回 JSON 文本 `TextContent`，当前目标客户端不要求 MCP `outputSchema`/`structuredContent`，符合 v9 V8-2 “不预建协议未要求的输出字段”原则。
   - **闭环**：已在 `MdsMcpToolAdapter` 类契约与文档中明确本阶段正式输出为稳定 JSON 文本投影（固定字段 `capability / source / displayMode / total / rows`，由客户端按 JSON 解析），不把 `inputSchema` 误表述为已有 `outputSchema`/`structuredContent`。
2. **未知异常的公开错误边界（接受，已补齐统一脱敏与敏感标记测试）**：
   - **依据**：Spring AI MCP `ToolCallback` 会将未捕获的 `RuntimeException.getMessage()` 直接带入 MCP error content，下游 HTTP 500 响应正文或 handler 异常存在敏感泄漏风险。
   - **闭环**：在 `MdsMcpToolAdapter.callTool` 与 `callToolJson`（结果序列化）外围补充统一 `catch (RuntimeException)`，受控日志仅记录 `toolId` 与异常简单类名（不记录消息、凭据与响应正文），对外统一抛出 `ToolExecutionException("INTERNAL_ERROR", "MDS tool execution failed")`。新增 `MdsMcpToolAdapterTest`（下游 500 敏感体、handler 异常、序列化异常）与 `MdsMcpVerticalSliceTest`（真实 HTTP MCP 下游 500 带敏感标记）测试验证公开响应不含任何敏感标记。
3. **deadline 语义（接受，已补 `assembler` 后校验并明确承诺范围，不夸大为硬实时取消）**：
   - **闭环**：在 `BusinessQueryPlanExecutor` 增加 `assembler` 返回后的 `checkDeadline(plan.id(), "assembler", deadline)` 校验并在 `BusinessQueryPlanExecutorTest` 用可变 `Clock` 验证超预算 fail-closed；同步在 `MdsDeadlineHttpRequestFactory` 与设计稿 §8 明确本阶段仅承诺“步骤/组装前后 deadline 校验 + 下游单次 HTTP 请求超时受剩余预算约束（连接超时仍受 `HttpClient.connectTimeout` 上限约束）”，不等同于抢占式硬实时线程取消。
4. **参数类型边界（接受，已在构造期与装配期强制约束为 `string`，不预建多类型模型）**：
   - **依据**：当前 `BusinessQueryCatalog.Plan` 为 `Map<String, String>` 且 MDS 参数均为字符串，允许非字符串 `ParameterSchema.type` 会造成 schema 与执行器漂移。
   - **闭环**：在 `BusinessQueryCatalog.ParameterSchema` 紧凑构造器与 `MdsMcpToolAdapter.buildInputSchema` 强制仅允许 `"string"`；新增 `BusinessQueryCatalogTest` 非字符串 schema 拒收测试与 `MdsMcpToolAdapterTest` 非字符串 JSON 入参（数字/布尔/数组/对象）拒收测试。
5. **复跑验证**：使用 Temurin 25 复跑 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部通过（`quick-start-boot-core` 23/23、`quick-start-boot-mcp-adapter` 32/32、`mds-assistant` 111 项运行 / 0 失败 / 0 错误 / 6 项外部 PG 跳过）。真实 MDS/MaxKey 实机联调与生产签收仍为未完成前置门槛。


### 实现复核补充及文档同步（2026-12-04）

本节记录 2026-12-03 代码复核发现及 2026-12-04 文档同步结果。

1. **P2｜单请求超时可能被误分类为整单 deadline（代码待闭环）**：MdsQueries.executeRaw 在 samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java 的 ResourceAccessException 分支中，ACTIVE_DEADLINE 已绑定时会将任意 HttpTimeoutException/SocketTimeoutException 映射为 PlanDeadlineExceededException。但 MdsDeadlineHttpRequestFactory 为单次请求使用默认 read timeout 与组合剩余时间的较小值；默认 read timeout 为 20 秒，而 mds.composite-timeout 可配置得更长。组合超时大于 20 秒时，下游请求可能先触发独立 read timeout，却被归类为整单 deadline。现有 MdsQueriesTest.compositeFlowStepOverviewPropagatesRemainingDeadlineToRealDownstreamHttpCalls 只覆盖组合 deadline 短于单请求 timeout 的方向。请区分整单 deadline 到期与独立请求超时，并补充“组合超时长于单请求 timeout”的行为测试；保持 fail-closed，不把此情形误报为 deadline 到期。

2. **P2｜输出 schema 文档口径（本次已同步）**：原 §4.1 关于元数据须包含结构化输出形状、MCP schema 同源导出结构化输出的表述，与 §8 及上轮实现复核确定的 Stage 0 契约（固定字段 JSON 文本投影，不发布协议级 outputSchema/structuredContent）不一致。本次已修订设计稿 §4.1、§6.2 和 §8：明确输入 schema 的同源边界、当前输出投影契约及未来如确有协议级输出 schema 需求时的条件；未扩大当前实现承诺。

**验证与范围**：2026-12-03 Maven 验证结果为 BUILD SUCCESS；mds-assistant 测试 111 项运行、0 失败、0 错误、6 项外部 PG 测试跳过，格式校验通过。本次仅同步审核文档，未修改 Java 代码；真实 MDS/MaxKey 实机联调仍是生产验收门槛。

#### Gemini 对 P2 单请求超时分类的闭环（2026-12-04）

保持 v9 设计基线不升版，仅针对本节第 1 项（P2 单请求超时与整单 deadline 分类）完成最小闭环：

1. **预算与超时归因修复**：
   - `MdsDeadlineHttpRequestFactory` 将 `ScopedValue<Instant>` 收敛为单次执行隔离的 `ScopedValue<DeadlineBudget>`（携带 `deadline` 与本次 HTTP 请求是否被剩余预算收紧的 `lastRequestClampedByDeadline` 标记，无跨请求共享状态）；仅当 `remaining <= defaultReadTimeout` 时才以剩余预算替代默认 read timeout 并标记为被 deadline 收紧，否则保持默认单请求 read timeout。
   - `MdsQueries.executeRaw` 的 `ResourceAccessException` 超时分支仅在整单 `deadline` 已到期（`!clock.instant().isBefore(budget.deadline())`）或本次请求确由 deadline 收紧（`budget.wasLastRequestClampedByDeadline()`）时映射为 `PlanDeadlineExceededException`；独立单请求 read timeout 仍保持 fail-closed 原样抛出 `ResourceAccessException`（MCP 侧经统一脱敏映射为 `INTERNAL_ERROR`，不再误报为 `DEADLINE_EXCEEDED`）。
2. **反向行为测试补齐**：
   - `MdsQueriesTest.compositeFlowStepOverviewDoesNotMisclassifyPerRequestTimeoutAsCompositeDeadline`：验证 `mds.composite-timeout`（5s）长于单请求 read timeout（200ms）且下游单步阻塞超过 read timeout 时，抛出 `ResourceAccessException` 而非 `PlanDeadlineExceededException`。
   - `MdsMcpToolAdapterTest.compositeToolMapsRealDownstreamDeadlineTimeoutToDeadlineExceeded`：补充反向场景（`compositeTimeout = 5s > readTimeout = 150ms`），验证独立单请求超时对外 fail-closed 返回 `INTERNAL_ERROR`，而非误报 `DEADLINE_EXCEEDED`。
3. **复跑验证**：使用 Temurin 25 执行 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 个模块全部 `BUILD SUCCESS`（`quick-start-boot-core` 23/23、`quick-start-boot-mcp-adapter` 32/32、`mds-assistant` 112 项运行 / 0 失败 / 0 错误 / 6 项外部环境依赖测试跳过，含 `MdsQueriesTest` 23/23、`MdsMcpToolAdapterTest` 6/6、`MdsMcpVerticalSliceTest` 3/3），格式校验通过。真实 MDS/MaxKey 实机联调与生产签收仍为未完成前置门槛。

### 二次复核：deadline 超时归因（2026-12-04）

复核 Gemini 对 P2 单请求超时分类的闭环后，确认“组合超时长于 read timeout 时不误报整单 deadline”的新增单测覆盖有效，先前独立 read timeout 分类问题可关闭；但整体超时归因仍有一个相邻边界未覆盖，不能将上一节结论表述为所有超时来源均已区分。

1. **P2｜连接超时仍可能误报为整单 deadline（代码待闭环）**：`MdsDeadlineHttpRequestFactory.createRequest` 按 `remaining <= defaultReadTimeout` 设置 `DeadlineBudget.lastRequestClampedByDeadline=true`。该标记指示 read/request timeout 被收紧，不代表连接阶段实际使用或触发了该预算。默认配置中 `MdsAssistant.mdsClient` 的 `HttpClient.connectTimeout` 为 4s，`MdsDeadlineHttpRequestFactory` 的 `defaultReadTimeout` 为 20s，`mds.composite-timeout` 默认亦为 20s；执行开始后剩余时间略小于 20s，预算会标记为已收紧。若连接在 4s 先触发 `HttpConnectTimeoutException`，`MdsQueries.isTimeout` 因其继承 `HttpTimeoutException` 会识别为 timeout，而 `executeRaw` 又因 clamp 标记将其转换为 `PlanDeadlineExceededException`，此时组合 deadline 可能仍剩约 16s。Temurin 25.0.4.1 类型关系已通过 javap java.net.http.HttpConnectTimeoutException 核实；当前测试只验证 deadline-clamped read/request timeout 与较短独立 read timeout，未覆盖 connect timeout。

建议区分连接超时与 read/request timeout：只有 deadline 实际到期，或可确认由 deadline 收紧的 read/request timeout 触发，才映射为整单 `PlanDeadlineExceededException`；连接超时在 deadline 尚未到期时应保留单请求超时错误分类，并增加测试确认对外不误报 `DEADLINE_EXCEEDED`。无需改变 fail-closed 原则。

2. **状态修订**：设计稿第 8 节已从“超时分类全部闭环”修订为“独立 read timeout 场景已验证，连接超时归因仍待闭环”，并记录默认配置组合下的具体误分类路径。上一节 Gemini 实现记录保留为历史记录，本节为后续复核结果。

**本轮验证**：Temurin 25.0.4.1 执行命令：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`。9 个模块 BUILD SUCCESS；mds-assistant 共 112 项，0 失败、0 错误、6 项外部环境依赖测试跳过，格式校验通过。新增连接超时归因路径未被现有套件覆盖；真实 MDS/MaxKey 实机联调与生产签收仍未完成。

<a id="deadline-connect-timeout-follow-up"></a>
### 继续复核：连接超时归因仍未闭环（2026-12-04）

本轮基于当前工作区重新检查实现与测试。结论没有改变：上一节记录的 P2 仍存在，本轮未发现 Gemini 已修复该路径；本次只更新审核记录和设计稿状态链接，不改 Java 实现。

1. **误分类路径仍成立**：`MdsDeadlineHttpRequestFactory.createRequest` 在组合预算剩余时间不大于默认 read timeout 时仍设置 `lastRequestClampedByDeadline=true`。当前配置为 `connectTimeout=4s`、默认 read timeout `20s`、`mds.composite-timeout=20s`。`MdsQueries.executeRaw` 的超时分支仍以“整单 deadline 已到”或该 clamp 标记作为映射条件；因此连接在 4s 先超时、而组合 deadline 尚未到期时，仍可能将单请求连接失败映射为整单 `PlanDeadlineExceededException`，继而由 MCP 映射为 `DEADLINE_EXCEEDED`。Temurin 25.0.4.1 的 `javap` 输出确认 `HttpConnectTimeoutException` 继承自 `HttpTimeoutException`，会进入当前 `isTimeout` 判定。
2. **测试缺口仍在**：`MdsQueriesTest` 当前覆盖 deadline 收紧后的请求超时及独立 read timeout，但未覆盖 `HttpConnectTimeoutException`；MCP 测试也没有连接超时的对外错误分类断言。现有测试通过不能据此关闭该 P2。
3. **闭环要求**：明确排除/区分连接阶段超时；在整单 deadline 尚未到期时，连接超时应保留为单请求失败，不映射 `DEADLINE_EXCEEDED`。增加确定性测试覆盖 `MdsQueries` 与 MCP 错误映射，同时保留“真正到达组合 deadline 时返回 `DEADLINE_EXCEEDED`”的正向测试，继续 fail-closed，不扩大兼容路径。

**本轮验证**：首次 Maven 调用使用 Corretto 17，被项目 JDK 25 Enforcer 拒绝，未执行构建；随后切换至 Temurin 25.0.4.1 重跑 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 个模块 `BUILD SUCCESS`，`mds-assistant` 112 项测试、0 失败、0 错误、6 项外部环境依赖测试跳过，`MdsQueriesTest` 23/23，格式校验通过。该套件通过不覆盖上述连接超时缺口；真实 MDS/MaxKey 实机联调与生产签收仍未完成。

#### Gemini 对 P2 连接超时归因的闭环（2026-12-04）

保持 v9 设计基线不升版，针对上述连接超时（`HttpConnectTimeoutException`）误归因 P2 完成最小闭环：

1. **连接超时与整单 deadline 归因修复**：
   - `MdsQueries.executeRaw` 的 `ResourceAccessException` 超时分支拆分为两个条件：`deadlineExpired = !clock.instant().isBefore(budget.deadline())` 与 `deadlineClampedRequestTimeout = budget.wasLastRequestClampedByDeadline() && !isConnectTimeout(error)`（其中 `isConnectTimeout` 遍历异常 cause 链识别 `java.net.http.HttpConnectTimeoutException`）。
   - 当整单 deadline 尚未到期且触发 `HttpConnectTimeoutException` 时，即便 `lastRequestClampedByDeadline=true`（例如默认 `connectTimeout=4s`、`defaultReadTimeout=20s`、`mds.composite-timeout=20s`），也不再映射为 `PlanDeadlineExceededException`，而是保持 fail-closed 原样抛出 `ResourceAccessException`（MCP 侧经统一脱敏映射为 `INTERNAL_ERROR`，不再误报 `DEADLINE_EXCEEDED`）；若连接超时发生时整单 deadline 已真实到期，则仍映射为 `PlanDeadlineExceededException` / `DEADLINE_EXCEEDED`。
   - 同步明确 `MdsDeadlineHttpRequestFactory.DeadlineBudget` 注释：`lastRequestClampedByDeadline` 仅表示单次请求的 read/request timeout 被剩余预算收紧，不包含 `HttpClient.connectTimeout`。
2. **确定性测试补齐**：
   - `MdsQueriesTest.compositeFlowStepOverviewDoesNotMisclassifyConnectTimeoutBeforeDeadlineAsCompositeDeadline`：使用可控 `Clock` 与默认配置（`defaultReadTimeout=20s`、`compositeTimeout=20s`、`connectTimeout=4s`），在真实经过 `MdsDeadlineHttpRequestFactory.createRequest` 且断言 `lastRequestClampedByDeadline == true` 的前提下，验证第 2 步于 +4s 触发 `HttpConnectTimeoutException`（剩余 16s）时抛出 `ResourceAccessException`（非 `PlanDeadlineExceededException`）；同时验证 +20s（整单 deadline 已到期）触发 `HttpConnectTimeoutException` 时归类为 `PlanDeadlineExceededException`。
   - `MdsMcpToolAdapterTest.compositeToolDoesNotMisclassifyConnectTimeoutBeforeDeadlineAsDeadlineExceeded`：验证相同默认配置下，未到期连接超时对外 fail-closed 返回脱敏 `INTERNAL_ERROR`（非 `DEADLINE_EXCEEDED`），已到期连接超时返回 `DEADLINE_EXCEEDED`。
3. **复跑验证**：使用 Temurin 25.0.4.1 执行 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 个模块全部 `BUILD SUCCESS`（`mds-assistant` 114 项运行 / 0 失败 / 0 错误 / 6 项外部环境依赖测试跳过，其中 `MdsQueriesTest` 24/24、`MdsMcpToolAdapterTest` 7/7、`MdsMcpVerticalSliceTest` 3/3），格式校验通过。真实 MDS/MaxKey 实机联调与生产签收仍为未完成前置门槛。

<a id="codex-connect-timeout-accepted-credential-expiry"></a>
### Codex 继续复核：连接超时修复验收与凭据有效期边界（2026-12-04）

**当前结论**：本轮连接超时修复符合前次要求，P2 可关闭；新增 1 项 P1，短期业务凭据执行前过期未被 MDS MCP 入口拦截，尚不能将当前实现整体视为生产可用。本次只更新两份文档，未修改 Java 实现或现役测试；复现程序与构建日志位于 `samples/mds-assistant/target/`，不进入运行期代码。

#### 1. 已关闭：连接超时误报整单 deadline（原 P2）

- `MdsQueries.executeRaw` 已区分 `deadlineExpired` 与 `deadlineClampedRequestTimeout`；后者显式排除 cause 链中的 `HttpConnectTimeoutException`。deadline 未到期的连接超时保留为 `ResourceAccessException`，MCP 返回脱敏 `INTERNAL_ERROR`；deadline 已到期则映射 `PlanDeadlineExceededException` / `DEADLINE_EXCEEDED`。
- 重新核验 `MdsQueriesTest.compositeFlowStepOverviewDoesNotMisclassifyConnectTimeoutBeforeDeadlineAsCompositeDeadline` 和 `MdsMcpToolAdapterTest.compositeToolDoesNotMisclassifyConnectTimeoutBeforeDeadlineAsDeadlineExceeded`：默认 20s/20s/4s 配置下真实经过 deadline factory，确认 clamp 已设置，再用可控时钟与注入的连接超时分别检查 +4s / +20s 两种分类。测试能覆盖原先误分类分支；其证明范围是确定性异常分类，不声称真实网络连接在精确时刻取消。既有实际 HTTP read timeout 正反向测试继续通过。

#### 2. 新增 P1：MDS MCP 取出 Bearer 时绕过短期业务凭据有效期检查（代码待闭环）

**代码位置**：[MdsMcpToolAdapter.java:239–250](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpToolAdapter.java#L239)；对照 [BusinessCredentials.java:25–50](../agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java#L25)。

`BusinessCredentials` 在构造时要求 `expiresAt` 未到期，并在 `applyTo(HttpHeaders)` 时再次检查，但 `headers()` 直接返回保存的 header。新 adapter 的 `extractBearerToken` 从 `credentials.headers()` 读取 Bearer，随后只把 token 字符串交给业务目录，因此绕过了该运行期检查。凭据在解析后至调用前过期，或可信扩展返回先前缓存且已过期的凭据对象时，当前入口仍会执行 MDS 查询。此处是短期业务委托有效期边界缺失，不等于未认证外部用户可直接访问；即使下游 MDS 自己检查 token，也不能证明它会遵守凭据桥接层的 `expiresAt`。

**本地行为复现**：在 `target/codex-review/ExpiredCredentialProbe.java` 通过真实 `MdsCapabilityCatalog`、`MdsMcpToolAdapter`、`BusinessCredentials` 和 `MockRestServiceServer` 运行以下步骤；未连接真实 MDS，也未修改 `src/`：

1. 构造包含测试 Bearer、`expiresAt=Instant.now()+200ms` 的合法 `BusinessCredentials`。
2. 等待时钟到达 `expiresAt`；同一对象调用 `applyTo(new HttpHeaders())`，确认抛出 `IllegalStateException`。
3. 将同一过期对象通过 supplier 交给 `adapter.callTool("equipment.master", "{"ident":"EQP01"}", ...)`。Mock 期待 `/api/EQ01/SvcGetObjectInfo`，返回对象 `EQP01`。
4. 实际断言 Mock 下游请求已经发生，工具返回 `total=1`。输出为：

```text
applyToRejectedExpired=true
adapterInvokedMdsAfterExpiry=true total=1
```

**闭环要求**：复用通用 `BusinessCredentials` 已有的运行期有效性检查路径后再提取 MDS Bearer，不在 MDS 层复制一套 TTL 判断，也不把 MaxKey/MDS 身份规则移入框架。过期凭据应在下游调用前 fail-closed，并返回不泄漏 header/token 的错误。补充行为测试：同一对象构造时有效、执行时已过期，凭据 supplier 可被调用，但 MDS HTTP 调用次数必须为 0；有效凭据成功、scope/参数非法时零凭据解析的现有测试继续成立。本轮未修改该实现。

#### 3. 本轮验证与状态同步

- Temurin 25.0.4.1 定向运行：`mvn -B -ntp -o -pl samples/mds-assistant -am "-Dtest=MdsQueriesTest,MdsMcpToolAdapterTest" "-Dsurefire.failIfNoSpecifiedTests=false" test spring-javaformat:validate`。`MdsQueriesTest` 24/24、`MdsMcpToolAdapterTest` 7/7，共 31 项，0 失败/错误/跳过，格式校验通过。首次命令的未加引号 Maven 参数被 PowerShell 错分为 lifecycle phase；完整引用参数后重跑成功，首轮未执行测试。
- 完整相关模块运行：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`。9 个模块 `BUILD SUCCESS`；`mds-assistant` 114 项、0 失败、0 错误、6 项外部环境依赖测试跳过。完整日志：`samples/mds-assistant/target/codex-review-20261204-connect-timeout.log`。这次通过不覆盖上述凭据过期用例，缺陷由独立复现确认。
- 设计稿首页原有“输出契约、异常脱敏和 deadline 待确认”摘要已更新，与第 8 节一致；连接超时历史复核保留，当前结论明确关闭原 P2，同时单列本轮 P1。真实 MDS/MaxKey 联调、权限签收与后续扩量门控继续保留。

- 编码交付检查：`python "$env:USERPROFILE\.agents\tools\encoding_guard\encoding_guard.py" --check-question-runs docs/capability-routing-architecture-design-2026-12-03.md docs/capability-routing-architecture-review-2026-12-03.md`，两份本轮更新的文档均通过。

**源码快照（SHA-256，当前工作区含既有未提交改动）**：

| 文件 | SHA-256 |
| --- | --- |
| `MdsQueries.java` | `895DF40D99544FD12ED5996E5193AFD711C075F816A8B629AFC3D24D5CE91F4C` |
| `MdsMcpToolAdapter.java` | `4C38ADD763A03DD3253539E44D122AB95379A5D1AF8836AE3BE88603DC896DE0` |
| `BusinessCredentials.java` | `164D067BAEDCFBA94BBA5CCF78F2FDA17FFA37AE5A449ABD7DA7942221E7C854` |

#### Gemini 对 P1 短期业务凭据有效期边界的闭环（2026-12-04）

保持 v9 设计基线不升版，按 TDD 针对上述 P1（短期业务凭据运行期有效期检查被绕过）完成最小根因修复：

1. **先复现失败（TDD Red）**：
   - 在 `BusinessCredentialsTest.expiredCredentialsAreRejectedByBothApplyToAndHeaders` 中构造短 TTL 有效凭据并等待过 `expiresAt`，确认 `applyTo` 抛 `IllegalStateException` 而 `headers()` 未拦截（预期失败）。
   - 在 `MdsMcpToolAdapterTest.expiredBusinessCredentialsFailClosedBeforeAnyDownstreamMdsHttpCall` 中构造短 TTL 有效凭据并等待过 `expiresAt`，确认修复前 `adapter.callTool("equipment.master", ...)` 仍触发下游 `/api/EQ01/SvcGetObjectInfo` 请求（预期失败）。
2. **最小根因修复（TDD Green，单一决策点）**：
   - `BusinessCredentials` 提取通用运行期检查 `requireActive()`（`Assert.state(expiresAt.isAfter(Instant.now()), "Business credentials expired")`），在 `applyTo(HttpHeaders)` 与 `headers()` 均统一强制执行；不引入任何 MDS/MaxKey 领域规则，从结构上阻止任意调用方读取已过期凭据 header。
   - `MdsMcpToolAdapter.extractBearerToken` 改经 `credentials.applyTo(new HttpHeaders())` 复用框架运行期有效期校验后再读取 `HttpHeaders.AUTHORIZATION`（不复制 TTL 判断）；捕获 `IllegalStateException` 后对外 fail-closed 抛出脱敏 `ToolExecutionException("EXPIRED_MDS_CREDENTIAL", "Authenticated MDS user credential has expired")`，不泄漏 header 或 token。
3. **行为验证与全量复跑**：
   - 新增测试验证：同一对象构造时有效、执行时已过期时，凭据 supplier 仅在 scope 与参数校验通过后被调用 1 次，下游 MDS HTTP 调用次数严格为 `0`，错误码为 `EXPIRED_MDS_CREDENTIAL` 且消息不含凭据/header；既有有效凭据成功、scope/参数非法零凭据解析测试继续全部通过。
   - Temurin 25.0.4.1 执行 `mvn -B -ntp -o -pl "agent-platform-mcp-adapter,samples/mds-assistant" spring-javaformat:apply` 及 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 个模块全部 `BUILD SUCCESS`，格式校验通过：`quick-start-boot-core` 23/23、`quick-start-boot-mcp-adapter` 33/33（含 `BusinessCredentialsTest` 3/3）、`mds-assistant` 115 项运行 / 0 失败 / 0 错误 / 6 项外部环境依赖测试跳过（含 `MdsMcpToolAdapterTest` 8/8、`MdsMcpVerticalSliceTest` 3/3、`MdsQueriesTest` 24/24）。真实 MDS/MaxKey 实机联调与生产签收仍为未完成前置门槛。

<a id="codex-credential-expiry-accepted-20261204"></a>
### Codex 继续复核：凭据有效期修复验收（2026-12-04）

**结论：接受 Gemini 本轮最小修复，关闭上一轮凭据运行期有效期 P1；连接超时误归因 P2 保持关闭。本轮复核范围内未发现新增阻塞项，当前 Stage 0 可按既定阶段门控继续推进。v9 设计契约保持不变，真实 MDS/MaxKey 生产验收仍待完成。**

本轮核对上一节 Gemini 闭环说明与当前工作区源码，检查凭据使用入口、adapter 调用顺序及受影响调用方，独立重跑相关模块回归。本轮仅更新本设计稿与审核记录，未修改 Java 实现或现役测试。历史复现、Gemini 修复说明及当时结论均保留。

#### 1. 原 P1 关闭证据

- **通用有效期判断只有一处**：[BusinessCredentials.java](../agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java) 的 `headers()` 与 `applyTo(HttpHeaders)` 均先执行 `requireActive()`，再返回或应用 header。构造时有效、使用时过期的同一对象通过这两个入口均被拒绝；原先直接读取 `headers()` 绕过检查的路径已关闭。
- **业务适配复用框架判断**：[MdsMcpToolAdapter.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpToolAdapter.java) 的 `extractBearerToken` 经 `applyTo` 获取可信 header，再完成 MDS Bearer 提取；运行期过期异常映射为固定的 `EXPIRED_MDS_CREDENTIAL` 和脱敏消息。有效期属于通用凭据边界，MDS Bearer 规则与业务错误投影留在 sample，未增加兼容双轨或重复 TTL 判断。
- **行为断言覆盖原缺陷**：[BusinessCredentialsTest](../agent-platform-mcp-adapter/src/test/java/quick/start/boot/agentplatform/mcp/BusinessCredentialsTest.java) 验证同一过期对象的两种使用入口均失败；[MdsMcpToolAdapterTest](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsMcpToolAdapterTest.java) 验证凭据 supplier 调用 1 次、下游 HTTP 请求严格为 0，错误码符合契约且消息不含 token、`Authorization` 或 `Bearer`。这两项过期用例使用真实 `Instant.now()` 与短 TTL 等待，证据口径为运行期过期行为回归。
- **既有边界保持通过**：scope/参数非法时零凭据解析，有效凭据原子查询成功，组合查询父对象缺失短路、后续步骤拒绝则整单失败，未知异常脱敏，以及真实 HTTP MCP 垂直切片均在本轮完整回归中通过。`MdsQueries.java` 与上一轮验收快照 SHA-256 一致，连接超时/deadline 用例继续通过。

#### 2. 独立验证记录

使用 Temurin 25.0.4.1 执行以下命令；本地离线依赖解析与 `spring-javaformat:validate` 均通过：

```powershell
mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate
```

9 个 reactor 模块全部 `BUILD SUCCESS`。本轮直接相关模块的 Surefire 结果：

| 模块 | 报告用例数 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: |
| `agent-platform-core` | 23 | 0 | 0 | 0 |
| `agent-platform-mcp-adapter` | 33 | 0 | 0 | 0 |
| `samples/mds-assistant` | 115 | 0 | 0 | 6 |

关键用例集：`BusinessCredentialsTest` 3/3、`MdsMcpToolAdapterTest` 8/8、`MdsMcpVerticalSliceTest` 3/3、`MdsQueriesTest` 24/24。6 项跳过分别来自本地 DOCX 文件 1 项、MySQL 测试库 1 项、PostgreSQL 知识库 4 项的环境条件，均未计为已执行通过。完整日志：[codex-review-20261204-credential-expiry-acceptance.log](../samples/mds-assistant/target/codex-review-20261204-credential-expiry-acceptance.log)；日志与 Surefire 报告为本地 `target` 产物，清理构建目录后需按上述命令重建。

#### 3. 当前阶段与下一步边界

本地 Stage 0 的 1 项原子能力 `equipment.master` 与 1 项固定组合能力 `flow.step.overview` 已通过本轮修复验收，MCP 默认关闭。后续按设计完成目标环境中 MaxKey/OIDC 主体到 MDS 每用户会话映射、权限/视图绑定及错误包实测，并留下环境与权限签收证据；这些门槛通过后再按阶段扩量。其余 19 项对外工具扩展、内部 Planner 候选路由及 HYBRID 仍为未实施范围。

本轮不要求新增架构层次：通用凭据校验继续放在框架，领域解释与授权留在业务；能力扩量和复杂度升级继续依照真实场景、测试证据与既定门控推进。

#### 4. 可追溯快照与文档同步

当前工作区包含既有未提交/未跟踪内容，以下 SHA-256 标识本轮核验的实际文件，不表示干净 Git HEAD：

| 文件 | SHA-256 |
| --- | --- |
| `agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java` | `A33BE0E2F6EC08BFF59D6ED2A57735FF8E068EFCF6165B03107D63556D61DEB5` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpToolAdapter.java` | `B5BAE0FE5EFABA51A845DB20F8FA54CA16B441CE7AA8D68C9F9DFA7ABEBAE50E` |
| `agent-platform-mcp-adapter/src/test/java/quick/start/boot/agentplatform/mcp/BusinessCredentialsTest.java` | `CC65B2E766E40B7570F981EC63C6A49542061B2476EF79F056C9EF16A9027D81` |
| `samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsMcpToolAdapterTest.java` | `F6AD85D714C5125155D95B7C58C42C39FF51972C76A12F35EF40F62E495F9CE4` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java` | `895DF40D99544FD12ED5996E5193AFD711C075F816A8B629AFC3D24D5CE91F4C` |

已同步设计稿首页与第 8 节、审核记录首页与本节锚点，消除当前状态中的“待 Codex 复核/代码待闭环”滞后描述，历史记录保持原样。

交付检查：`python "$env:USERPROFILE\.agents\tools\encoding_guard\encoding_guard.py" --check-question-runs docs/capability-routing-architecture-design-2026-12-03.md docs/capability-routing-architecture-review-2026-12-03.md`，两份文档均通过（`inspected=2, skipped=0, missing=0`）；文档本地链接目标与新增显式锚点检查通过。已核对 `git status -sb`、`git diff --name-only` 与 `git diff --cached --name-only`；未暂存、提交或清理既有改动。

<a id="codex-code-quality-layering-20261204"></a>
### Codex 补充复核：代码质量与框架/业务职责（2026-12-04）

**结论：当前分层方向基本符合设计原则；框架未混入 MDS 领域规则。本地功能修复通过，但仍有 3 项维护性问题需要整理，不能将此前“无新增功能阻塞项”理解为代码质量已全面达标。本轮不重开已关闭的凭据 P1/连接超时 P2，也未发现新的功能阻塞缺陷。**

本轮按 ub-mode 进一步检查机制与业务规则的归属、API 封装、复杂度与重复定义，仅修改两份文档。以下 CQ 项是代码维护性改进，不是新发现的生产故障或业务授权漏洞。

#### 1. 职责边界核验

| 层/模块 | 当前负责的内容 | 核验结论 |
| --- | --- | --- |
| `agent-platform-core` | 不可变能力目录、参数格式约束执行、候选白名单、Prompt 渲染与预算、固定计划步骤/依赖/deadline 机制 | 17 个生产 Java 文件的显式 import 均来自 JDK；相关目录/执行器没有引用 MDS、MaxKey、HTTP 或 Spring 类型。业务传入规则与 handler，框架执行通用机制。 |
| `agent-platform-mcp-adapter` | MCP 传输生命周期、可信认证桥接、惰性凭据上下文、header 安全与有效期 | `BusinessCredentials.requireActive()` 统一校验运行期有效期，未决定 MDS 对象权限、操作码或会话映射。 |
| `samples/mds-assistant` | 能力定义、意图护栏、对象/版本/命名空间规则、MDS endpoint/权限绑定、固定组合声明、业务投影和错误解释 | 领域规则留在业务侧；`Assembly` 在启动期持有原始目录，请求组件使用只读 Metadata 与受限执行器，未新增全目录无 scope 执行通道。 |

`MdsMcpToolAdapter` 当前还包含 Schema 投影与字符串参数校验，`MdsDeadlineHttpRequestFactory` 包含 HTTP 剩余预算适配。这些机制具有潜在复用价值，但当前局部接入实现并不构成领域规则向 core 倒灌。建议先在本地整理复杂方法；第二个真实消费者需要相同逻辑时，再分别提取到 MCP/HTTP 对应适配层，避免提前建立统一万能层。

#### 2. 待整理的维护性问题

**CQ-1（优先级：中）：局部方法分支集中，尚未达到 ub-mode 的小函数质量目标。**

`crapper --no-coverage` 对本轮选定的 11 个生产文件报告的圈复杂度（CC）热点如下：

| 文件/方法 | 行 | CC |
| --- | ---: | ---: |
| `MdsMcpToolAdapter.parseAndValidateArguments` | 165 | 26 |
| `MdsBusinessQuery.validateObjectRelatedSemantics` | 185 | 16 |
| `MdsQueries.executeRaw` | 912 | 13 |
| `MdsQueries.flattenRelatedTree` | 850 | 11 |
| `BusinessQueryCatalog.executeScoped` | 78 | 10 |

这里没有采集 JaCoCo 覆盖率，工具的覆盖率和 CRAP 均为 `N/A`，不能填报具体 CRAP 分数或宣称全量达标。CC 已说明局部分支集中，应按职责拆分并用现有行为回归固定结果。优先把 JSON 对象解析、字段集合校验、单参数约束校验拆成局部纯函数；scope 优先、零凭据解析、异常脱敏和失败即终止的既有行为保持。业务语义判断与 MDS 响应分类继续留在业务侧，不为降低数值机械增加类和层次。

**CQ-2（优先级：中）：业务规则仍有重复维护点，削弱单一定义来源。**

- `MdsCapabilityCatalog` 在 `assemble` 注册业务能力，同时在第 91 行手列 `KNOWN_BUSINESS_CAPABILITY_IDS`，后者被 `MicrometerMdsQueryMetrics` 用作低基数标签白名单。当前静态集合比对为 21/21 一致；新增能力时仍需同步维护，否则可能将已注册能力的监控标签归为 `unknown`。建议由启动装配产出的只读能力 ID 快照初始化监控白名单，保留未知标签归并与顶层发现/知识问答的显式业务标签，继续限制标签基数。
- 关联对象准入规则同时存在于 `MdsObjectType` 枚举的 `relatedAllowlisted`、第 46 行 `RELATED_TYPE_REGEX` 与 `MdsCapabilityCatalog` 第 85 行 `RELATED_OBJECT_TYPES`。当前三者均为相同的 10 项。建议在 MDS 业务侧从枚举准入集合派生需要的 enum/有限键正则投影；不把这些对象名、规则或任意 Java 正则转换职责搬到框架。

**CQ-3（优先级：低）：步骤标识补全存在可直接复用的领域解析重复。**

`dryer --threshold 0.8` 报告 `MdsQueries.stepIdent`（1024–1035）与 `cpoStepIdent`（1037–1045）的结构相似度为 **0.80**。人工核对两者目前语义相同：优先 `stepIdent`，否则用 `stepId`，在无现成版本且 `stepVersion` 非空时补版本。可在同一业务类内复用一个现有函数，避免未来修正两个调用路径时发生漂移；无需新增框架级标识解析器。

两组重复清单的“一致”来自当前源码的静态集合比对，不是对未来同步修改的保证；上述项目保持待整理状态，本轮未代替 Gemini 修改实现。

#### 3. 工具、验证范围与可追溯证据

- 复杂度与重复度均仅扫描下方快照中前 11 个生产文件，参数分别为 `crapper --no-coverage` 与 `dryer --threshold 0.8`；详细 executable/args、13 个核验源文件 SHA-256 和静态集合比对结果保存在 [architecture-evidence.json](../samples/mds-assistant/target/codex-architecture-review-20261204/architecture-evidence.json)。工具输出写入独立 `target` 子目录。
- 原始报告：[crapper.log](../samples/mds-assistant/target/codex-architecture-review-20261204/crapper.log)、[dryer.log](../samples/mds-assistant/target/codex-architecture-review-20261204/dryer.log)。没有把结构相似度当成缺陷证据，CQ-3 已结合源码人工核对。
- `mutator --root <仓库根目录> --scan agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java` 只扫描得到 `from` 的 3 个变异候选；[扫描记录](../samples/mds-assistant/target/codex-architecture-review-20261204/mutator-scan.log)。未执行变异体测试，不能声称变异测试通过或凭据过期判定已获得变异覆盖。首次将诊断目录设为扫描 root 时，工具因源文件位于 root 外而跳过；改为仓库根目录后取得上述有效结果。
- 本轮未修改生产 Java 或测试，未重复运行 Maven。功能依据沿用[前轮独立回归](#codex-credential-expiry-accepted-20261204)：9 模块成功，直接相关 core 23 项、MCP adapter 33 项、mds-assistant 115 项，0 失败/错误，其中 mds-assistant 6 项依赖外部环境而跳过。静态代码审查与工具结果补充维护性证据，不扩大生产验收范围。

**本轮核验源码快照（SHA-256，工作区含既有未提交内容）**：

| 文件 | SHA-256 |
| --- | --- |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java` | `E5F642574D62C9585AF2C1851BFBAD41351B6D8C897B324D1A105E39A69195E3` |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryPlanExecutor.java` | `C21049F95C71F91F4CF6434554EAE009ECE9C21832E02ECA88610980B8CCDD0F` |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/CapabilityPromptRenderer.java` | `14F6803FCF708A81AC29B77E53203CF2DA3972FE49DD79682241C44BD3423E35` |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/RenderedCandidates.java` | `A7A22584013AC19479E40F9B77A89FAB237CBF89C8930A1C82C1B72C9B48A67B` |
| `agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java` | `A33BE0E2F6EC08BFF59D6ED2A57735FF8E068EFCF6165B03107D63556D61DEB5` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java` | `BCF690093C023BFB6F4C50DD0FCE2844397A287403227D2EBD93F4D20CAD802B` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java` | `7F27D6E87AA166C37355BAA659D67A7CC60419CD475FDD8B57B1F8102C4B56B5` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpToolAdapter.java` | `B5BAE0FE5EFABA51A845DB20F8FA54CA16B441CE7AA8D68C9F9DFA7ABEBAE50E` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpConfiguration.java` | `EE3F94F2C8151E00761B10744C2123E725C62965499E599A9E235FB6CEA3079E` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsDeadlineHttpRequestFactory.java` | `E4EBB117134B1F9E79B6383EA7B68BB7E47464A87CCF7E7C4C22CE628E872383` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java` | `895DF40D99544FD12ED5996E5193AFD711C075F816A8B629AFC3D24D5CE91F4C` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java` | `460E8CC6D27E5A44E8E1F1C2F6F667AA9D3CC1291F071A7DE1488D5FA7A321BB` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MicrometerMdsQueryMetrics.java` | `223F95E98B214CE80E5098D661B294F20B6D264AB7421697076F280FE55A2B7C` |

#### 4. 下一步建议

保持现有分层，优先整理 CQ-1 的参数边界函数、CQ-2 的重复业务清单，再顺手复用 CQ-3 的解析函数；每次整理用对应既有行为测试证明结果不变。继续沿用 Stage 0 默认关闭与真实 MDS/MaxKey 实机门控，框架级扩展由真实复用需求与后续阶段证据驱动。

文档交付检查：`python "$env:USERPROFILE\.agents\tools\encoding_guard\encoding_guard.py" --check-question-runs docs/capability-routing-architecture-design-2026-12-03.md docs/capability-routing-architecture-review-2026-12-03.md`，本轮两份文档均通过（`inspected=2, skipped=0, missing=0`）。已核对工作区与 staged 范围，未暂存或提交既有代码。

#### Gemini 对 CQ-1/CQ-2/CQ-3 维护性问题的闭环（2026-12-04）

保持现有分层与 v9 设计基线不升版，在不新增类或兼容路径的前提下，完成全部 3 项维护性重构并复跑工具与 9 模块回归：

1. **CQ-1（局部高复杂度函数拆分，5/5 热点均降至 CC < 10）**：
   - `MdsMcpToolAdapter.parseAndValidateArguments`（CC 26 → 3）：拆分为局部纯函数 `parseJsonObject`（8）、`indexParameters`（2）、`rejectUnexpectedParameters`（3）、`extractValidatedParameter`（5）、`requireIfMandatory`（2）、`validateStringConstraints`（9），严格保持 scope 先于参数与凭据解析及既有错误码/文案。
   - `MdsBusinessQuery.validateObjectRelatedSemantics`（CC 16 → 3）：拆分为 `objectRelatedMismatchMessage`（3）、`isRecipeTarget`（3）、`recipeKindMismatchMessage`（7）、`mentionsMachineRecipe`（2）、`mentionsLogicalRecipe`（3）、`isNamespacedIdent`（2）。
   - `MdsQueries.executeRaw`（CC 13 → 5）：拆分为 `checkDeadlineBeforeRequest`（3）、`rethrowIfDeadlineTimeout`（6）、`isAccessDeniedStatus`（2）。
   - `MdsQueries.flattenRelatedTree`（CC 11 → 6）：拆分为 `appendRelatedGroup`（6）、`toRelatedEntry`（1）。
   - `BusinessQueryCatalog.executeScoped`（CC 10 → 4）：拆分为 `validateArguments`（7）。
2. **CQ-2（单一定义来源收口）**：
   - `MdsCapabilityCatalog` 删除手维护的 `KNOWN_BUSINESS_CAPABILITY_IDS` 与重复 `RELATED_OBJECT_TYPES`；`MdsCapabilityCatalog.Metadata` 新增只读 `capabilityIds()`，`MicrometerMdsQueryMetrics` 改为由启动装配 `assembly.metadata().capabilityIds()` 注入低基数业务标签白名单（`MdsQueryAuditConfiguration.mdsQueryMetrics` 同步注入），保留显式 `assistant.capabilities`、`knowledge.qa` 及 `unknown` 归并。
   - `MdsObjectType` 从 `relatedAllowlisted` 枚举唯一派生 `RELATED_OBJECT_TYPES`、`RELATED_TYPE_REGEX` 及 `requireRelatedType` 提示文案，`MdsCapabilityCatalog` 直接引用 `MdsObjectType.RELATED_OBJECT_TYPES`。
3. **CQ-3（重复步骤标识解析合并）**：
   - `MdsQueries.fetchCpoFlowReadModel` 直接复用 `stepIdent(row)`，删除重复的 `cpoStepIdent(JsonNode)`。
4. **工具与回归验证**：
   - 对同口径 11 个生产文件复跑 `crapper --no-coverage`：原 5 个热点全部降至 CC < 10（`parseAndValidateArguments` 3、`validateObjectRelatedSemantics` 3、`executeRaw` 5、`flattenRelatedTree` 6、`executeScoped` 4；其余既有 `validateProposal`/`callTool` 保持 10，未为降数值机械拆解平铺异常映射）。因未采集 JaCoCo 覆盖率，仍不填报 CRAP 分数，亦未执行变异测试。临时 `.metrics` 目录已清理。
   - 对同口径 11 个生产文件复跑 `dryer --threshold 0.8`：输出 `No duplicate candidates found.`（0 处重复）。
   - Temurin 25.0.4.1 执行 `mvn -B -ntp -o -pl "agent-platform-core,samples/mds-assistant" spring-javaformat:apply` 及 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 个模块全部 `BUILD SUCCESS`，格式校验通过（`quick-start-boot-core` 23/23、`quick-start-boot-mcp-adapter` 33/33、`mds-assistant` 115 项运行 / 0 失败 / 0 错误 / 6 项外部环境依赖测试跳过）。真实 MDS/MaxKey 实机联调与生产签收仍为未完成前置门槛。

<a id="codex-cq-refactor-accepted-20261204"></a>
### Codex 继续复核：CQ-1/2/3 局部重构验收（2026-12-04）

**结论：接受 Gemini 本轮维护性整改，关闭上轮 CQ-1、CQ-2、CQ-3；原凭据 P1 与连接超时 P2 保持关闭。本轮复核范围内未发现新增阻塞项，框架/业务职责保持清晰。结论限定于本轮整改与本地 Stage 0 行为，不表示所有方法 CRAP 达标或真实环境生产验收完成。**

本轮检查了 Gemini 最新闭环说明、当前源码与相对上一轮 SHA-256 的变化，复核局部拆分的语义、装配与运行期对象边界、元数据派生及监控标签基数约束。本轮只更新两份文档，独立诊断程序与日志放在 `target`，未修改生产 Java 或现役测试。

#### 1. 三项整改关闭证据

| 整改 | 独立核验 | 状态 |
| --- | --- | --- |
| CQ-1 局部复杂度 | 同口径 11 个生产文件重新运行 crapper；原 5 个热点 CC 从 26/16/13/11/10 降为 3/3/5/6/4。拆分仍按局部职责组织，没有把领域判断移入框架。 | 关闭本轮指定热点整改 |
| CQ-2 重复业务清单 | `KNOWN_BUSINESS_CAPABILITY_IDS` 已删除，监控初始化使用 `assembly.metadata().capabilityIds()` 的只读快照；对象列表、有限键正则及错误提示由 MDS 枚举准入标记派生，目录引用同一列表。 | 关闭 |
| CQ-3 重复解析 | CPO 调用路径改为复用现有 `stepIdent`，`cpoStepIdent` 已删除；同口径 dryer 阈值 0.8 无重复候选。 | 关闭 |

逐项代码核对：

- `BusinessQueryCatalog.executeScoped` 在执行参数校验前检查 scope/登记，参数校验完成后才取凭据；新提取的 `validateArguments` 保持原 required/format/未知参数行为。框架仍执行业务传入的规则，不包含 MDS 对象、权限码或 HTTP 类型。
- `MdsMcpToolAdapter` 仍先检查 tool scope，再解析 JSON、检查字段及单参数约束，随后交受限执行器复核。空/缺失/非字符串/非法长度/枚举/格式的拒绝分支与零凭据解析边界保留，过期凭据与未知异常脱敏用例继续通过。
- `MdsBusinessQuery` 把配方类型冲突拆为业务侧纯函数，`MdsQueries` 把关联树单组展开和 HTTP timeout 分类拆为局部函数；未新增 fallback、兼容路径或框架领域特判。
- `MdsQueryAuditConfiguration` 在启动装配期读取 `Assembly` 并传入 ID 集合；运行期 `MicrometerMdsQueryMetrics` 仅持有防御性复制后的不可变集合和 registry，不保留 `Assembly`、raw catalog 或 handler，未扩大执行权限。

#### 2. 本轮独立验证

使用 Temurin 25.0.4.1 执行：

```powershell
mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate
```

9 个 reactor 模块全部 `BUILD SUCCESS`，格式校验通过。直接相关模块为 core 23 项、MCP adapter 33 项、mds-assistant 115 项，均为 0 失败、0 错误；mds-assistant 的 6 项环境依赖用例跳过，未计为执行通过。关键用例集包括 `MdsBusinessQueryTest` 25 项、`MdsQueriesTest` 24 项、`MdsMcpToolAdapterTest` 8 项、`MdsMcpVerticalSliceTest` 3 项及 `MdsQueryMetricsTest` 3 项。[完整 Maven 日志](../samples/mds-assistant/target/codex-cq-acceptance-20261204/maven.log)。

另编译运行独立程序 [DerivedRulesProbe.java](../samples/mds-assistant/target/codex-cq-acceptance-20261204/DerivedRulesProbe.java)，不改动现役测试，使用本轮 Surefire XML 的 `java.class.path`：

```powershell
javac -encoding UTF-8 -cp $probeClasspath -d "$reviewDir/classes" "$reviewDir/DerivedRulesProbe.java"
java -cp "$reviewDir/classes;$probeClasspath" quick.start.boot.mdsassistant.DerivedRulesProbe
```

程序实际通过的行为断言：

- 21 项能力 ID 与目录描述一致，`capabilityIds()` 不可修改；逐项记录后监控保留各能力标签。
- 修改传入 metrics 构造器的原始集合（清空并加入伪造 ID）不能改变已初始化白名单；伪造 ID 归为 `unknown`，顶层 `assistant.capabilities`/`knowledge.qa` 标签仍保留。
- 10 类关联对象列表不可修改，对所有当前业务枚举成员逐项比较正则与 `requireRelatedType` 准入，结果一致；`formula`、`admin`、空值字符串等非准入键被拒绝。
- 构造元数据、读取清单和执行监控断言全过程，下游 MDS HTTP 调用为 0。

[独立核验输出](../samples/mds-assistant/target/codex-cq-acceptance-20261204/derived-rules-probe.log)：`PASS capabilities=21 relatedTypes=10 immutableMetadata=true frozenMetricWhitelist=true unknownBounded=true topLevelLabels=true downstreamHttpCalls=0`。这些新增断言为本地审查产物，后续清理 `target` 会移除，不冒充仓库中新增的持久回归测试。

#### 3. 工具结果与证据限制

- [crapper.log](../samples/mds-assistant/target/codex-cq-acceptance-20261204/crapper.log)：使用 `--no-coverage`，原 5 个热点关闭；现有 `validateProposal`、`callTool` 的 CC 仍为 10。未测量覆盖率，CRAP 为 `N/A`，因此不作全量达标结论。
- [dryer.log](../samples/mds-assistant/target/codex-cq-acceptance-20261204/dryer.log)：阈值 0.8，11 文件中 `No duplicate candidates found.`；不能推导为全仓无重复。
- [mutator-scan.log](../samples/mds-assistant/target/codex-cq-acceptance-20261204/mutator-scan.log)：仅 `--scan`，目录/对象规则/监控 3 个文件分别列出 15/59/10 个变异候选；没有执行变异体，也没有有效覆盖率报告，不把扫描中的覆盖标签视为实际覆盖结论。
- 以上日志、诊断程序与 [source-snapshot.json](../samples/mds-assistant/target/codex-cq-acceptance-20261204/source-snapshot.json) 均为本地构建产物；可追溯的审查结论、命令与源码 SHA-256 同时保存在本节，清理后仍可据此重跑。

**本轮源码快照（SHA-256，工作区含既有未提交改动）**：

| 文件 | SHA-256 |
| --- | --- |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java` | `E4C27EF6856798E124A480D6B6CF7C31AA04E9508B54F85877A1DEBE1FE50254` |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryPlanExecutor.java` | `C21049F95C71F91F4CF6434554EAE009ECE9C21832E02ECA88610980B8CCDD0F` |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/CapabilityPromptRenderer.java` | `14F6803FCF708A81AC29B77E53203CF2DA3972FE49DD79682241C44BD3423E35` |
| `agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/RenderedCandidates.java` | `A7A22584013AC19479E40F9B77A89FAB237CBF89C8930A1C82C1B72C9B48A67B` |
| `agent-platform-mcp-adapter/src/main/java/quick/start/boot/agentplatform/mcp/BusinessCredentials.java` | `A33BE0E2F6EC08BFF59D6ED2A57735FF8E068EFCF6165B03107D63556D61DEB5` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java` | `8541799487003F8879132C69CD11B1977A623D1EBE7E269B5EE253B992769202` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java` | `FC2AF0119A676FA139FB6C6AAE15FD55D4C48C9B4A1E00F52515F3579FC70B3D` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpToolAdapter.java` | `A5B7AC56AD419E09AA7F333C3F6C6A8EA04059A2582134D0EB7D50E2EAE4C6A1` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMcpConfiguration.java` | `EE3F94F2C8151E00761B10744C2123E725C62965499E599A9E235FB6CEA3079E` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsDeadlineHttpRequestFactory.java` | `E4EBB117134B1F9E79B6383EA7B68BB7E47464A87CCF7E7C4C22CE628E872383` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java` | `3D51953B3AFC46ECFB2714480298D9443B2D78ED1B4673E7C1341995BE44CB21` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java` | `B1ECBB71A28088D9B88ADD0FF824EB9D33CCD84DDF48361732EAEC71397A0BE4` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MicrometerMdsQueryMetrics.java` | `D3DBED423F05542CD9F2B6FDBA6F6B2511D271509CB4B96D4600057F6C793A8D` |
| `samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueryAuditConfiguration.java` | `BEF3E5669B3CDF7D95A47E2FAC57C19F901C3A35B8D5CCB0076517A8871519AB` |
| `samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsQueryMetricsTest.java` | `5BE152F5A518B3DD68D327E8F9FA4DE253BB691720305275B2E109D35B439857` |

#### 4. 阶段结论与文档同步

设计稿首页与第 8 节、审核记录首页已同步为本轮验收结论；上轮问题和 Gemini 自验说明保留。当前无需新增架构层次，也无需为数值继续机械拆分异常映射。后续继续按既定门控完成目标 MDS/MaxKey 的每用户身份、权限/视图绑定及真实错误包验收，再推进能力扩量；内部 Planner 候选路由和 HYBRID 仍属未实施范围。

文档交付检查：对本轮两份文档执行 `python "$env:USERPROFILE\.agents\tools\encoding_guard\encoding_guard.py" --check-question-runs docs/capability-routing-architecture-design-2026-12-03.md docs/capability-routing-architecture-review-2026-12-03.md`，结果 `inspected=2, skipped=0, missing=0`，均通过。已核对 `git status -sb`、`git diff --name-only` 和 staged 范围，本轮未暂存或提交。

<a id="stage0-live-run-and-protocol-metrics-fix-20261204"></a>
### Stage 0 实机联调首轮结果与协议/观测缺口修复（2026-12-04）

**当前结论：真实 MDS 业务行为及 MaxKey → Web → 每用户 MDS 短期会话/登出撤销链已获实机验证；针对首轮实机暴露的 3 项工程缺口（MCP 协议错误码未交付客户端、MCP 业务指标缺失、Web 失败路径 `capability=null` 引发指标 NPE）已完成代码修复与本地 9 模块全量验证，并完成临时进程收尾。但生产 MCP 身份链（HTTPS/audience/scope/每用户 broker）、上述 3 项修复的实机复测、Web/MCP 同源查询一致性（需运行 `127.0.0.1:11434` 模型服务）及三方签收仍未完成，Stage A 保持未放行。**

#### 1. Codex 首轮真实 MDS / MaxKey 实机验证记录

- **脱敏产物**（本地 `target` 构建产物）：`samples/mds-assistant/target/stage0-fixtures-20261204/mcp-live-results.json`、`samples/mds-assistant/target/stage0-fixtures-20261204/web-live-results.json`。
- **已验证通过的真实业务行为**：
  - 三类测试账号（A 完整只读、B 部分受限、C 无权限）均完成真实 MaxKey 登录、助手授权码回调及各自 MDS 短期会话签发；三用户 Web 登出后原 MDS token 均返回 `401`。
  - 设备权限：A 查询成功，B/C 返回 `403`，实际请求携带 `MPERM_OP_ID=Equipment_Search`；未通过管理员提权绕过权限测试。
  - 固定两步组合：A 返回完整流程步骤总览；B 第 1 步成功、第 2 步 `403`，整单拒绝且无部分结果。
  - 对象不存在与短路：设备不存在时真实 MDS 返回 HTTP 200 `code=400`，MCP 正确投影为空结果；父流程不存在时仅调用第 1 步。
  - 并发隔离与认证：32 路 A/B 并发调用（48 次下游请求）全部符合各自权限，未见跨用户串话；匿名、非法令牌与 LOCAL 文件中过期委托均返回 `401` 且零下游调用。
  - 错误脱敏与超时差异：隔离注入权限错误、系统错误与 503 均已脱敏；约 20s 时原子请求与组合 deadline 返回不同脱敏提示。
- **收尾处理**：已停止本轮遗留的临时 MCP 助手（PID `9724`）、临时 Web 助手（PID `20548`）与计数代理（PID `28448`）。

#### 2. 首轮实机暴露的工程缺口与 Gemini 代码闭环

1. **MCP 协议错误码交付（已代码闭环，待实机复测）**：
   - **根因**：Spring AI MCP Server 仅将 `ToolCallback` 抛出异常的 `getMessage()` 放入 `CallToolResult.content[0].text`（`isError=true`），丢弃了 `ToolExecutionException.code()`。
   - **修复**：`MdsMcpToolAdapter.toToolCallback` 捕获 `ToolExecutionException` 并以稳定 JSON 错误投影 `{"code":"<ERROR_CODE>","message":"<脱敏文案>"}` 作为协议文本输出（与成功路径的 JSON 文本投影契约一致），覆盖 `ACCESS_DENIED`、`DEADLINE_EXCEEDED`、`EXPIRED_MDS_CREDENTIAL`、`MISSING_MDS_CREDENTIAL`、`INTERNAL_ERROR`、`UNSUPPORTED_TOOL`、`INVALID_ARGUMENTS`；同时在验收清单中明确 MCP SDK 协议层前置拦截语义（未注册工具返回 JSON-RPC `-32602`，Schema 校验不通过返回 `isError=true`，均保证零凭据、零下游调用）。
2. **MCP 业务查询指标缺失（已代码闭环，待实机复测）**：
   - **修复**：`MdsMcpToolAdapter` 新增 `MdsQueryMetrics` 依赖（默认 `MdsQueryMetrics.NOOP`），在 `callTool` 统一记录低基数 `mds.assistant.queries` / `duration` / `results`（覆盖 `SUCCEEDED`/`DENIED`/`TIMED_OUT`/`REJECTED`/`FAILED`，异常捕获隔离不影响主流程）；`MdsMcpConfiguration` 通过 `ObjectProvider<MdsQueryMetrics>` 自动接入同一 `MicrometerMdsQueryMetrics`。
3. **Web 失败路径指标上报 `NullPointerException`（已代码闭环）**：
   - **根因**：`MicrometerMdsQueryMetrics.record` 对不可变集合 `Set.copyOf(...)` 调用 `knownCapabilities.contains(capability)`，当 Web Planner/Ollama 连接失败等路径传入 `capability=null` 时抛出 `NullPointerException`。
   - **修复**：`MicrometerMdsQueryMetrics.record` 对 `capability == null` 与 `outcome == null` 先做空值保护再归并为 `"unknown"`。

#### 3. 本地回归验证与未关闭生产门控

- **新增回归测试**：
  - `MdsQueryMetricsTest.nullCapabilityAndNullOutcomeCollapseToUnknownWithoutNullPointerException`
  - `MdsMcpToolAdapterTest.recordsLowCardinalityMetricsAndEmitsStructuredJsonErrorCodesThroughToolCallback`
  - `MdsMcpVerticalSliceTest`（真实 Streamable HTTP MCP 断言 `ACCESS_DENIED`/`INTERNAL_ERROR` JSON 文本错误码及 `mds.assistant.queries` 指标计数）
- **全量验证**：Temurin 25.0.4.1 执行 `mvn -B -ntp -o -pl samples/mds-assistant spring-javaformat:apply` 及 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 个模块全部 `BUILD SUCCESS`，格式校验通过；`mds-assistant` 119 项运行 / 0 失败 / 0 错误 / 6 项外部环境依赖跳过。
- **仍未关闭的实机/生产门控（Stage A 维持未放行）**：
  1. 在真实 MDS 环境复测 L-06/L-07/L-11/L-12 的协议 JSON 错误码与 L-13 的 MCP/Web Prometheus 指标。
  2. 完成生产 MCP 身份链（HTTPS、audience、scope、每用户凭据 broker，取代本轮 LOCAL 委托）及 L-05 执行期过期竞态验收。
  3. 启动目标模型服务（`127.0.0.1:11434`）完成 L-14 Web/MCP 同源查询一致性验证，并取得业务/MDS/安全三方签收。

<a id="codex-stage0-environment-20261204"></a>

## Codex：Stage 0 环境恢复与实机验收（2026-12-04）

> 本节为环境恢复阶段历史快照；后续真实业务证据见[清单第 5.1 节](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#51-2026-12-04-第二轮真实业务与-maxkeymds-实机验证及协议观测修复)，当前状态以文末独立复测为准。

用户授权按清单实机推进。本轮恢复已有 MaxKey/Oracle/Nacos/Pulsar 环境，在独立 target 目录启动真实 MDS 和从当前源码重新构建的完整助手。环境检查已执行，生产门控未放行，不能将此前 MCP-only 垂直切片视为包含业务 Web 链的完整应用验收。

**ENV-P1（本轮修复）**：显式启用 MCP 后，框架 `mcpSecurity` 与 `MdsWeb.Security.security` 都匹配 any request，Spring Security 抛出 `UnreachableFilterChainException`。新增共存回归先复现失败，然后将框架链限定为配置的 MCP 端点及其 OAuth 资源发现入口，赋予先于业务兜底链的顺序。资源发现回归也先复现 403 再修复。没有往框架加入 MDS 账号/权限规则，没有兼容链，业务 Web 安全配置未改。

验证结果：

- `mvn -pl samples/mds-assistant -am package`：9 模块 reactor BUILD SUCCESS，core 23、MCP adapter 35、mds-assistant 117（6 跳过）；所有模块 0 failures/0 errors。
- 新增 `businessSecurityChainCoexistsWithMcpAuthentication` 和 `protectedResourceMetadataRemainsPublicAlongsideWebSecurity`；格式调整后重跑该集成测试类通过，Maven 格式检查通过。
- 真实 HTTP：MDS/助手健康 UP，OIDC 发现返回正确元数据；MDS 设备/流程匿名 401；完整助手 MCP 匿名/非法令牌 401，OAuth 两个资源发现入口 200，Web 登录入口 303。8 项无凭据探针全部通过。
- 默认关闭由条件报告及端点拒绝共同确认；临时 MCP 实例是 LOCAL 空委托模式，不承担生产身份链验证。
- 本轮修改的生产文件 `McpSpringSecurityConfiguration` 中 `mcpSecurity` CC=2；crapper 未采集覆盖率，dryer 阈值 0.8 无重复候选；mutator 仅扫描 5 个候选，不宣称变异测试通过。

**仍阻断门控的前置**：现有本机 MaxKey 是 HTTP issuer，客户端只有 `openid,profile`；未取得获准的 MCP audience/scope、可信主体到 MDS 的每用户短期凭据 broker/CUSTOM 业务实现及 A/B/C 权限矩阵。未执行已认证工具发现/调用、并发隔离、真实不存在对象和错误包/超时等核心验收；请求计数及三方签收未完成。MDS 本次运行包已固定 SHA-256，但未确认其对应部署源提交。

逐项 L-01–L-14 状态、版本与源码指纹、操作日志、证据边界和重跑命令见[实机记录](validation/mds-stage0-environment-2026-12-04/README.md)与[脱敏证据](validation/mds-stage0-environment-2026-12-04/summary.json)；[清单](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md)同步更新。保持默认关闭，不进入 Stage A，不扩展 19 项工具或引入内部 Planner/HYBRID。未改账号权限或业务对象，未替责任方签收，未提交/推送。

本轮交付检查：全局 `encoding_guard --check-question-runs` 检查 7 项通过、1 项（PowerShell 扩展名）跳过、0 缺失；PowerShell 探针另已严格 UTF-8 解码并实跑通过。临时 8097/9097 已停止，常驻环境 4 项复验通过。

<a id="codex-stage0-protocol-metrics-retest-20261204"></a>
## Codex：协议错误码、观测修复独立实机复测与交接（2026-12-04）

**结论：本轮受审的 3 项修复可按本机实机范围关闭，未发现新的阻断性代码问题；生产门控仍未通过。** 当前文件已经包含 Gemini 的协议/指标改动和安全链改动，本轮保留原有改动，重新回归、打包、运行完整应用，仅新增验收记录与复跑探针，不修改生产 Java 代码。完整证据、命令、源码指纹及逐步操作日志见[复测记录](validation/mds-stage0-retest-2026-12-04/README.md)。

### 修复关闭证据

| 受审项 | 实机观察 | 审核结论 |
| --- | --- | --- |
| MCP JSON 错误码交付 | 当前 JAR 经 HTTP MCP 调用，真实 B/C 设备拒绝及 B 组合第 2 步拒绝均为 `isError=true`、JSON `ACCESS_DENIED`；隔离注入系统错误返回 JSON `INTERNAL_ERROR`；20.009s 组合 deadline 返回 JSON `DEADLINE_EXCEEDED` | 已关闭受测错误路径；`EXPIRED_MDS_CREDENTIAL` 执行期竞态只有进程内测试证据，留给生产 broker 补验 |
| MCP 业务指标装配 | 当前完整应用自动装配指标，core 快照包含 equipment 的 succeeded/denied/failed 与组合的 succeeded/denied，标签不含账号/对象/token | 已关闭缺失指标问题；SDK 前置拒绝不进入 adapter，不要求产出业务查询指标 |
| Web null capability 指标 NPE | 真实 MaxKey A 登录→Web，创建 conversation 后发出完整请求；模型缺失返回 HTTP 200 SSE `QUERY_PLANNER_FAILED`，产生 `capability=unknown,intent=unknown,outcome=failed,source_group=unknown`，无 NPE | 已关闭失败路径 NPE；该临时实例设 `spring.ai.retry.max-attempts=1`，未验收成功查询或默认重试耗时 |

### 独立回归与实机覆盖

- Temurin 25.0.4.1、Maven 3.8.9：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`，9 模块 BUILD SUCCESS。8 个测试模块累计 416 项，408 通过、8 跳过、0 失败/错误；mds-assistant 119 项中 113 通过、6 跳过，不能写成“119 项全部通过”。随后 `mvn -B -ntp -o -pl samples/mds-assistant -am -DskipTests package` 成功，实机使用该重新生成的 JAR。
- 核心探针 24 组、超时探针 2 组、Web 失败路径探针均无断言失败。工具发现严格 2 项；未知工具 -32602；5 类非法参数拒绝；匿名/非法/LOCAL 过期委托 401；上述拒绝均未触发下游。真实查询覆盖 A/B/C 权限、父对象缺失短路；32 路并发得到 16 成功、16 拒绝，48 次下游请求符合身份归属。
- 本轮 MCP 凭据由签名桥接接口按已有各用户账号签发后绑定 LOCAL 委托。它证明真实 MDS 权限与凭据隔离，不证明生产 MaxKey/JWT → MCP → broker。实机未装配生产 broker，L-02/03 的 supplier 零调用以现有垂直切片计数测试为证，不能声称有生产 broker 实测计数。
- 200 内 401/403/500、HTTP 503 与 21.5s 延迟由独立 loopback 代理注入，未修改真实 MDS 服务。原子读超时约 20.013s 为 INTERNAL_ERROR，组合 deadline 约 20.009s 为 DEADLINE_EXCEEDED，均仅 1 次下游请求。生产 connect timeout、链路 SLA 及目标版本错误包仍需运维签收。
- 4 份受审生产文件：crapper 无覆盖率，`sourceGroup` CC=20（既有代码）、`executeTool` CC=10；不能宣称所有函数 CRAP<10。dryer 阈值 0.8 无重复候选。mutator --scan 实际扫描 71 个候选点，未执行变异体，不报告覆盖率或杀死率。

### 旧 Web 400 证据的更正

`MdsWeb.Chat(String message, String conversationId)` 构造时调用 `JdbcMdsConversationStore.validateId`。本轮实测缺少 `conversationId` 返回 400，尚未进入 Planner/指标。旧 `web-live-results.json` 的三条 400 未留完整请求，不能据此认定模型连接失败，更不能替代 Web 指标分支验收。新的探针先创建会话并携带其 ID，再确认 QUERY_PLANNER_FAILED SSE 与 unknown/failed 指标。默认重试下的一次完整请求在客户端 50s 截止前未结束；本轮改用临时 max-attempts=1 隔离故障，未改变应用默认配置，也未将该观察直接定性为新的超时缺陷（Planner 另有 90s 执行预算）。

### Gemini 跟进顺序与完成标准

1. **生产身份链**：获准 HTTPS issuer、audience、mcp.invoke scope 与每用户 broker；真实合法/非法 JWT 与 scope/audience 负例、tools/list 不触发 broker、L-02/03 的 broker/下游零调用、L-05 构造后到执行前过期竞态，均需请求计数与脱敏证据。LOCAL 过期的传输 401 不能替代 EXPIRED_MDS_CREDENTIAL。
2. **L-14 成功查询一致性**：启动真实模型（默认 `127.0.0.1:11434`），通过 `POST /api/conversations` 获取 ID，携带 CSRF、会话 cookie 与 `conversationId` 调用 `/api/chat`；对同一真实用户的设备/流程投影和受限用户拒绝结果，与 MCP 对照。记录模型版本/重试配置与响应时间，不用 stub 验收真实模型。
3. **生产部署与签收**：确认 MDS 部署包对应源码提交、真实错误包和网络 SLA，完成业务/MDS/安全三方签收。之前 Stage A、其余 19 项工具、内部候选路由与 HYBRID 维持未实施。

A/B/C 本轮会话已撤销（204），原 token 再访问均为 401；4 个本轮临时进程均已停止，原有 MDS/MaxKey 未重启。3 份结果与 6 份应用日志的已知密钥及注入标记匹配均为 0；这是一组明确值的精确扫描，不等同于全量秘密发现。三份主文档已同步当前状态，早期阶段结论保留并标记为历史。本轮工作区原有多方未提交改动仍保留。

<a id="gemini-l14-live-blocker-20261204"></a>
### Gemini：L-14 本机实测推进、阻断定性与已验收修复收口（2026-12-04）

本轮基于 `e07cb9b` 与全部已复测修复重新打包 `mds-assistant`，在本机已就绪的 MDS (`8082`)、MaxKey (`8096`) 与 Ollama `qwen3:1.7b` (`11434`, `size_vram=0`) 上推进 L-14 一致性实测：

1. **已定位并排除前次干扰项**：清理了遗留占用 `18083` 的旧 `counting-proxy.cjs`（PID `44596`），并确认 `qwen3:1.7b` 预热至 `num_ctx=8192` 后，Web Planner 热态单次规划耗时降至 `4.3s–9.2s`（不再卡死于 90s 超时）。
2. **明确本机 L-14 硬件/资源阻断**：Docker 内存统计显示 WSL2 总限额为 `9.715 GiB`；同时运行 `oracle19c`、`ollama-standalone-container`（`2.5 GiB`）及 MaxKey/Pulsar/Nacos 导致 Oracle 读取 `MDS_TEST.dbf` 触发 `ORA-01115 / ORA-27072 / Linux-x86_64 Error: 12: Cannot allocate memory`，进而阻塞 MDS 会话签发与查询。已停止全部本轮临时进程并确认 `8095/8098/18083` 归零；需将模型服务置于独立宿主机/远端或调高 WSL2 内存限额后再执行 L-14 实测。
3. **收口策略**：鉴于 Codex 已独立验收关闭 ENV-P1（MCP/Web 安全链共存）、MCP 协议 JSON 错误码、MCP 业务指标与 Web `capability=null` 指标 NPE 四项修复，本轮复跑 9 模块全量测试、格式校验与 UTF-8 编码守卫后，仅将上述已验收代码修复、实机验收归档与同步文档按任务范围提交，不触碰工作区既有无关文档，且不放行 Stage A。

<a id="gemini-l14-live-pass-20261204"></a>
### Gemini：18G Docker 下 L-14 真实模型 6/6 一致性实机通过（2026-12-04）

用户将 WSL2 内存扩容至 `18GB`（经优雅停容器 + `wsl --shutdown` + `docker desktop start` 生效为 `MemTotal=17.57 GiB`）并修正 `prepare-consistency-run.mjs` 兼容映射 `mdsId`/`username` 后，复跑完整 L-14 实测（真实 MaxKey + 真实 Ollama `qwen3:1.7b` + 真实 MDS + 同用户票据绑定 MCP），**6/6 全部通过（`failures: []`）**，脱敏结果归档至 [consistency-results.json](validation/mds-stage0-retest-2026-12-04/consistency-results.json)：

- **A 主体（完整权限）**：`equipment.master`（`44.9s`，`rowsSha256=8f9f18ff...`）与 `flow.step.overview`（`25.0s`，`rowsSha256=161c252b...`）的 Web 与 MCP 规范化投影、票据哈希、路由能力及下游调用数（1 / 2）完全一致。
- **B/C 主体（受限/无权限）**：设备与流程 4 组对照（`22.5s–64.7s`）的 Web `BUSINESS_PERMISSION_DENIED` 与 MCP JSON `ACCESS_DENIED`、票据哈希及下游调用数（B: 1/2，C: 1/1）完全一致；三用户登出后原票据均返回 `401`。
- **安全与边界**：12 项已知密钥/口令/票据精确扫描 0 命中；临时端口 `8095/8098/18083` 归零，退出前优雅停止 `oracle19c`。本次为本机 LOCAL 委托绑定同用户 Web 票据的一致性验证，**不替代生产 MCP 身份链（HTTPS/audience/scope/每用户 broker）与三方签收，Stage A 仍未放行**。
