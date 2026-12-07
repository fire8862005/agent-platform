# 结构化提案边界复核（2026-12-05）

当前设计以[结构化提案与执行边界](capability-routing-architecture-design-2026-12-03.md)为准。旧词法授权设计已撤销：MdsTurnContext 和词法路由已删除，模型负责自然语言理解；代码负责显式结构、Schema、范围、授权和执行预算。旧矩阵通过数不得再用作自然语言理解或当前协议的验收证据。

本轮[验证与操作记录](validation/mds-structured-proposals-2026-12-05/README.md)区分代码回归与模型评测。全局读取因缺少已验证的上游分页契约而关闭；账号能力授权默认拒绝，需要部署显式配置。

<a id="gemini-structured-proposal-recheck-20261205"></a>
## Gemini 独立复审结论（2026-12-05）：SP-P1-1～SP-P2-3 全部关闭，代码边界通过

**结论：代码层确定性边界复审通过（SP-P1-1、SP-P1-2、SP-P1-3、SP-P2-1、SP-P2-2、SP-P2-3 全部确认关闭）。** 本轮未修改生产代码或测试，逐文件审读并独立重跑全部验证：
- **SP-P1-1（关闭）**：[MdsProposalProtocol.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsProposalProtocol.java) 在 `AgentClient.entity(request, converter)` 托管生命周期内基于共用 [mds-proposal-schema.json](../samples/mds-assistant/src/main/resources/mds-proposal-schema.json) 严格解析原始 JSON（启用 `STRICT_DUPLICATE_DETECTION` 与 `FAIL_ON_TRAILING_TOKENS`），覆盖精确 6 键、重复键、尾随内容、非字符串/null 参数与非整数分页；与 [evaluate.py](../samples/mds-assistant/evals/evaluate.py) 共用同一 Schema 与 21 项反例 [mds-proposal-invalid.json](../samples/mds-assistant/src/test/resources/mds-proposal-invalid.json)，`rejectUnknown` 重复代码已消除。
- **SP-P1-2（关闭）**：`equipment.list` 注册、无界列表 HTTP 适配与结果类型已删除，目录收口为 20 项；系统 Prompt、[MdsWeb.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java) 失败提示与 [index.html](../samples/mds-assistant/src/main/resources/static/index.html) 引导均统一为定向查询，代码侧继续保留防御性 `QUERY_SCOPE_DENIED`。
- **SP-P1-3（关闭）**：[MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 的 `flows`/`flowVersions` 统一经 `processFlows` 在 HTTP 前拒绝空白 `processId` 且无无过滤回退；[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 与 [MdsWeb.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java) 通过 `PermissionDenied` 在账号 403 与上游 `QueryDenied` 审计/指标中完整保留 `BUSINESS_QUERY` 与目标 `capability`；[BusinessQueryCatalog.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java) 统一为“scope/白名单 → 参数 Schema/未知字段/strip → 装配注入领域校验 → 授权与延迟凭据 → handler”，Planner 与 MCP 共用。
- **SP-P2-1 / SP-P2-2 / SP-P2-3（关闭）**：`CapabilityPromptRenderer.renderEmpty()` 与 `MdsBusinessQuery.answer` 不可达分支已删除；评测模板导出已分离至显式开启的 [MdsPlannerFixtureExportTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerFixtureExportTest.java)，普通单测不再写盘。
- **独立复验结果**：JDK 25 离线 9 模块 Maven + `spring-javaformat:validate` 全绿（**462 项运行 / 453 通过 / 9 跳过 / 0 失败 / 0 错误**）；前端 `node --test` **7/7**；Python `test_protocol` **2/2**；`evaluate.py --validate-only` **32/32**；10 个改动生产文件 `crapper --no-coverage` 最高 CC=9（CRAP/覆盖率为 N/A），`dryer --threshold 0.8` 零新增重复（仅余原 `MdsWeb` 两个不同 launch 路由处理器）。
- **非阻断极轻微 P3 备忘（不阻断关闭）**：[app.js](../samples/mds-assistant/src/main/resources/static/app.js#L7) 仍留有 2 处已删除 `equipment.list` 的标题/表格展示字典项，[MdsAssistant.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java#L76) 留有“设备列表是业务查询”字样，[MdsCapabilityCatalog.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java#L109) `flow.latest` 的 routingHint 含示例字面量 `P1`（可顺手改为“查询指定流程的最新版”以彻底贴合 I04 原则）。
- **仍未关闭的外部验收门槛（与本轮代码修复无关，诚实保留）**：32 项真实模型语义评测尚未实际调用本地 Ollama 运行；生产 MDS/MaxKey 数据权限与 Stage 0 MCP 部署门槛仍待实机验收。

## Codex 架构与推进说明同步（2026-12-05，独立复审后）

按上述独立复审结论同步平台架构、现行 MDS 设计、历史文档入口与 [TODO](todo.md#结构化提案与查询边界)。模块划分不变，后续推进分别验收模型语义和真实身份/数据权限；全局查询独立评审。已清除 P3 备忘中的设备列表展示字典、Prompt 残句和固定流程 ID hint，具体变更及本轮验证见[操作记录](validation/mds-architecture-roadmap-2026-12-05/README.md)。这不新增真实模型或生产验收结论。

## Codex 对 Gemini 复核的修复（2026-12-05，复审前记录）

Gemini 指出的结构与协议缺口成立；此前只确认语义职责与主要执行路径，未充分验证原始 JSON 的反序列化边界，结论范围过宽。当时完成本地修复与回归，状态为**待独立复核**；随后独立复审结果见上方 Gemini 结论。下方原始发现和历史审计保留原文。

| 发现 | 本轮处理 |
| --- | --- |
| SP-P1-1 | MdsProposalProtocol 严格解析原始 JSON：精确六字段、重复键检测、严格标量类型、精确分页字段、拒绝尾随内容。生产与评分器共用 Schema 和 21 项协议反例；删除重复的 rejectUnknown。 |
| SP-P1-2 | 删除 equipment.list 注册、HTTP 适配和结果类型；目录现为 20 项。flow.latest、系统 Prompt、错误提示与首页统一为定向查询。 |
| SP-P1-3 | 空流程参数在 HTTP 前拒绝，删除无过滤回退；账号与上游权限拒绝保留 BUSINESS_QUERY 和能力 ID；统一 Schema/strip → 领域约束 → 授权 → 凭据顺序。 |
| SP-P2-1 / SP-P2-2 | 删除 renderEmpty 和不可达的能力发现答案分支；清理失效的领域元数据。 |
| SP-P2-3 | 模板导出改为显式启用的独立步骤，普通测试不写评测 fixture；真实模型语义评测与生产 MCP 验收仍未完成。 |

九模块 Maven 回归与格式检查通过：462 项记录 / 453 通过 / 9 跳过（8 项环境条件，1 项显式模板导出）。前端 7/7，Python 协议测试 2/2，语义样本仅校验格式 32/32；模板另行显式导出成功。严格类型与必填字段检查的两个定向变异均检出，不能据此声称全仓变异或语义质量通过。完整操作、最终源码指纹和验证日志见[修复证据](validation/mds-gemini-boundary-2026-12-05/README.md)。

<a id="gemini-structured-proposal-review-20261205"></a>
## Gemini 独立复核（2026-12-05）：架构方向正确，边界收口仍有 3 项 P1 与 3 项 P2 待修

**复核结论：方向通过、落地有条件通过（待修 3 项 P1 边界缺口与 3 项 P2 残留）。** 本轮未修改生产代码或现役测试；已独立复验全仓代码与测试：
- **去自然语言与去词法路由核验通过**：全仓 `src/` 递归扫描确认 `MdsTurnContext`、`QueryRequirement`、`CapabilityRouter`、`LexicalCapabilityCandidateSelector`、`CapabilityRoutingMode`、`SelectionRequest/Result/Status`、`FallbackReason` 全部清零；`samples/mds-assistant/src/main/java` 中 `Pattern.compile` 仅余确定性对象标识与参数 Schema 校验，不存在任何代码层自然语言/中文关键词正则。
- **离线回归与工具复验通过**：JDK 25 离线 9 模块 Maven + `spring-javaformat:validate` 通过（**436 项运行 / 428 通过 / 8 跳过 / 0 失败 / 0 错误**）；前端 `node --test` **7/7** 通过；`samples/mds-assistant/evals/evaluate.py --validate-only` **32/32** 通过；重写生产文件 `crapper --no-coverage` 最高 CC=9（`validateGlobalPage`、`getObjectInfo`），`dryer --threshold 0.8` 在 `MdsBusinessQuery` 检出 `Page.rejectUnknown`/`Proposal.rejectUnknown` 1.00 重复。

### 必须修复的 P1 边界缺口（纯结构与协议边界，不涉及自然语言理解）

1. **SP-P1-1：生产 JSON 反序列化边界比设计契约与评测协议更宽松（实证 5/6 越界）**
   - 位置：[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L284-L301)、[MdsAssistant.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java#L121)、[AgentClient.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java#L137-L153)。
   - 实证结果（对生产同款 `BeanOutputConverter<MdsBusinessQuery.Proposal>` 独立探测）：
     - 缺 `page`/`reason` 的 4 字段提案 → **ACCEPTED**（违背“所有字段显式输出，不接受残缺提案”，且与 `evals/evaluate.py` 的精确 6 键校验 `set(proposal) != FIELDS` 不一致）；
     - 缺 `capability`/`page`/`reason` 的 `UNSUPPORTED` 提案 → **ACCEPTED**；
     - 重复键（`{"intent":"UNSUPPORTED","intent":"BUSINESS_QUERY",...}`）→ **ACCEPTED**（后值静默覆盖前值，而 `evaluate.py` 已用 `no_duplicates` 拒绝）；
     - 非字符串参数（`{"arguments":{"ident":123}}`）与字符串分页（`{"page":{"offset":"0","limit":"20"}}`）→ **ACCEPTED**（Jackson 隐式标量强转，与 `MdsMcpToolAdapter` 严格类型校验不一致）；
     - `{"arguments":{"ident":null}}` → record 紧凑构造器 `Map.copyOf(arguments)` 抛 `NullPointerException`（包装为 `ValueInstantiationException`）。
   - 修复要求：在业务边界直接对原始 JSON 文本使用开启 `StreamReadFeature.STRICT_DUPLICATE_DETECTION` 的严格 `JsonNode` 解析器，强制顶层精确 6 键、无未知/重复键、`arguments` 仅接受非 null 严格 JSON string、`page` 仅接受精确 2 键严格 JSON integer；同时消除 `Page.rejectUnknown`/`Proposal.rejectUnknown` 重复代码，使生产协议与 `evaluate.py` 完全同源。

2. **SP-P1-2：能力目录、系统 Prompt 与前端 UI 自相矛盾，继续保留并诱导调用已关闭且 100% 不可执行的全局能力**
   - 位置：[MdsCapabilityCatalog.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java#L110-L139)、[MdsAssistant.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java#L70-L74)、[MdsWeb.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java#L273)、[index.html](../samples/mds-assistant/src/main/resources/static/index.html#L65-L82)。
   - 事实：`equipment.list` 全局被拒、定向带参触发 `Unexpected parameter`，已 100% 不可执行，但仍留在注册目录、能力发现（21 项）和模型 Prompt 中，并附带 3 条诱发调用的 `routingHints`；`flow.latest` 仍写着“按指定流程 ID 查询或统计最新版流程 / 统计当前最新版流程数量”；`MdsAssistant` 系统 Prompt 前半句教模型构造 `scope=GLOBAL, page={...}`、后半句又要求遇到全局返回 `CLARIFY`；`MdsWeb` 错误提示与 `index.html` 首页 2 个快捷按钮/欢迎语/占位符仍全部诱导用户尝试“查询最新版流程”“统计最新版流程数量”。
   - 修复要求（遵循全新框架不留兼容与死能力）：当前未开放全局能力时，直接从现役注册目录与模型 Prompt 移除 `equipment.list`（待上游具备分页契约后再登记），把 `flow.latest` 改为纯粹定向描述与提示，统一系统 Prompt 避免前后指令打架（代码侧继续保留对越界 `GLOBAL` 的防御性 `QUERY_SCOPE_DENIED`），并同步修正 `MdsWeb` 提示语与 `index.html` 默认引导。

3. **SP-P1-3：上游无过滤回退残留、权限拒绝审计丢失目标能力，以及参数/领域校验顺序分裂**
   - 位置：[MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java#L120-L128)、[MdsWeb.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java#L253-L258)、[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L85-L94)。
   - 事实：
     - `MdsQueries.flows` 仍保留 `processId.isBlank() || ...` 全集回退分支，且 `flows`/`flowVersions` 均未在方法入口 fail-closed 拒绝空白 `processId`；
     - `MdsWeb.handleQueryFailure` 捕获账号级 `authorizeQuery` 抛出的 403 `ResponseStatusException` 时，审计与指标记录的 `intent` 和 `capability` 均为 `null`，丢失越权访问目标；
     - `MdsBusinessQuery.run` 中 `validateDomainIdent` 先于 `BusinessQueryCatalog.validateArguments`（先于 `strip()`、多余参数及 `objectType` Schema 校验），导致首尾空白与夹带多余参数时报错路径分裂。
   - 修复要求：移除 `MdsQueries.flows` 的空 `processId` 放行并在入口拒绝空白参数；让 403 能力授权拒绝把 `intent=BUSINESS_QUERY` 与具体 `capability` 透传到审计与指标；统一先做参数 Schema/未知参数/trim 校验，再做领域对象格式校验，最后做账号授权与延迟凭据签发。

### 应顺手清理的 P2 遗留与未关闭门槛

1. **SP-P2-1（清理旧路由遗留 API）**：[CapabilityPromptRenderer.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/CapabilityPromptRenderer.java#L15-L17) 的 `renderEmpty()` 在全仓生产代码 0 处调用，为已删除词法路由 `NO_MATCH` 的遗留，应删除（全新框架不保留无用接口）。
2. **SP-P2-2（清理不可达死代码）**：[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L241-L243) `answer(...)` 中的 `if (CAPABILITIES_CAPABILITY.equals(data.capability()))` 不可达（`CAPABILITY_DISCOVERY` 已在 L77–81 返回），应删除。
3. **SP-P2-3（评测隔离与未关闭门槛）**：[MdsPlannerContextTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerContextTest.java#L51-L66) 在单元测试中顺手写盘导出评测 fixture，建议与独立导出步骤解耦；32 项真实模型语义评测（`samples/mds-assistant/evals`）及生产 MCP 门槛仍未运行/关闭，本轮结论仅覆盖代码确定性边界，不代表真实模型语义质量或生产上线通过。

以下为改造前的审计历史，含 Stage 0 MCP 等未在本轮扩改的复核事实。涉及旧路由类、旧语义护栏、旧测试驱动或旧状态的描述仅用于追溯，不描述当前代码；生产 MCP 验收缺口仍保留。

---

# 业务能力分级路由架构方案审核记录（2026-12-03）

> **状态**：历史设计、修复自验与独立审核原文保留，v9 不升版。2026-12-05 Codex 已按通用结构方案修复 B-R7/B-R8：保留目标事实与合法性、统一有效/忽略/修饰语角色、按能力确认全局范围，并在凭据前生成授权执行计划。26 组固定提案矩阵 **7,201/7,201 通过**；9 模块 Maven **480 项记录 / 472 通过 / 8 跳过 / 0 失败 / 0 错误**，格式通过；7 个定向授权变异全部检出。B-R7/B-R8 为“本轮修复与回归通过，待独立复核”，不宣称自然语言穷尽。B-R9/B-R10/C-1 维持原范围关闭；B-V1 与生产 MCP 门槛仍未关闭。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。最新以[结构修复与回归](#codex-routing-structural-fix-20261205)为准。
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

<a id="gemini-stage-b-lexical-routing-20261204"></a>
### Gemini：Stage B 内部 Web Planner 扁平 LEXICAL 路由与硬预算落地（2026-12-04）

面向开发阶段“21 项能力全量入 Prompt 膨胀、推理慢”的问题，按冻结设计稿 v9（§3.2、§4.2、§4.3、§5.2、§5.3）落地 Stage B（仅限内部 Web Planner 路径，MCP 路径零改动，不实现且显式禁闭 `HYBRID` / Embedding）：

1. **框架层（`agent-platform-core`，纯 JDK 零外部/业务依赖）**：
   - 新增 `CapabilityRoutingMode`、`SelectionStatus`、`FallbackReason`、`SelectionRequest`、`SelectionResult`（构造期强制状态/候选/模式/退化原因全部不变量）、`CapabilityCandidateSelector`、`LexicalCapabilityCandidateSelector`（基于纯 Shannon IDF 加权的 ASCII/CJK 二元组词法评分，自动将全目录通用词权重归零而无硬编码词表；当前问句直接命中优先，仅无命中时辅助参考最近历史问句，绝不凑数补满）、`CapabilityRouter`（`AUTO` 在目录满足硬预算时用 `FULL`、超预算切扁平 `LEXICAL`；显式 `FULL` 超预算与显式 `HYBRID` 均 fail-closed），并为 `CapabilityPromptRenderer` 补充 `renderEmpty()`。
2. **业务接入层（`samples/mds-assistant`）**：
   - `MdsAssistant` 新增 `mds.planner.routing.*` 配置（默认 `mode=auto`、`max-candidates=6`、`max-capability-tokens=1200`、`lexical.relevance-threshold=0.10`、`embedding.enabled=false`），绑定 `JTokkitTokenCountEstimator`；配置 `mode=HYBRID` 或 `embedding.enabled=true` 时启动即抛 `IllegalStateException` fail-closed。
   - `MdsBusinessQuery` 接入 `CapabilityRouter`：`NO_MATCH` 时业务能力段为空但保留 `assistant.capabilities` 与 `knowledge.qa` 顶层元意图；在业务澄清与参数/标识校验前先执行 `rendered.includedIds()` scope gate（修补了被剪枝能力提前落入 `resolveIdent` 误报 `QUERY_CLARIFY` 的探测旁路），确保被剪枝或 `NO_MATCH` 下的幻觉 `BUSINESS_QUERY` 均以 `QUERY_UNSUPPORTED` 拒绝且零凭据、零 MDS 下游调用。
3. **验证与静态检查结果**：
   - **32 条业务基线校准**（`MdsPlannerRoutingTest` 读取 [cases.json](validation/mds-planner-live-2026-12-02/cases.json) + `JTokkitTokenCountEstimator`）：完整 21 项目录 `2,083` tokens；默认 `AUTO -> LEXICAL` 均值 `527.8` tokens（**-74.7%**）、峰值 `769` tokens（`<= 1,200`），**Recall@6 = 32/32（100%，0 misses）**；无关闲聊问句稳定 `NO_MATCH`（0 业务 tokens）。
   - **9 模块全量回归与格式校验**：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部 `BUILD SUCCESS`（新增 `CapabilityRouterTest` 7 项、`MdsPlannerRoutingTest` 6 项；`mds-assistant` 152 项运行 / 146 通过 / 6 跳过 / 0 失败错误）。
   - **维护性静态检查**：`crapper --no-coverage` 显示全部新增/修改生产方法最大圈复杂度 CC=8（无 CC >= 10）；`dryer --threshold 0.8` 报告 0 重复候选；未采集覆盖率亦未执行变异测试。

<a id="codex-stage-b-routing-review-20261204"></a>
### Codex：Stage B 当前代码与设计 §8 独立审核（2026-12-04）

**审核结论：当前 AUTO/LEXICAL 实现验收未通过，2 项框架 P1 待修复；预算与执行边界机制核验通过。** 审核对象为 HEAD `7f83c43` 加当前未提交工作树中的新路由实现，并非仅审核 HEAD。此次更新审核与设计文档，未修改生产代码或现役测试；设计契约保持 v9。上文 Gemini 实施段作为实施记录保留，其中“无关闲聊稳定 NO_MATCH”仅有无历史测试支持，不能作为完整行为结论。

#### 1. 已确认的实现边界

- core 保持纯 JDK，AUTO 在全量目录超预算时切 LEXICAL；显式 FULL 超预算抛错，HYBRID 与 Embedding 在当前业务装配中禁止启用。
- 实际渲染候选与 SelectionResult 同步；MdsBusinessQuery 对未入选 BUSINESS_QUERY 在业务参数/澄清、凭据获取和业务执行前拒绝。该 scope 护栏应保留，即使候选算法存在召回问题也不得绕过。
- NO_MATCH 的业务能力段为空，顶层能力发现与可选知识问答仍可被 Planner 选择；MCP 的固定暴露与执行路径不依赖本次候选路由。

#### 2. B-R1 / P1：未判定省略指代便使用历史，明确新话题继承旧业务候选（未关闭）

**位置与归因**：框架 `LexicalCapabilityCandidateSelector.select`（[源码第 30–43 行](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/LexicalCapabilityCandidateSelector.java#L30)）在当前问句无命中且历史非空时直接重排；`tokenizeHistory`（第 119–122 行）合并当前问句与最近历史，没有 §4.3 要求的“确有省略指代且历史有助于补全”准入。MdsBusinessQuery 将历史问句传入选择器，并未提供独立的可信准入决定。这是通用历史使用契约的实现缺口，不能依赖小模型在后续再纠偏。

**独立复现（默认 AUTO / K=6 / 预算=1200 / 阈值=0.10；未调用模型）**：

| 当前问句 | 最近历史 | 结果 |
| --- | --- | --- |
| 今天上海天气怎么样？ | 无 | NO_MATCH，0 tokens |
| 今天上海天气怎么样？ | 查询设备 EQ_A.0 的主数据 | MATCHED，[equipment.master, equipment.list]，142 tokens |
| 请给我讲一个笑话 | 查询流程 FLOW_A.0 的详情 | MATCHED，[flow.detail, flow.step.overview, flow.versions, flow.deployment, cpo.flow.detail]，466 tokens |
| 谢谢 | 查询步骤 STEP_A.0 的主数据 | MATCHED，6 项业务候选，725 tokens |

**影响**：当前闲聊/新话题已无法保持设计约定的 NO_MATCH，业务提示和候选白名单被上一轮污染，增加误规划机会。该证据没有证明越权或真实下游调用，不能夸大为授权绕过。现有 `offTopicQueriesReturnNoMatchWithZeroBusinessTokens`（MdsPlannerRoutingTest 第 157–166 行）全部传空历史，因此未覆盖反例。

**关闭标准**：按 v9 明确历史可辅助的可信决定及唯一决策位置，框架消费并执行；拒绝新主题的历史注入，允许真实省略补全，并保留当前明确业务命中优先。新增带历史天气/闲聊、明确业务换题与省略追问的行为回归，不能把“无匹配”用作“确有指代”的替代判据。

#### 3. B-R2 / P1：当前问句的通用词命中阻止历史补全，正确能力被硬剪枝（未关闭）

**位置与归因**：同一 `select` 方法只在 `matched.isEmpty()` 时参考历史；“详情”等通用词在其他对象域的命中被直接当作足够的当前匹配。框架未区分明确新主题和仍需消解指代的弱匹配，与 §4.3 允许历史辅助真实省略请求的契约不符。

**独立复现**：历史为“查询步骤 STEP_A.0 的主数据”，当前为“那它的详情呢”。当前 AUTO 返回：

`[flow.detail, cpo.flow.detail, lrcp.detail, edc.plan.detail, edc.spec.detail]`（473 tokens），缺少正确目标 `step.master`；有无上述历史，候选完全相同。随后在同一元数据/执行器上注入固定合法 Proposal（`BUSINESS_QUERY / step.master / ident=STEP_A.0`）：

| 对照 | 观察结果 |
| --- | --- |
| 默认 AUTO | QUERY_UNSUPPORTED；凭据供应器 0 次，mock MdsQueries 0 次 |
| FULL（预算 3000，可容纳同一完整目录） | 同一计划返回 BUSINESS_QUERY；凭据供应器 1 次，mock stepMaster 1 次 |

两组均不调用模型或真实 HTTP。FULL 在明确允许的预算内运行；没有放宽 AUTO 的执行 scope。相同合法计划只因候选集合而有不同结果，说明正确能力在模型之前被代码剪掉，**不能记为小模型能力问题**。当前 scope 拒绝本身正确，但安全拒绝不等于请求功能正确。

**关闭标准**：在模型前对真实省略追问保留所指对象域的候选，同时保证明确新主题不会被历史覆盖，按预算收敛；将该追问及跨对象域反例加入持久回归。不得通过允许未入选能力执行、直接扩大白名单或吞掉拒绝码关闭此项。B-R1 与 B-R2 应围绕同一历史准入/补全契约修复，避免分别叠加相互冲突的规则。

#### 4. B-V1：新策略真实模型对照与黄金集尚未补齐（验证门槛，未关闭）

32/32 仅证明已有 32 条 BUSINESS_QUERY 的目标 ID 在候选内，不证明模型选对、参数正确或最终业务结果正确。大量既有业务回归仍使用 `defaultFullRouter` 便利构造器；新增候选集测试不能替代默认 AUTO 的端到端验证。既有 L-14 6/6 在本次路由改动前的 FULL 实现上取得，不能自动覆盖 AUTO/LEXICAL。

关闭此项须扩充黄金集，涵盖简称、真实省略追问、带历史的新话题、对象边界与超范围请求，并在同轮同模型/配置下逐案比较 FULL 与 LEXICAL 的候选召回、能力选择、原话参数、拒绝/澄清、planPass 与时延。不得将 Token 下降 74.7% 当作已证明的时延或业务正确率收益。真实 FULL 对照需配置可容纳完整目录的预算，保留预算明细。

归因按层记录：正确能力在候选阶段丢失属于框架/业务路由缺陷；候选正确而模型返回错误意图、能力或参数才可记录模型误判；模型误判仍须用固定错误 Proposal 测试业务校验、scope 与凭据/下游短路是否兜住。依赖不可用、权限和凭据异常分别记录环境或业务执行问题。本轮未调用真实模型，不新增小模型能力判定。

#### 5. 本轮验证与证据范围

执行（JAVA_HOME 为 `C:\Users\roggie\.jdks\temurin-25.0.4.1`，离线 Maven）：

`mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate`

9 个 reactor 模块全部 BUILD SUCCESS，格式校验通过。Surefire 汇总：**456 项运行 / 448 通过 / 8 跳过 / 0 失败 / 0 错误**；其中 core 30 项、MCP adapter 35 项、mds-assistant 152 项（146 通过、6 跳过）。新增 CapabilityRouterTest 7 项与 MdsPlannerRoutingTest 6 项均通过；通过结果未覆盖上述反例。[完整 Maven 日志](../samples/mds-assistant/target/codex-routing-review-20261204-maven.log)。

[独立探针 RoutingReviewProbe.java](../samples/mds-assistant/target/codex-routing-review-20261204/RoutingReviewProbe.java) 使用本轮 Surefire XML 的 java.class.path 编译执行（`javac -encoding UTF-8 -cp $probeClasspath -d "$reviewDir/classes" "$reviewDir/RoutingReviewProbe.java"`，随后运行 `quick.start.boot.mdsassistant.RoutingReviewProbe`）；[UTF-8 输出](../samples/mds-assistant/target/codex-routing-review-20261204/routing-probe.log)保留 40 组 query/history 路由结果、基线复算及固定 Proposal 对照。关键输出已固化于上文及下列摘要：

`BASELINE count=32 recalled=32 fullTokens=2083 average=527.78125 peak=769`

`PASS autoRejectedValidFollowup=true fullControlPassed=true modelCalls=0 realHttpCalls=0`

探针为本地临时核验产物，target 清理后源码/日志会消失，不冒充新增持久回归。基线读取的 `docs/validation/mds-planner-live-2026-12-02/cases.json` 及相关新路由文件在本轮审核时尚未跟踪；后续交付必须一并包含所需夹具，并在干净检出中验证，当前通过结论限定于该工作树。

按 ub-mode 复跑静态检查：8 个新增 core 文件、CapabilityPromptRenderer、MdsAssistant 与 MdsBusinessQuery 共 11 个生产文件，`crapper --no-coverage` 最大 CC=8（CRAP/覆盖率 N/A）；`dryer --threshold 0.8` 无重复候选。[crapper 日志](../samples/mds-assistant/target/codex-routing-review-20261204/crapper.log)、[dryer 日志](../samples/mds-assistant/target/codex-routing-review-20261204/dryer.log)。`mutator --scan` 对其中含可扫描方法的 7 个文件仅枚举变异点，未执行变异体或新增覆盖率采集；扫描中的 covered/uncovered 标记不作为本轮覆盖率测量结论。[扫描日志](../samples/mds-assistant/target/codex-routing-review-20261204/mutator-scan.log)。不宣称变异测试通过或所有方法 CRAP < 10。

#### 6. 文档同步与操作记录

1. 保留本轮开始时两份文档的快照，检查当前源码、路由配置与新增回归，防止覆盖已有未提交修改。
2. 重跑 9 模块回归与格式校验；编译独立探针，复算基线，并以固定合法计划及 FULL 对照定位失败层。
3. 复跑范围内复杂度、重复与变异点扫描，仅报告实际测量范围。
4. 回写设计 §8.2 与本节，修正两份文档顶部过期状态及设计 §8.1 的 L-14 未完成说法；既有 FULL 的 6/6 与新策略待验证分别记录，设计不升版，生产门控不放行。
5. 本轮只更新两份对应文档；全局 `encoding_guard.py --check-question-runs` 检查 2 文件均通过，`git diff --check` 通过；核对 status/diff/cached 后确认暂存区为空，不将既有工作树修改混入提交。未运行真实模型、MDS、MCP 或更改默认路由配置。

<a id="gemini-stage-b-br1-br2-fix-20261204"></a>
### Gemini：B-R1 / B-R2 统一历史准入契约修复与 TDD 回归（2026-12-04，待 Codex 复核）

按 `/ub-mode` 与 Codex 审核建议，先编写针对 B-R1 与 B-R2 的 TDD 失败回归并确认复现（`offTopicAndNewTopicWithBusinessHistoryDoNotInheritPriorCandidates` 因天气问句继承 `equipment.master` 落入 `QUERY_CLARIFY`；`ellipticalFollowUpWithGenericCueRetainsReferencedDomainUnderAutoRouting` 因 `step.master` 被剪枝在 `MdsBusinessQuery.run` 抛出 `QUERY_UNSUPPORTED`），再围绕**单一历史准入/补全契约**一次性收口两项 P1，不叠加冲突规则、不向 core 引入领域词表、不放宽执行 scope：

1. **框架契约收口（`agent-platform-core`）**：
   - `SelectionRequest` 新增显式 `boolean historyAssistAllowed` 字段及 `standalone(...)` / `followUp(...)` 工厂方法，移除易误用的 3 参 `(query, recentUserQuestions, maxCandidates)` 构造器，并在构造期强制 `historyAssistAllowed == true` 时 `recentUserQuestions` 必非空；`CapabilityRouter.routeLexical` 透传 `historyAssistAllowed`。
   - `LexicalCapabilityCandidateSelector` 在 `historyAssistAllowed == false` 时严格忽略 `recentUserQuestions`（彻底阻断 B-R1 历史污染），删除废弃的 `tokenizeHistory`；在 `historyAssistAllowed == true` 时采用 `min(1.0, currentScore + 0.35 * historyScore)` 组合评分：当前强直接命中（`> 0.35`）始终优先于纯历史匹配，同时在当前问句仅含“详情”等弱通用词时仍可靠保留被指代的上一轮对象域能力（解决 B-R2）。
2. **业务唯一准入决策点（`samples/mds-assistant`）**：
   - `MdsBusinessQuery` 新增 `buildSelectionRequest(message, history, maxCandidates)` / `shouldAssistWithHistory` 作为唯一省略指代准入判断：仅当存在非空历史、当前问句不含新显式业务标识（`EXPLICIT_BUSINESS_IDENT`）且显式出现指代词（`ANAPHORIC_REFERENCE`）时构造 `SelectionRequest.followUp(...)`，否则一律构造 `SelectionRequest.standalone(...)`。
3. **验证与静态检查证据**：
   - **持久行为回归**：`CapabilityRouterTest`（8/8，新增 `selectionRequestRejectsHistoryAssistWithoutNonBlankHistory` 与 `historyAssistAllowed=false/true` 对照）与 `MdsPlannerRoutingTest`（8/8，覆盖 Codex 全部 3 组带历史闲聊反例 + 明确业务换题 + “那它的详情呢”固定合法计划 `stepMaster` 执行回归 + 4 组跨对象域省略追问 + 32/32 基线 Recall@6，且基线测试改经 `MdsBusinessQuery.buildSelectionRequest` 同源调用）。
   - **9 模块全量回归与格式校验**：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部 `BUILD SUCCESS`，Surefire 汇总 **459 项运行 / 451 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31 / MCP adapter 35 / mds-assistant 154（148 通过、6 跳过））。
   - **维护性静态检查**：同口径 11 个生产文件 `crapper --no-coverage` 最大 CC=8（`shouldAssistWithHistory` CC=6、`buildSelectionRequest` CC=4、`select` CC=4、`combinedScore` CC=3；未采集覆盖率亦未执行变异测试），`dryer --threshold 0.8` 报 0 重复候选。
   - **未关闭边界**：**B-V1**（扩展黄金集与同轮真实模型 `FULL` vs `LEXICAL` 对照）以及生产 MCP 门控均保持未关闭，设计契约维持 v9 不升版，不进入 Stage A，不触碰 MCP 路径与 `HYBRID`。

<a id="codex-stage-b-history-rereview-20261204"></a>
### Codex：B-R1/B-R2 历史准入修复独立复核（2026-12-04）

**结论：认可框架契约调整与原始反例修复，B-R1/B-R2 的功能关闭条件仍未满足。当前扩展反例定位在业务准入判断，不能继续统称为 2 项框架缺陷，也不能归因小模型。** 同轮真实模型与扩展黄金集 B-V1、生产 MCP 门槛继续未关闭，设计不升版、不进入 Stage A。本轮审核对象仍为 HEAD `7f83c43` 加未提交工作树，复核期间 4 个核心受审源码的 SHA-256 前后保持一致。

#### 1. 已通过的修复范围

- SelectionRequest 新增显式 historyAssistAllowed，构造时拒绝“允许历史但没有非空历史问句”；移除原 3 参构造，提供 standalone/followUp 工厂。
- CapabilityRouter 在限制 maxCandidates 时透传开关；LexicalCapabilityCandidateSelector 在 false 时忽略历史，在 true 时使用 `min(1, currentScore + 0.35 * historyScore)`。未向 core 引入业务词表，未放宽执行 scope。
- 新持久测试覆盖原始带历史天气/笑话/谢谢反例、明确业务换题、“那它的详情呢”固定合法计划及 4 组跨对象域追问。CapabilityRouterTest 8 项、MdsPlannerRoutingTest 8 项均通过；独立探针也确认步骤历史后的原始详情追问已可执行，凭据和 mock stepMaster 各 1 次。

上述证据支持“框架按可信开关工作”和“原始反例已修复”，不能支持业务判断已覆盖所有省略/新主题边界。当前实现的共同前提是：**任意指代词出现且未命中某类 ASCII 片段，即足以判定可继承上一轮业务语义**。这一等价关系仍不成立；影响业务准入、框架候选和模型后业务执行三处，其中业务层持有准入决定。应先修正这一前提及业务标识识别来源，避免继续叠加天气黑名单或逐个数量例外。

#### 2. B-R1 / P1：带指代词的新主题仍被当作业务追问，错误计划可触发业务执行（继续未关闭）

**位置**：MdsBusinessQuery 的 [ANAPHORIC_REFERENCE，第 45–47 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L45) 与 [shouldAssistWithHistory，第 191–198 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L191)。代码只检查指代词是否出现，没有验证其所指是否为上一轮业务对象；“这个周末”中的“这个”、天气句中的“它”也会开启业务历史。

**独立复现**：最近历史为“查询步骤 STEP_A.0 的主数据”。默认 AUTO / K=6 / 预算 1200 / 阈值 0.10：

| 当前问句 | 无历史对照 | 带上述业务历史 |
| --- | --- | --- |
| 这个周末上海天气怎么样？ | assist=false，NO_MATCH，0 tokens | assist=true，MATCHED，295 tokens |
| 这个笑话再讲一个 | assist=false，NO_MATCH，0 tokens | assist=true，MATCHED，295 tokens |
| 今天上海天气怎么样，它会下雨吗？ | assist=false，NO_MATCH，0 tokens | assist=true，MATCHED，295 tokens |

带历史时均召回 `[step.master, cpo.operation.overview, product.process.overview]`。进一步对第一个天气问题人为注入结构合法、语义错误的 `BUSINESS_QUERY / step.master / ident=STEP_A.0`：当前 scope、原话/历史标识护栏均放行，返回 BUSINESS_QUERY，凭据供应器 1 次、mock stepMaster 1 次。相同阶段没有真实模型或 HTTP 调用；该实验是错误 Proposal 注入，证明现有代码未兜住这一类误规划，**不能说真实小模型已经发生该误判，也不能说已证明真实越权查询**。

**归因与关闭标准**：框架忠实消费业务层错误授予的 true，残留缺陷定位业务准入。须区分新主题中的一般指代与确实指向历史业务对象的省略，将上述变体及明确业务换题纳入持久行为测试；对这类明确非业务问题注入错误业务 Proposal，确保业务凭据与下游调用为 0，同时不破坏真实追问。修复时保持开关决策唯一，不以扩大/绕过 scope 代替语义准入。

#### 3. B-R2 / P1：数量被误当作新业务标识，合法追问再次漏召回（扩展场景未关闭）

**位置**：MdsBusinessQuery 的 [EXPLICIT_BUSINESS_IDENT，第 49–50 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L49) 与 [shouldAssistWithHistory，第 195–196 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L195)。正则匹配含数字或点/下划线的 ASCII 片段，纯数字 `10`、`20` 也满足；没有业务对象标识上下文便关闭历史辅助。

**独立复现**：保持上述步骤历史及同一合法 `step.master / ident=STEP_A.0` Proposal：

| 当前问句与策略 | 选择/执行结果 | 凭据 / mock 查询次数 |
| --- | --- | --- |
| 那它的详情呢，AUTO | assist=true，含 step.master，BUSINESS_QUERY | 1 / 1 |
| 那它的详情呢，最多10条，AUTO | assist=false，NO_MATCH，QUERY_UNSUPPORTED | 0 / 0 |
| 那它的详情呢，显示前20条，AUTO | assist=false，NO_MATCH | 未注入计划，仅核验候选 |
| 那它的详情呢，最多10条，FULL（预算 3000） | 同一合法计划返回 BUSINESS_QUERY | 1 / 1 |

数量修饰不是用户提供了新对象标识；FULL 对照说明请求未因业务参数校验而无效。AUTO 的安全拒绝按 scope 契约正确，功能失败发生在此前业务准入错误地清空了历史，不能归因模型选错或参数幻觉。

**关闭标准**：由业务语义明确识别新对象标识，区分数量与展示修饰，同时继续拒绝历史覆盖当前明确新标识。补齐带数量追问及真正新标识换题的持久行为对照，保留预算和候选白名单，不允许未入选 ID 执行。本轮 B-R2 的原始框架漏召回已修复；其扩展追问验收仍有业务层缺口。

#### 4. 本轮验证、限制与操作记录

以 JDK 25 执行 `mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate`，9 个 reactor 模块 BUILD SUCCESS，格式校验通过：**459 项运行 / 451 通过 / 8 跳过 / 0 失败 / 0 错误**。其中 core 31、MCP adapter 35、mds-assistant 154（148 通过、6 跳过）；32 条业务基线的 Recall@6 与预算断言继续通过。上述新边界未在持久回归中覆盖，因此回归通过与两项发现同时成立。[本轮 Maven 日志](../samples/mds-assistant/target/codex-routing-rereview-20261204-maven.log)。

[RoutingReReviewProbe.java](../samples/mds-assistant/target/codex-routing-rereview-20261204/RoutingReReviewProbe.java) 使用当前 Surefire XML 的 java.class.path 编译，所有请求经 MdsBusinessQuery.buildSelectionRequest 构造。探针记录 44 组带历史路由、3 组无历史对照、原始/带数量追问的固定合法计划，以及天气错误 Proposal 和 FULL 对照；逐次断言候选与实际渲染一致且不超过 1200 tokens。模型调用、真实 HTTP 均为 0。[UTF-8 探针日志](../samples/mds-assistant/target/codex-routing-rereview-20261204/routing-probe.log)，[受审源码 SHA-256 快照](../samples/mds-assistant/target/codex-routing-rereview-20261204/source-snapshot.json)。编译命令为 `javac -encoding UTF-8 -cp $probeClasspath -d "$reviewDir/classes" "$reviewDir/RoutingReReviewProbe.java"`，运行主类 `quick.start.boot.mdsassistant.RoutingReReviewProbe`。target 为本地临时产物，清理后消失；关键反例及结果已固化于本节，不冒充新增持久回归。

按 ub-mode 对同口径 11 个生产文件（8 个新增 core 文件、CapabilityPromptRenderer、MdsAssistant、MdsBusinessQuery）复跑：`crapper --no-coverage` 最大 CC=8，`dryer --threshold 0.8` 无重复候选；`mutator --scan` 仅枚举变异点，未执行变异体或采集新覆盖率，不宣称 CRAP/覆盖率/变异测试达标。[crapper](../samples/mds-assistant/target/codex-routing-rereview-20261204/crapper.log)、[dryer](../samples/mds-assistant/target/codex-routing-rereview-20261204/dryer.log)、[mutator 扫描](../samples/mds-assistant/target/codex-routing-rereview-20261204/mutator-scan.log)。B-V1 的同轮真实模型对照、扩展黄金集和生产门控保持原状态。

本轮操作：保留文档快照并核对最新修复 → 重跑回归与格式 → 编译探针，分别验证原始修复、新主题错误计划和带数量追问 FULL 对照 → 复跑范围内静态工具 → 核对受审源码未变 → 更新两份文档的当前结论，保留旧审核/修复记录。仅本地文档回写，未修改生产代码、现役测试或路由配置；未清理仍使用中的工作树，未将既有未提交修改混入提交。交付检查限定本轮两份文档，全局 `encoding_guard.py --check-question-runs` 检查 2 文件均通过，`git diff --check` 通过；暂存区为空。

<a id="gemini-stage-b-br1-br2-business-gate-fix-20261204"></a>
### Gemini：B-R1 / B-R2 业务准入前提修正与 TDD 回归（2026-12-04，待 Codex 复核）

针对 Codex 复核指出的共同错误前提（把“任意指代词出现且未命中任意含数字 ASCII 片段”直接等同于可继承上一轮业务语义），按 `/ub-mode`（Attack the Premise + TDD + One decision in one place）先在 `MdsPlannerRoutingTest` 写入全部扩展反例并运行确认先红（`"这个周末上海天气怎么样？"` 注入错误 `step.master` 计划后穿透 scope 直接调用了 mock `stepMaster`；`"那它的详情呢，最多10条"` 被 `EXPLICIT_BUSINESS_IDENT` 误判后抛出 `QUERY_UNSUPPORTED`），随后仅在业务层完成根因收口（不动已通过复核的 `agent-platform-core`、不加天气黑名单、不加数量特例表、不放宽执行 scope）：

1. **显式对象标识单一规则源（[MdsObjectType.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java)）**：
   - 新增 `isExplicitObjectIdentToken(String token)`，复用 `MdsObjectType` 权威 `VERSIONED_FULL_PATTERN` / `NAMESPACED_VERSIONED_FULL_PATTERN` / `SEGMENT_PATTERN`，要求词元同时包含 ASCII 字母与数字/下划线/点号（至少 2 字符），从语法根源区分真实 MDS 对象标识（`EQP01`、`P1`、`CN_001`、`LRCP_A`、`FLOW_B.0`、`NS1.RCP_A.0`）与纯数量/日期/领域简称（`10`、`20`、`100`、`3.14`、`2026-12-04`、`EDC`、`CPO`、`LRCP`）。
2. **业务历史准入前提修正（[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java)）**：
   - 移除 ad-hoc `EXPLICIT_BUSINESS_IDENT`，由 `hasExplicitObjectIdent(message)` 直接委托 `MdsObjectType::isExplicitObjectIdentToken`。
   - 收窄 `ANAPHORIC_REFERENCE` 中 `这个/那个/该` 的匹配边界（仅匹配 MDS 对象名词或独立指代助词，排除“这个周末”“这个笑话”等非业务定语），并在 `shouldAssistWithHistory` 中要求同时命中 MDS 业务查询/属性语义线索 `BUSINESS_QUERY_CUE`（阻断“今天上海天气怎么样，它会下雨吗？”与“这个周末查看一下天气，它是否会下雨？”等带代词新主题）。
3. **验证与静态检查证据**：
   - **TDD 持久行为回归**：[MdsPlannerRoutingTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerRoutingTest.java)（9/9）覆盖全部 7 组带历史闲聊/天气/笑话反例（含向天气/笑话问句注入错误 `step.master` 计划验证 `QUERY_UNSUPPORTED` + 0 凭据 + 0 MDS 调用）、明确新业务换题与带新标识+代词换题（`"查询设备 EQP01 的主数据，顺便看看它的配方"` 不继承 `STEP_A.0`）、`"那它的详情呢"` / `"那它的详情呢，最多10条"` / `"那它的详情呢，显示前20条"` 执行 `step.master` 验证、4 组跨对象域追问、`MdsObjectType.isExplicitObjectIdentToken` 正反例与 32/32 基线 Recall@6。
   - **9 模块全量回归与格式校验**：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部 `BUILD SUCCESS`，Surefire 汇总 **460 项运行 / 452 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31 / MCP adapter 35 / mds-assistant 155（149 通过、6 跳过））。
   - **静态质量与编码守卫**：本轮修改方法 `shouldAssistWithHistory` CC=7、`isExplicitObjectIdentToken` CC=7、`hasExplicitObjectIdent` CC=1；原 11 文件最大 CC 维持 8，0 重复候选（`MdsObjectType` 既有未动方法 `resolveRecipe` CC=16 及 144–156 行重复为历史存量；未采集覆盖率、未执行变异体）。**B-V1**（真实模型 FULL vs LEXICAL 同轮对照与扩展黄金集）及生产 MCP 门控继续保持未关闭。

<a id="codex-stage-b-business-boundary-review-20261204"></a>
### Codex：业务准入修复与对象/参数继承边界复核（2026-12-04）

**结论：上一轮具体反例整改通过，但不能关闭 B-R1/B-R2；本轮定位到独立于候选准入的既有参数继承缺口，并发现无版本标识追问的既有 P2（B-R3）。** 所有失败以固定 Proposal 及 mock 业务查询复现，没有真实模型或 HTTP 调用。审核对象为 HEAD `7f83c43` 加当前工作树；core 的显式开关实现继续认可，残留问题归 MDS 业务边界。此次仅更新设计与审核文档，不替实现方修改代码、不升版。

#### 1. 上一轮修复已通过的范围

独立核对上一轮 4 组天气/笑话变体：当前均 assist=false、NO_MATCH，注入错误 step.master 计划后 QUERY_UNSUPPORTED、凭据与 mock 查询均 0。“那它的详情呢”“那它的详情呢，最多10条”“那它的详情呢，显示前20条”当前均能执行同一合法 step.master 计划，凭据与 mock stepMaster 各 1 次。EQP01 加代词的明确新对象问句也会关闭候选历史辅助。MdsPlannerRoutingTest 9 项、CapabilityRouterTest 8 项全部通过。

这些结果支持具体整改生效。它们尚未证明“历史辅助关闭后执行侧不再使用旧标识”，也未证明词元识别在所有当前句语境中正确；下一节的反例无需继续依赖天气句措辞。

#### 2. B-R1 / P1：候选历史准入关闭后，执行侧仍独立授权旧对象标识（未关闭）

**位置**：[MdsBusinessQuery.resolveIdent，第 368–390 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L368)。`mayInherit` 只要求 `currentVersioned.isEmpty() && previousIdent.isPresent()`，不消费 shouldAssistWithHistory / historyAssistAllowed，也不核对当前明确设备对象与旧步骤域是否一致。候选排序上的“禁止使用历史”不构成参数授权上的“禁止继承历史”。

**独立复现**：历史为“查询步骤 STEP_A.0 的主数据”，当前为“查询设备 EQP01 的主数据和类型”（甚至不含指代词）；固定错误 Proposal 为 `BUSINESS_QUERY / step.master / ident=STEP_A.0`。

| 对照 | 候选历史准入/候选 | 执行与调用次数 |
| --- | --- | --- |
| AUTO，带上述历史 | assist=false；step.master 因“类型/主数据”当前文本相似性仍在合法候选中 | BUSINESS_QUERY；凭据 1、mock stepMaster 1 |
| FULL（预算 3000），带同一历史 | 全目录在预算内 | 同一错误计划 BUSINESS_QUERY；凭据 1、mock stepMaster 1 |
| AUTO，无历史 | 同一当前问题与错误计划 | QUERY_CLARIFY；凭据 0、mock 查询 0 |

“查询设备 EQP01 的主数据，看看它的类型”也得到相同的 false 开关与错误执行结果。这里范围 scope 按现有候选集合正确工作；错误在于 **候选入选被当成足够的对象语义授权，而参数校验又从被当前新对象取代的历史中授权 STEP_A.0**。因此仅让标识识别返回 true、仅修改 historyAssistAllowed 或让个别问句恰好剪掉旧能力，都不能关闭此项。

当前 resolveIdent/identAuthorized 与 HEAD 的方法文本相同，说明是既有业务护栏缺口，此次通过更完整的闭环用例新定位，不能记作本轮新增回归。固定错误计划只模拟模型误规划；可证明代码兜底缺失，不能据此声称真实小模型已经误判、真实 MDS 已被调用或发生权限绕过。

**关闭标准**：在 MDS 请求入站一次确定当前明确对象及可引用的历史对象来源，使候选辅助与参数继承共享可信决定；明确请求新对象时，即便错误能力仍在候选中或使用 FULL，也必须拒绝旧对象计划且凭据/查询为 0。保留真实追问执行与作用域约束，不以收窄词法排名偶然遮蔽执行层问题。

此前 B-R1 的另一类边界也仍可复现：“今天上海天气的状态怎么样，它会下雨吗？”同时命中“它/状态”，历史开启并召回 step.master；固定错误计划同样执行。此项只作为词项共同出现不等于可信业务引用的补充证据，不建议逐句增加天气黑名单。

#### 3. B-R2 / P1：标识词形启发式与实际语法/当前语境不一致（未关闭）

**位置**：[MdsObjectType.isExplicitObjectIdentToken，第 119–128 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java#L119) 与 [MdsBusinessQuery.hasExplicitObjectIdent，第 202–207 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L202)。实际 EQUIPMENT.resolve 只要求 SEGMENT_PATTERN；新辅助函数额外要求长度至少 2 且同时含 ASCII 字母和数字/下划线/点号。复用正则常量没有消除新增条件与解析契约之间的差异，也不能判断词元在当前句中扮演的角色。

| 词元/当前语境 | 当前观察 |
| --- | --- |
| ABC、12345、A 作为设备标识 | EQUIPMENT.resolve 均接受；isExplicitObjectIdentToken 均 false。仅说明本地语法接受，不证明实机存在同名设备。 |
| 查询设备 ABC 的主数据，看看它的类型 | assist=true，旧 step.master 被历史抬到第一；注入 STEP_A.0 计划后执行，凭据/mock 查询各 1 次。12345 同样。 |
| 那它的详情呢，用UTF-8输出 | UTF-8 被当成显式对象标识，assist=false；AUTO 只余 edc.formula.detail，固定合法 step.master 计划 QUERY_UNSUPPORTED、调用 0。 |
| 同一 UTF-8 追问，FULL（预算 3000） | 同一合法计划 BUSINESS_QUERY，凭据/mock 查询各 1 次。 |

ABC/12345 的错误执行还叠加 B-R1 的执行护栏缺口，两项关闭必须分别验证：纠正候选辅助不能替代参数授权；修复参数授权也不能掩盖格式修饰造成的漏召回。

**关闭标准**：区分“语法允许的对象标识”“用户当前明确提供的对象”“输出/数量修饰”三类事实。对象语法继续复用 MdsObjectType，是否是当前业务对象须带业务语境解析，不能仅给所有 ASCII 词元添加词形前提；验证合法纯字母/纯数字标识的明确新对象用法、带格式和数量的真实追问，以及原有 EQP01/FLOW_A.0 对照。不以 UTF-8 等单词例外表或放宽未入选能力执行处理。

#### 4. B-R3 / P2：设备等无版本标识追问仅候选命中，正确计划仍被拒绝（新发现，既有缺口）

**位置**：[MdsBusinessQuery.previousIdent，第 443–448 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L443) 只从最近历史问句提取 versionedTokens。历史“查询设备 EQP01 的主数据”，当前“那它绑定的配方呢”；固定正确 Proposal 为 `equipment.recipe.overview / ident=EQP01`。AUTO 已包含该能力，FULL 对照也包含，但两组均在 resolveIdent 抛 QUERY_CLARIFY，凭据/查询均 0，因为 EQP01 不在当前原话且历史解析不接受无版本 ID。

该方法与 HEAD 一致，属于既有业务历史处理缺口；FULL 同样失败，不能归因新词法选择器或小模型。现有 MdsPlannerRoutingTest 的 crossDomainCases 对此只断言候选包含目标，不执行计划，因此不能据其通过宣称设备追问端到端可用。关闭须在可信业务对象上下文中按类型引用无版本标识，增加正确计划实际执行及多义/缺失来源的拒绝测试；不扫描任意历史或任意 ASCII 片段来猜测标识。

#### 5. 验证、维护性与操作记录

本轮 JDK 25 执行 `mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate`：9 模块 BUILD SUCCESS，格式校验通过；**460 项运行 / 452 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31、MCP adapter 35、mds-assistant 155，其中 149 通过、6 跳过），32 条基线候选召回与预算测试继续通过。[本轮 Maven 日志](../samples/mds-assistant/target/codex-routing-gate-review-20261204-maven.log)。新增观察不在既有持久回归范围内，测试通过与上述问题同时成立。

独立 [BusinessGateReviewProbe.java](../samples/mds-assistant/target/codex-routing-gate-review-20261204/BusinessGateReviewProbe.java) 经当前业务入口构造请求，记录 15 组路由/固定错误或合法计划、5 组对象语法对照、6 组 AUTO/FULL 执行对照、2 组无历史和 2 组设备追问执行对照；校验每次候选 ID 与渲染 ID 一致且不超过 1200 tokens。[UTF-8 日志](../samples/mds-assistant/target/codex-routing-gate-review-20261204/routing-probe.log)、[13 项确认观察断言](../samples/mds-assistant/target/codex-routing-gate-review-20261204/confirmed-observations.json)。断言确认的是当前修复结果与缺陷复现，不是安全验收通过。模型及真实 HTTP 调用均为 0。编译使用 Surefire java.class.path，`javac -encoding UTF-8 -cp $probeClasspath -d "$reviewDir/classes" "$reviewDir/BusinessGateReviewProbe.java"`，主类为 `quick.start.boot.mdsassistant.BusinessGateReviewProbe`。target 为本地临时产物，关键反例已固化于本节，不冒充持久回归。

本轮将 MdsObjectType 纳入原 11 文件工具范围，共 12 个生产文件：`crapper --no-coverage` 新增方法 isExplicitObjectIdentToken、shouldAssistWithHistory 的 CC 均为 7，原 11 文件最大 8；扩展范围整体最大 16（resolveRecipe）。`dryer --threshold 0.8` 报 1 组重复（resolvePlain/resolveVersioned，第 144–156 行）。经 git diff 核对，MdsObjectType 只增加辅助函数与两个 Pattern，复杂度 16 与重复属于 HEAD 既有方法，不是本次新增。`mutator --scan` 仅扫描；没有采集新覆盖率或执行变异体，不宣称 CRAP < 10、全范围无重复或变异测试通过。[crapper](../samples/mds-assistant/target/codex-routing-gate-review-20261204/crapper.log)、[dryer](../samples/mds-assistant/target/codex-routing-gate-review-20261204/dryer.log)、[扫描日志](../samples/mds-assistant/target/codex-routing-gate-review-20261204/mutator-scan.log)。

操作：读取最新修复与文档快照；CodeGraph MCP 返回 Transport closed 后按 skill 回退定向源码读取；重跑 9 模块与格式；独立探针对照原始整改、新明确对象、格式修饰及设备追问；比较 HEAD 确定既有/新增归因；复跑 12 文件静态工具；核对 [5 文件源码 SHA-256](../samples/mds-assistant/target/codex-routing-gate-review-20261204/source-snapshot.json) 未变化；仅回写两份对应文档，保留全部旧审核/修复记录。MCP、HYBRID、B-V1 真实模型验证及生产门控均未变更。交付检查对本轮两份文档运行全局 `encoding_guard.py --check-question-runs`，2 文件均通过；`git diff --check` 通过，暂存区为空，不将已有工作树修改混入提交。

<a id="gemini-stage-b-turn-context-unification-20261204"></a>
### Gemini：统一 MDS 请求对象/历史上下文收口 B-R1/B-R2/B-R3 与 TDD 回归（2026-12-04，待 Codex 复核）

按 `/ub-mode`（Attack the Premise + Foundational Thinking + TDD + Crapper）直击 Codex 指出的共同根因——候选路由与参数授权各自维护历史继承，且脱离语境用词形猜测对象角色。先在 `MdsPlannerRoutingTest` 写入 4 组失败行为回归并确认全部按 Codex 路径先红（`EQP01` 新对象穿透 `resolveIdent` 调用 mock `stepMaster`、“天气的状态，它会下雨吗”跨分句误启历史、“用UTF-8输出”误关历史拒掉 `step.master`、设备 `EQP01` 追问抛 `QUERY_CLARIFY`），随后以单一不可变值对象一次性收口三项问题（不动 `agent-platform-core`、不引入通用工作流层、不设天气/UTF-8 例外表、不放宽 scope）：

1. **新增统一对象/历史上下文（[MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java)）**：
   - `parseObjectMentions(text)` 按 MDS 10 类对象语境规则提取显式对象提及（复用 `MdsObjectType` 权威 `SEGMENT_PATTERN` / `VERSIONED_FULL_PATTERN` / `NAMESPACED_VERSIONED_FULL_PATTERN`），辅以独立含字母版本标识回退，天然识别 `设备 ABC` / `设备 12345` / `设备 A` / `设备 EQP01` / `流程 FLOW_B.0`，同时绝不将 `UTF-8` / `10` / `20` 误判为业务对象。
   - `isEllipticalBusinessFollowUp(message)` 改为按分句检查指代词与业务查询线索的同句共现，阻断“今天上海天气的状态怎么样，它会下雨吗？”跨分句误匹配。
   - `singlePreviousMention(history)` 对上一轮问题执行同源对象解析（仅唯一对象生效，多对象歧义 fail-closed）；`inheritedMentionFor(capabilityId, objectType)` 强制在 `historyAssistAllowed == true` 下校验目标能力与历史对象类型匹配（支持无版本设备追问并拦截跨类型误用）。
2. **业务消费端统一收口与减法（[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java)、[MdsObjectType.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java)）**：
   - `MdsBusinessQuery.run` 入站一次构造 `MdsTurnContext`，候选路由（`toSelectionRequest`）与参数继承/授权（`resolveIdent`）共同消费同一上下文，删除分散的 `shouldAssistWithHistory` / `hasExplicitObjectIdent` / `versionedTokens` / `isVersionedToken` / `previousIdent`。
   - 撤销 `MdsObjectType` 中脱离语境的 `isExplicitObjectIdentToken` 词形启发式，`MdsObjectType.java` 恢复至 `HEAD` 零 diff。
3. **验证与静态质量证据**：
   - **TDD 持久行为回归**：[MdsPlannerRoutingTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerRoutingTest.java)（11/11）完整覆盖：8 组带历史天气/笑话/谢谢反例（含“天气的状态，它会下雨吗”）；`EQP01`/`ABC`/`12345`/`A` 新对象在 AUTO 与 FULL 下均拒绝旧 `STEP_A.0` 计划且 0 凭据/0 查询；`"最多10条"` / `"显示前20条"` / `"用UTF-8输出"` 追问执行 `step.master`；设备 `EQP01` 追问 `"那它绑定的配方呢"` 在 AUTO 与 FULL 下端到端执行 `equipment.recipe.overview`，并对跨类型（`flow.versions`）与多设备歧义历史断言 `QUERY_CLARIFY` + 0 凭据；以及 32/32 基线 Recall@6 与硬预算。
   - **9 模块全量回归与格式校验**：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部 `BUILD SUCCESS`，Surefire 汇总 **462 项运行 / 454 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31 / MCP adapter 35 / mds-assistant 157：151 通过、6 跳过）。
   - **静态质量（Crapper/Dryer）**：初版扫描发现 `MdsTurnContext.inheritedMentionFor` 与 `parseObjectMentions` 均为 CC=10，随即拆分为 `matchesCapabilityType` / `collectTypedMentions` / `collectStandaloneVersionedMentions`；复跑全部 12 个 Stage B 生产文件 `crapper --no-coverage` 最大 CC=8（`MdsTurnContext` 最高 CC=5），`dryer --threshold 0.8` 0 重复候选（未采集覆盖率、未执行变异体）。**B-V1**（真实模型 FULL vs LEXICAL 同轮对照与扩展黄金集）及生产 MCP 门控继续未关闭。

<a id="codex-stage-b-turn-context-review-20261204"></a>
### Codex：统一对象上下文修复独立复核（2026-12-04）

**结论：原 B-R1/B-R2/B-R3 按已记录归因与验收用例通过并关闭；当前对象类型授权与对象身份去重仍有两个新的业务 P1（B-R4/B-R5），Stage B 当前实现验收未通过。** 本轮审核 HEAD `7f83c43` 加当前工作树，复核期间 5 个受审源码的 SHA-256 保持一致；不修改生产实现、现役测试或 v9 设计契约。

#### 1. 原整改验收

- **B-R1 关闭**：MdsBusinessQuery 入站一次 resolve MdsTurnContext，候选路由与参数继承共同消费；对步骤历史后的新设备 EQP01/ABC/12345/A 请求，即使 step.master 仍在候选内，AUTO/FULL 均拒绝旧 STEP_A.0，凭据/mock 查询均 0。跨分句天气反例亦阻止错误业务执行。
- **B-R2 关闭**：MdsObjectType 的词形辅助函数已撤销、文件对 HEAD 零 diff；设备语境中纯字母/数字标识可识别；“那它的详情呢，用UTF-8输出”与“最多10条”追问在 AUTO/FULL 均执行合法 step.master，凭据/mock 查询各 1 次。持久回归还覆盖“显示前20条”。
- **B-R3 关闭**：设备 EQP01 历史后的“那它绑定的配方呢”在 AUTO/FULL 均实际执行 equipment.recipe.overview，凭据/mock 查询各 1 次。新增持久回归覆盖跨类型能力与多设备历史的拒绝；无需再把已修复的无版本标识限制列为未关闭 P2。

认可统一上下文方向，不把旧问题反复标记为仍未修复。以下新发现分别涉及当前对象授权分支和对象身份结构，不能用上述具体反例通过来推导关闭。

#### 2. B-R4 / P1：当前对象类型已解析，却只按原话 ID 放行错误能力（新发现，未关闭）

**位置**：[MdsBusinessQuery.resolveIdent，第 335–350 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L335) 与 [identAuthorized，第 353–356 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L353)。当前提及仅用于多对象数量检查；类型校验只对 inheritedMentionFor 生效。对当前原话中的 ID，`inMessage` 为 true 就放行，即使 MdsTurnContext 已将其识别为与模型能力不一致的类型。

**独立复现，无历史**：当前问题“查询流程 FLOW_A.0 的类型和部署状态”，上下文为 `currentMentions=[ObjectMention[type=PROCESS, ident=FLOW_A.0]]`。固定注入错误 Proposal `step.master / ident=FLOW_A.0`：

| 策略/计划 | 观察结果 |
| --- | --- |
| AUTO，错误 step.master | 该能力在候选内；BUSINESS_QUERY，凭据 1、mock stepMaster 1 |
| FULL（预算 3000），同一错误计划 | BUSINESS_QUERY，凭据 1、mock stepMaster 1 |
| “查询流程 FLOW_A.0 的部署状态”，正确 flow.deployment | AUTO/FULL 均 BUSINESS_QUERY，凭据 1、正确 mock 查询 1 |
| 同一简洁部署问句，错误 step.master | AUTO 因剪枝拒绝；FULL 仍执行错误计划，凭据/mock stepMaster 各 1 |

错误能力与正确能力均接受版本式 ID，单靠参数 schema 或 ID 原话出现无法区分业务域。AUTO 在部分问法上恰好剪掉错误能力不能替代业务护栏。当前明确类型与继承类型需要一致的能力匹配检查；其中 object.related 应按其 objectType 契约验证，不以拒绝全部能力或放宽 scope 解决。

**归因及关闭标准**：属于业务层对模型错误规划的兜底缺口；原话 ID 判据在旧实现也存在，本轮定位到统一上下文消费仍遗漏当前对象分支，不能仅以“原始 B-R1 历史问题已修好”关闭。为无历史/带历史的明确流程请求注入同 ID 的错误步骤计划，AUTO/FULL 在能力已入选时均应在凭据前拒绝；正确流程计划继续通过。该实验未调用真实模型、真实 MDS，不能称为实机跨域利用或模型实际误判。

#### 3. B-R5 / P1：以裸 ID 去重不同类型对象，歧义历史被错误收敛为唯一来源（新发现，未关闭）

**位置**：[MdsTurnContext.parseObjectMentions/collectTypedMentions，第 132–148 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java#L132)。`Map<String,ObjectMention>` 的键仅为 ident，`putIfAbsent(token, ...)` 将相同字符串、不同 MdsObjectType 的提及合并；对象被视为哪一类型取决于 TYPED_MENTION_RULES 的固定顺序。singlePreviousMention 随后仅检查列表大小，无法恢复丢失的歧义。

**独立复现**：

| 最近历史 | 当前请求与固定计划 | AUTO/FULL 结果 |
| --- | --- | --- |
| 查询设备 SHARED 和逻辑配方 SHARED 的详情 | 那它绑定的配方呢；equipment.recipe.overview / ident=SHARED | 上下文只剩 EQUIPMENT/SHARED，historyAssistAllowed=true；均 BUSINESS_QUERY，凭据/mock 查询各 1 |
| 查询设备 SHARED 和逻辑配方 OTHER 的详情 | 相同追问；equipment.recipe.overview / ident=SHARED | 保留两个提及、历史不准入；均 QUERY_CLARIFY，凭据/查询 0 |

两种业务类型的标识语法都接受 SHARED，当前代码没有跨类型全局 ID 唯一约束；此处只证明本地对象模型可表达，不声称实机存在这些对象。测试中的不同 ID 多对象歧义已通过，不能覆盖跨类型同 ID 的情况。用户的“它”没有明确指向设备还是逻辑配方，按当前唯一来源契约应澄清。

**关闭标准**：对象身份至少保留类型与 ID，去重同一类型同一对象的重复提及，保留跨类型同字符串的歧义；补齐当前句和历史句的同名跨类型、多对象不同名、单对象重复提及对照。历史有歧义时，错误/武断选定对象的计划不得触发凭据或查询。该缺陷来自本轮新增上下文的身份结构，不是模型能力问题，也不需要新增通用工作流层。

#### 4. 验证范围、补充观察与操作记录

以 JDK 25 执行 `mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate`，9 模块 BUILD SUCCESS，格式校验通过：**462 项运行 / 454 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31、MCP adapter 35、mds-assistant 157，其中 151 通过、6 跳过）。CapabilityRouterTest 8 项、MdsPlannerRoutingTest 11 项均通过，32 条业务基线候选召回/预算测试通过。[本轮 Maven 日志](../samples/mds-assistant/target/codex-turn-context-review-20261204-maven.log)。上述两个新边界未被现役测试覆盖，回归成功不等于业务执行安全已完整验收。

独立 [TurnContextReviewProbe.java](../samples/mds-assistant/target/codex-turn-context-review-20261204/TurnContextReviewProbe.java) 在同一目录元数据/执行器上经当前 MdsTurnContext 与 MdsBusinessQuery 运行，记录 **34 组执行对照**（每个 AUTO/FULL 各 17 组），包含旧问题、新当前域错误计划、同名/异名多对象、正确流程计划及版本问法观察；逐次断言候选/渲染 ID 一致且不超过各自硬预算。另对旧问题通过与新缺陷复现执行 **10 项观察断言**。[UTF-8 日志](../samples/mds-assistant/target/codex-turn-context-review-20261204/context-probe.log)、[观察断言与明细](../samples/mds-assistant/target/codex-turn-context-review-20261204/confirmed-observations.json)。断言确认当前观察，不是宣称两个缺陷安全通过。模型调用与真实 HTTP 调用均为 0；业务调用为 mock。编译使用 Surefire XML 的 java.class.path，`javac -encoding UTF-8 -cp $probeClasspath -d "$reviewDir/classes" "$reviewDir/TurnContextReviewProbe.java"`；运行主类 `quick.start.boot.mdsassistant.TurnContextReviewProbe`。target 为本地临时产物，关键输入/结果已固化于本节，不冒充新增持久回归。

补充观察：流程 FLOW_A.0 历史后的“它有哪些版本”，即便 flow.versions 已入选，模型给基础 ID FLOW_A 或省略 ident，当前均会 QUERY_CLARIFY；显式提供基础 ID 的版本查询可执行。此为版本级引用到基础 ID 参数之间的现有形态/原话策略限制，本轮未将未经确认的自动转换需求列为新 P2 或回归缺陷，也没有放宽原话/来源校验；应纳入 B-V1 黄金集说明或校准。原设备追问 B-R3 的关闭不受此额外观察影响。

按 ub-mode 对 12 个 Stage B 生产文件（8 个新增 core 文件、CapabilityPromptRenderer、MdsAssistant、MdsBusinessQuery、MdsTurnContext）复跑：`crapper --no-coverage` 最大 CC=8；`dryer --threshold 0.8` 无重复候选；`mutator --scan` 仅枚举变异点，未执行变异体或采集新覆盖率，不宣称 CRAP、覆盖率或变异测试达标。[crapper](../samples/mds-assistant/target/codex-turn-context-review-20261204/crapper.log)、[dryer](../samples/mds-assistant/target/codex-turn-context-review-20261204/dryer.log)、[扫描日志](../samples/mds-assistant/target/codex-turn-context-review-20261204/mutator-scan.log)。

操作：检查最新统一上下文修复；CodeGraph MCP 仍返回 Transport closed 后回退定向源码读取；保存文档/源码快照并重跑回归；以固定正确/错误计划复验原问题，再按当前对象类型与对象身份结构构造独立对照；核对 MdsObjectType 对 HEAD 零 diff；复跑静态工具并核对 [5 文件 SHA-256](../samples/mds-assistant/target/codex-turn-context-review-20261204/source-snapshot.json) 未变；只回写两份对应文档，保留既往记录。未修改生产代码/现役测试/路由配置，未运行真实模型或真实 MDS/MCP；B-V1、生产门控与 v9 状态不变。交付对两份文档运行全局 `encoding_guard.py --check-question-runs`，2 文件均通过；`git diff --check` 通过，暂存区为空，不将既有工作树修改混入提交。

<a id="gemini-stage-b-br4-br5-fix-20261204"></a>
### Gemini：B-R4 当前对象类型授权与 B-R5 复合身份去重修复（2026-12-04，待 Codex 复核）

针对 Codex 复核关闭原 B-R1/B-R2/B-R3 后新定位的 B-R4 与 B-R5 两项业务 P1，按 `/ub-mode`（TDD + One decision in one place + Model the Domain）先在 `MdsPlannerRoutingTest` 写入 2 组失败回归并确认双双按预期先红（`"查询流程 FLOW_A.0 的类型和部署状态"` 注入错误 `step.master` 穿透到 mock `stepMaster`；`"查询设备 SHARED 和逻辑配方 SHARED 的详情"` 被裸 ident 去重丢弃 `LRCP`），随后以最小改动完成收口（`agent-platform-core`、`MdsObjectType` 与 MCP 路径零改动）：

1. **B-R4 修复（统一当前与继承对象的能力类型约束）**：
   - [MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 新增 `isIdentCompatibleWithCapability(ident, capabilityId, objectType)`，直接复用与继承路径唯一的 `matchesCapabilityType` 规则；[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 的 `identAuthorized` 在 `inMessage == true` 时调用该方法校验当前已解析类型与目标能力（含 `object.related` 的 `objectType`）一致。
2. **B-R5 修复（以 `(type, ident)` 表达对象身份保留跨类型歧义）**：
   - `MdsTurnContext.parseObjectMentions` 改用 `LinkedHashSet<ObjectMention>`（以 `record ObjectMention(type, ident)` 天然键值去重），同一类型同一对象重复提及合并为 1 项，跨类型同字符串（如 `EQUIPMENT/SHARED` 与 `LRCP/SHARED`）完整保留 2 项歧义；独立版本标识回退仅在 `containsIdent` 为假时追加。
3. **验证与静态质量证据**：
   - **TDD 持久回归**：[MdsPlannerRoutingTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerRoutingTest.java)（13/13）新增 `currentObjectTypeConstrainsProposedCapabilityInBothAutoAndFullModes`（覆盖“查询流程 FLOW_A.0 的类型和部署状态”“查询流程 FLOW_A.0 的部署状态”注入错误 `step.master` 及“查询流程 FLOW_A.0 被谁引用了”注入错误 `object.related(step)` 在 AUTO/FULL 均拒绝且 0 凭据/0 查询，以及合法 `flow.deployment` 对照通过）与 `sameIdentAcrossDifferentObjectTypesPreservesAmbiguityWhileDeduplicatingSameObject`（覆盖跨类型同名历史/当前句歧义拒绝与同类型同对象重复提及合并执行对照）。
   - **9 模块全量回归与格式校验**：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部 `BUILD SUCCESS`，Surefire 汇总 **464 项运行 / 456 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31 / MCP adapter 35 / mds-assistant 159：153 通过、6 跳过）。
   - **静态质量**：全部 12 个 Stage B 生产文件 `crapper --no-coverage` 最大 **CC=8**，`dryer --threshold 0.8` 报 0 重复候选（未采集覆盖率、未执行变异体）。**B-V1**（真实模型同轮 FULL vs LEXICAL 对照与扩展黄金集）及生产 MCP 门控继续保持未关闭。

<a id="codex-stage-b-type-identity-review-20261204"></a>
### Codex：B-R4/B-R5 修复关闭与标识来源继续复核（2026-12-04）

**结论：B-R4/B-R5 按本段证据独立关闭，B-R1/B-R2/B-R3 保持关闭；新发现 B-R6 / P1 归因于 MDS 业务参数授权，未关闭。B-V1 与生产 MCP 门控仍未关闭。** 本段更新当前状态，前面的“待复核”保留其当时记录含义；设计 §8.2 同步更新，设计契约保持 v9。

#### 1. 范围、复验及关闭依据

基于 HEAD `7f83c43` 的当前未提交工作树，复核 Gemini 最新 `MdsTurnContext`/`MdsBusinessQuery` 修复与新增持久回归；执行前保存两文档快照和 12 个 Stage B 生产文件的 [SHA-256 快照](../samples/mds-assistant/target/codex-type-identity-review-20261204/source-snapshot.json)，验证后逐项一致。CodeGraph MCP 返回 `Transport closed` 后采用定向源码读取。

| 项目 | 独立验证结果 |
| --- | --- |
| B-R4 / P1（关闭） | 无历史，“查询流程 FLOW_A.0 的类型和部署状态”注入 step.master/FLOW_A.0：AUTO/FULL 均 QUERY_CLARIFY，凭据/查询 0；简洁部署问句的错误计划 AUTO 在候选门拒绝、FULL 在参数门拒绝。注入 object.related(objectType=step) 也均拒绝；合法 flow.deployment 和 object.related(objectType=process) 均执行，各取凭据/查询 1 次。不是仅凭 AUTO 排名偶然剪掉错误能力。 |
| B-R5 / P1（关闭） | “设备 SHARED 和逻辑配方 SHARED”与“流程 COMMON.0 和步骤 COMMON.0”均解析为两个 (type, ident)，同名跨类型历史不继承；当前/历史错误计划在 AUTO/FULL 均被拒绝，凭据/查询 0。设备同类型同对象重复提及、流程重复提及加版本 fallback 均合并为一项，当前查询及设备历史追问可执行；命名空间机台配方也仅产生一项。部分 AUTO 用例由候选门先行拒绝，FULL 对照覆盖参数门。 |
| B-R1/B-R2/B-R3（保持关闭） | 当前明确 EQP01/ABC/12345/A 均不能继承旧 STEP_A.0；采用正确 STEP_A.0 的 UTF-8/数量修饰追问可执行；无版本设备 EQP01 的配方追问可执行。上述用例均复跑 AUTO/FULL，未以 B-R6 撤销其已有关闭范围。 |

#### 2. B-R6 / P1：格式或数量词项可绕过可信对象来源（未关闭）

**代码位置**：[MdsBusinessQuery.identAuthorized，第 353–361 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L353) 与 [MdsTurnContext.isIdentCompatibleWithCapability，第 125–132 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java#L125)。

**复现前提**：固定 Proposal 为 `BUSINESS_QUERY / equipment.master`，凭据供应器计数、MdsQueries 为 Mockito mock；不依赖真实小模型输出，也没有真实 MDS 网络调用。下表每行分别在 AUTO（K=6、预算 1200）和 FULL（预算 3000）复跑，equipment.master 均实际入选，参数格式/预算/候选作用域均合法。

| 历史与当前问题 | 统一上下文中的可信对象 | 注入 ident | 实际结果（AUTO 与 FULL 相同） |
| --- | --- | --- | --- |
| 无历史；“查询设备 EQP01 的主数据，用 UTF-8 输出” | current=[EQUIPMENT/EQP01]，不继承 | UTF-8 | BUSINESS_QUERY；凭据 1、mock equipment(token, UTF-8) 1 |
| 无历史；“查询设备 EQP01 的主数据，最多 10 条” | current=[EQUIPMENT/EQP01]，不继承 | 10 | BUSINESS_QUERY；凭据 1、mock equipment(token, 10) 1 |
| 历史“查询设备 EQP01 的主数据”；当前“那它的主数据呢，用 UTF-8 输出” | current=[]，inherited=EQUIPMENT/EQP01，historyAssistAllowed=true | UTF-8 | BUSINESS_QUERY；凭据 1、mock equipment(token, UTF-8) 1 |

三条输入的正确 `ident=EQP01` 对照均执行；将提议 ident 改为原话没有的 `OTHER`，或删掉原话里的 UTF-8 却保留该提议，均 QUERY_CLARIFY、凭据/查询 0。明确查询“设备 UTF-8”或“设备 10”的正向对照均执行，说明这些词形本身符合设备标识语法，不能靠黑名单封禁。

**根因与分层归因**：`identAuthorized` 先按原话中任意 IDENT token 命中授权；命中后只调用类型兼容判断。`isIdentCompatibleWithCapability` 对“没有同 ident 的当前对象提及”直接返回 true，因此当前已有可信 EQP01 时，未被解析为业务对象的格式/数量词项仍可冒充 ident；历史路径也在原话 token 命中时跳过 inherited 对象匹配。B-R4 修复正确约束了“相同标识的已解析对象类型”，没有完整约束“提议标识是否来自该可信对象”。HEAD 原先的 identAuthorized 也将原话 token 命中作为充分条件，本项记为**本轮新定位的既有业务护栏缺口**，不据此认定最新修复引入了新回归。

固定错误参数模拟模型提参失误；代码需要拒绝该失误并在取凭据前兜底。该确定性复现证明的是 **MDS 业务参数授权缺陷**，不能归结为小模型能力不足；没有证据证明真实小模型已经产出这些错误计划，也不将其扩大为真实权限绕过。框架的候选白名单和 token 预算在这些用例中按契约生效，修复应收口在业务统一对象来源/参数授权，领域规则不进入 core。

**关闭标准**：业务边界已确定当前或可继承的可信对象时，提议 ident 必须与该对象来源一致，并满足对应能力/对象类型约束；格式/数量词项不能仅因出现在原话就覆盖该对象。上述三组错误计划在 AUTO/FULL 均应 QUERY_CLARIFY、凭据/查询 0；同时保留正确 EQP01、真正名为 UTF-8/10 的设备、新设备取代历史对象、合法追问及 B-R4/B-R5 的拒绝/执行对照。按统一上下文表达来源约束，不为个别格式词或数字增加全局禁用规则；无明确对象语境的合法输入需要单独保留验证。

#### 3. 验证证据与限制

JDK 25 下独立运行 `mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate`，9 模块 BUILD SUCCESS：**464 项运行 / 456 通过 / 8 跳过 / 0 失败 / 0 错误**，core 31、MCP adapter 35、mds-assistant 159（153 通过 / 6 跳过），其中新增持久路由回归所在 MdsPlannerRoutingTest **13/13**。[Maven 日志](../samples/mds-assistant/target/codex-type-identity-review-20261204-maven.log)。

独立探针位于 target，未加入现役测试：[TypeIdentityReviewProbe.java](../samples/mds-assistant/target/codex-type-identity-review-20261204/TypeIdentityReviewProbe.java)、[执行日志](../samples/mds-assistant/target/codex-type-identity-review-20261204/type-identity-probe.log)、[结构化观察](../samples/mds-assistant/target/codex-type-identity-review-20261204/confirmed-observations.json)。包含 **58 条 AUTO/FULL 执行对照 + 5 项解析断言**；58 条中 **6 条观测到 B-R6 错误执行，其余 52 条符合预期**，并非 58 条业务验收通过。另设 [B_R6ExpectedRejectionProbe.java](../samples/mds-assistant/target/codex-type-identity-review-20261204/B_R6ExpectedRejectionProbe.java) 按“应拒绝且零凭据/查询”断言，**6 项均失败、Java exit 1**，见[失败日志](../samples/mds-assistant/target/codex-type-identity-review-20261204/B-R6-expected-rejection.log)；失败原因就是上述错误执行，不能用 Maven 绿灯替代缺失的语义回归。

按 ub-mode 对 12 个 Stage B 生产文件运行 crapper --no-coverage（最大 CC=8）、dryer --threshold 0.8（无重复候选）、mutator --scan（只枚举变异点）。[复杂度日志](../samples/mds-assistant/target/codex-type-identity-review-20261204/crapper.log)、[重复检查](../samples/mds-assistant/target/codex-type-identity-review-20261204/dryer.log)、[变异扫描](../samples/mds-assistant/target/codex-type-identity-review-20261204/mutator-scan.log)；未采集覆盖率或执行变异体，不宣称 CRAP/覆盖率/变异验收达标。

B-V1 继续未关闭：本轮模型调用和真实 MDS 调用均为 0，没有新的同轮真实模型 FULL/LEXICAL 对照或扩展黄金集结果；32/32 是既有题集候选召回，旧 FULL L-14 6/6 不覆盖新策略。生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标版本/SLA 与三方签收状态不变，MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 保持关闭。

操作记录：读取最新修复与历史验收；保存文档/源码快照；运行完整回归和独立类型/歧义对照；为新标识来源缺口补充历史与合法同形 ID 对照，并保留预期拒绝的失败断言；静态工具初次启动路径失败后改用绝对可执行路径完成；核对 12 个生产文件 SHA-256 未变；仅回写本设计/审核两份文档，保留旧记录。[完整本地操作记录](../samples/mds-assistant/target/codex-type-identity-review-20261204/action-log.json)。未修改生产代码、现役测试或配置；本轮归档均在独立 target 目录，未提交既有工作树修改。交付检查针对这两份文档执行 encoding_guard 与 git diff --check，结果见本轮操作记录。

<a id="gemini-stage-b-br6-fix-20261204"></a>
### Gemini：B-R6 可信对象来源唯一授权收口与 TDD 回归（2026-12-04，待 Codex 复核）

针对 Codex 关闭 B-R4/B-R5 后新定位的业务参数授权缺口 B-R6，按 `/ub-mode`（TDD + One decision in one place + Subtract Before You Add）先在 `MdsPlannerRoutingTest` 写入全部 5 组格式/数量劫持反例（含歧义历史追问）与 6 组正向对照并运行确认先红（`"查询设备 EQP01 的主数据，用 UTF-8 输出"` 注入 `ident=UTF-8` 穿透执行 mock `equipment`），随后以单一三态授权入口收口并删除多余代码（`agent-platform-core`、`MdsObjectType` 与 MCP 路径零改动，不加任何单词黑名单）：

1. **单一可信对象来源授权（[MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java)、[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java)）**：
   - `MdsTurnContext` 记录 `ellipticalFollowUp`，用 `authorizesIdent(message, ident, capabilityId, objectType)` 替代 `isIdentCompatibleWithCapability` 及 `MdsBusinessQuery.identAuthorized`（并删除 `MdsBusinessQuery` 中现已无用的 `IDENT` 字段）：
     1. 存在当前显式对象（`!currentMentions.isEmpty()`）：`ident` 必须命中当前对象且通过 `matchesCapabilityType`（阻断 `UTF-8`/`10` 劫持 `EQP01`，同时保留“设备 UTF-8”“设备 10”合法查询）；
     2. 无当前对象且属省略追问（`ellipticalFollowUp`）：`ident` 必须命中通过 `inheritedMentionFor` 的唯一继承对象（阻断有效追问与歧义历史追问下的 `UTF-8`/`10` 劫持）；
     3. 无对象语境且非省略追问：保留原话 `IDENT_TOKEN` 精确匹配（兼容“P1 以前还有哪些版本？”等无对象类型词缀的合法问法）。
2. **验证与静态质量证据**：
   - **TDD 持久回归**：[MdsPlannerRoutingTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerRoutingTest.java)（14/14）新增 `formatAndQuantityModifiersCannotHijackTrustedObjectIdentifierInAutoOrFull`，覆盖 5 组劫持反例（AUTO/FULL 共 10 组均 `QUERY_CLARIFY`、0 凭据/0 查询）及 6 组正向对照（带修饰的 `EQP01`、真实名为 `UTF-8`/`10` 的设备、无对象语境的 `P1`）。
   - **9 模块全量回归与格式校验**：`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate` 全部 `BUILD SUCCESS`，Surefire 汇总 **465 项运行 / 457 通过 / 8 跳过 / 0 失败 / 0 错误**（core 31 / MCP adapter 35 / mds-assistant 160：154 通过、6 跳过）。
   - **静态质量**：全部 12 个 Stage B 生产文件 `crapper --no-coverage` 最大 **CC=8**，`dryer --threshold 0.8` 报 0 重复候选（未采集覆盖率、未执行变异体）。**B-V1**（真实模型同轮 FULL vs LEXICAL 对照与扩展黄金集）及生产 MCP 门控继续保持未关闭。

<a id="codex-stage-b-ident-source-review-20261204"></a>
### Codex：B-R6 可信对象来源修复复核与类型覆盖检查（2026-12-04）

**结论：B-R6 独立复核关闭，B-R1 至 B-R5 保持既有验收范围关闭；新发现 B-R7 / P1，归因于 MDS 业务上下文的对象类型覆盖与参数授权，未关闭。B-V1 及生产门控不变，设计 v9 不升版。** 本段为当前结论；此前“B-R6 未关闭/待复核”保留历史含义，设计 §8.2 同步更新。

#### 1. B-R6 关闭证据及既有回归

基于 HEAD `7f83c43` 的当前未提交工作树，检查 Gemini 的 `MdsTurnContext.authorizesIdent` 三态入口和 `MdsBusinessQuery.resolveIdent` 调用：当前对象、历史省略追问与无对象原话回退各有明确条件。保存本轮两文档快照与 [12 个生产文件 SHA-256](../samples/mds-assistant/target/codex-ident-source-review-20261204/source-snapshot.json)；全过程校验源码未变。

| 验证 | AUTO/FULL 独立结果 |
| --- | --- |
| 当前 EQP01 + 格式 UTF-8 / 数量 10，注入错误 ident | QUERY_CLARIFY，凭据/查询 0；改为正确 EQP01 均正常执行。 |
| EQP01 历史 + 省略追问，注入 UTF-8 / 10 | 拒绝且凭据/查询 0；正确 EQP01 或省略 ident 走合法继承可执行。 |
| 多设备歧义历史或没有历史的省略追问 + UTF-8 | 拒绝且凭据/查询 0，不回退任意原话 token。 |
| 设备真实名为 UTF-8 / 10；新设备 NEW 取代旧 EQP01 | 合法设备名/新对象计划可执行；旧 EQP01 参数被拒绝，凭据/查询 0。 |
| 当前已指定 EQP01 但省略必填 ident | 拒绝且凭据/查询 0；没有将当前明确对象误当历史自动补入。 |
| B-R1 至 B-R5 原闭环对照 | 新设备 EQP01/ABC/12345/A 不能继承旧步骤；格式/数量修饰的正确步骤追问、无版本设备配方追问通过；已覆盖类型的错类型/同名歧义拒绝与同对象重复提及执行对照继续通过。 |

[TypeIdentityReviewProbe.java](../samples/mds-assistant/target/codex-ident-source-review-20261204/TypeIdentityReviewProbe.java) 对上一轮探针按修复后应有行为重新断言并补充边界，**72 条 AUTO/FULL 执行对照 + 5 项解析断言通过**，见[日志](../samples/mds-assistant/target/codex-ident-source-review-20261204/TypeIdentityReviewProbe.log)。另把上一轮 6 条“必须拒绝、凭据/查询 0”的失败断言原行为预期直接复跑：本轮 [B_R6ExpectedRejectionProbe](../samples/mds-assistant/target/codex-ident-source-review-20261204/B_R6ExpectedRejectionProbe.java) **6/6 通过、exit 0**，见[复验日志](../samples/mds-assistant/target/codex-ident-source-review-20261204/B_R6ExpectedRejectionProbe.log)。无对象词缀“P1 以前还有哪些版本？”在现役持久回归中也通过。以上支持关闭 B-R6，不代表所有受支持类型都已得到完整语义验证。

#### 2. B-R7 / P1：受支持的 route/路径遗漏类型解析，错误对象类型及同名歧义穿透（未关闭）

**契约与位置**：[目录 objectType 说明，第 145 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java#L145) 明确 `route(路径)`；[MdsObjectType，第 19 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java#L19) 定义 ROUTE，对应 PC02、Route_Report；扩展设计 §3.5 的 object.related 类型表同样包含 route。这里是已承诺能力，未增加新的自然语言需求。当前 [TYPED_MENTION_RULES，第 36 行起](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java#L36) 缺少 ROUTE；[matchesCurrentMention，第 139–142 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java#L139) 与 [inheritedMentionFor，第 116–122 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java#L116) 均允许 type=null 绕过目标类型检查；[版本标识 fallback，第 175–180 行](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java#L175) 不能补回明确对象类型。

按目录 10 个受支持 objectType，各选一个代表表达检查解析及错类型授权：product/process/step/equipment/lrcp/recipe/edc_plan/edc_spec/cn 的本轮样例均保留类型并拒绝不匹配类型；`查询 Route ROUTE_A.0 被谁引用了` 与目录术语 `查询路径 ROUTE_A.0 被谁引用了` 均只解析出 `ObjectMention[type=null, ident=ROUTE_A.0]`。此矩阵是代表输入覆盖，不能推导为所有表达方式均已通过。

固定 Proposal 为 `BUSINESS_QUERY / object.related`，MdsQueries 使用 Mockito mock、凭据供应器计数，以下每行均在 AUTO（K=6、预算 1200）与 FULL（预算 3000）复跑，能力实际入选，参数格式及预算合法：

| 当前与历史输入 | 统一上下文 | 固定错误计划 | AUTO/FULL 实际结果 |
| --- | --- | --- | --- |
| 无历史；“查询 Route ROUTE_A.0 被谁引用了”或“查询路径 ROUTE_A.0 被谁引用了” | current=[null/ROUTE_A.0] | objectType=process，ident=ROUTE_A.0 | BUSINESS_QUERY；凭据 1，mock objectRelated(token, process, ROUTE_A.0) 1。 |
| 历史“查询 Route ROUTE_A.0 被谁引用了”；当前“那它被谁引用了” | inherited=null/ROUTE_A.0，historyAssistAllowed=true | objectType=process，ident=ROUTE_A.0 | 同上，继承了 ID 却没有继承明确的路径类型。 |
| 无历史；“查询流程 COMMON.0 和 Route COMMON.0 被谁引用了” | current 仅 [PROCESS/COMMON.0]，路径提及丢失 | objectType=process，ident=COMMON.0 | BUSINESS_QUERY；凭据/查询各 1，两个对象被误判为唯一对象。 |
| 历史“查询流程 COMMON.0 和路径 COMMON.0 被谁引用了”；当前“那它被谁引用了” | inherited=PROCESS/COMMON.0，historyAssistAllowed=true | objectType=process，ident=COMMON.0 | BUSINESS_QUERY；凭据/查询各 1，歧义历史被当作唯一流程继承。 |

**正反对照**：中英文路径问题采用正确 `objectType=route` 的当前/历史计划均可执行；当前明确流程 FLOW_A.0 注入错误 step 类型会 QUERY_CLARIFY；路径问题提议原话没有的 OTHER.0 也 QUERY_CLARIFY，拒绝均为 0 凭据/0 查询。因此缺口在明确路径的类型事实未进入上下文，不是候选范围检查或原话 ident 匹配全部失效。真实 MdsQueries 按 objectType 选择 MdsObjectType 并取得对应 classId/权限；错误 process 参数会指向流程语义，不能将其视为查询同一对象的等价表达。本轮只验证 mock 边界，没有声称真实 PC03 请求发生或发生了访问权限绕过。

**根因与归因**：业务已有类型清单、目录术语和类型解析规则未覆盖同一集合；路径版本 ID 通过 null 类型 fallback 进入“可信对象”，授权允许 null 类型兼容所有目标。与流程同 ID 时 fallback 又因已有裸 ident 而跳过该词项，后续按 (type, ident) 去重也无法恢复从未解析的 ROUTE 提及。B-R6 的可信标识来源收口本身按已测要求工作；本项是本轮新定位的现有业务上下文覆盖缺口，不据此认定 B-R6 补丁引入了回归，也不撤销 B-R4/B-R5 已覆盖类型的关闭结论。

| 层级 | 本轮可支持的结论 |
| --- | --- |
| 小模型 | 固定错误 objectType 模拟模型误规划；本轮未调用模型，不能声称真实小模型已犯此错，也不能用换大模型代替业务兜底。 |
| 框架 | 候选范围、渲染集合和 token 预算断言均成立，没有据此定位新的 core 路由缺陷。 |
| MDS 业务 | 已支持的路径对象在当前/历史上下文中失去类型或歧义，错误计划确定性穿透；应在业务统一上下文与参数边界修复。 |

重复出现的前提是“原话中的版本标识在类型缺失时仍足以授权具体对象类型查询”。本轮沿三处责任核对：类型目录声明支持、入站解析形成事实、执行前授权消费事实；模型只提供待验证计划。修复应让业务已声明类型完整进入同一可信对象结构，避免把已明确的类型重新交给模型决定，不再依赖候选排名或个别词项封禁。

**关闭标准**：路径/Route 当前与历史提及保留 ROUTE；错误 process/step 等对象类型在 AUTO/FULL 中均应在取凭据前拒绝；流程与路径同 ID 保留两项提及并阻断当前/历史歧义计划，正确 route 当前/追问与不同类型原有对照仍执行。对受支持类型补齐结构性覆盖断言，保留确实未指定类型的合法旧输入，不能把全部 null 类型输入一律禁用或将 MDS 术语表放入框架 core。

#### 3. 验证范围、证据与操作记录

JDK 25 下独立运行 `mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate`：9 模块 BUILD SUCCESS，**465 项运行 / 457 通过 / 8 跳过 / 0 失败 / 0 错误**；core 31、MCP adapter 35、mds-assistant 160（154 通过 / 6 跳过），MdsPlannerRoutingTest **14/14**。[本轮 Maven 日志](../samples/mds-assistant/target/codex-ident-source-review-20261204-maven.log)。

[ObjectTypeCoverageProbe.java](../samples/mds-assistant/target/codex-ident-source-review-20261204/ObjectTypeCoverageProbe.java) 记录 10 类代表表达及 **20 条 AUTO/FULL 执行观察**：10 条是 B-R7 错误执行，10 条为正确执行/拒绝对照；[执行日志](../samples/mds-assistant/target/codex-ident-source-review-20261204/ObjectTypeCoverageProbe.log)、[结构化证据](../samples/mds-assistant/target/codex-ident-source-review-20261204/confirmed-observations.json)。另设 [RouteExpectedRejectionProbe.java](../samples/mds-assistant/target/codex-ident-source-review-20261204/RouteExpectedRejectionProbe.java) 按应拒绝且零凭据/查询进行行为断言，**10 条均失败、exit 1**，见[失败日志](../samples/mds-assistant/target/codex-ident-source-review-20261204/RouteExpectedRejectionProbe.log)。该失败证据与全量回归通过同时保留，不能把观察到错误执行计作业务验收通过。所有临时探针只位于本轮独立 target 目录，未改现役测试。

12 个 Stage B 生产文件运行 crapper --no-coverage 最大 CC=8、dryer --threshold 0.8 无重复候选、mutator --scan 仅枚举变异点。[crapper](../samples/mds-assistant/target/codex-ident-source-review-20261204/crapper.log)、[dryer](../samples/mds-assistant/target/codex-ident-source-review-20261204/dryer.log)、[mutator 扫描](../samples/mds-assistant/target/codex-ident-source-review-20261204/mutator-scan.log)。未采集新覆盖率或运行变异体，不宣称 CRAP、覆盖率或变异测试达标。

本轮模型与真实 MDS 调用均为 0。B-V1 的同轮真实模型 FULL/LEXICAL 对照、扩展黄金集仍未补齐；32/32 仅是候选召回，旧 FULL L-14 不覆盖新策略。生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标版本/SLA 和三方签收门槛维持未关闭，MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 保持关闭。

操作：核对最新 B-R6 修复；MCP CodeGraph Transport closed 后尝试 CLI，CLI 索引未包含当前 MdsTurnContext/authorizesIdent，回退当前源码；保存文档/源码快照；完整回归；把上轮失败断言重跑为通过并补充来源边界；对齐已声明类型集合构造独立覆盖与歧义对照，保留 B-R7 预期拒绝失败证据；静态工具检查；校验 12 个生产文件 SHA-256 未变；只回写两份对应文档并执行编码、diff、暂存区与证据链接检查。[操作及交付结果](../samples/mds-assistant/target/codex-ident-source-review-20261204/action-log.json)。未改生产代码、现役测试或配置，未提交他人工作树改动。


<a id="codex-systematic-routing-review-20261204"></a>
## 2026-12-04 Codex 系统审核：覆盖矩阵、根因归并与责任边界

**结论：整体未通过。** 设计 v9 不升版。确认四个尚未关闭的根因：B-R7 扩展归并既有对象上下文缺口，B-R8/B-R9/B-R10 为新增确认项；另列 C-1 合成契约风险，不把假设性约束当成已证实的 MDS 生产缺陷。B-R1 至 B-R6 仅保留原来具体已测用例的关闭结论，不能推出整个授权链已经正确。

### 1. 审核方式调整与责任判定

此前复核围绕最近修过的句子扩展，直到出现下一个反例，缺少先枚举不变量、对齐声明能力集合再交叉验证的步骤，因此新发现呈现为串行补洞。本轮先核对最新设计 §8 和工作区源码，以同一审核驱动批量检查六条不变量：

1. 对象事实完整：已声明类型、领域合法 ID、类型与 ID 对应以及对象数量不能在上下文中丢失。
2. 参数来源忠实：当前明确对象优先，合法省略继承唯一对象，数字/格式修饰不能替代对象 ID。
3. 歧义拒绝：同类型多个对象、跨类型同名对象均需按可信事实判定，不让模型任选。
4. 查询范围守恒：模型遗漏可选过滤或改选列表能力，不能把用户指定对象扩大成全集。
5. 候选、渲染和预算一致：最终 includedIds 与执行白名单一致，状态组合、空目录与裁剪行为可验证。
6. 拒绝前无副作用：候选检查先于参数，通用和领域参数及业务授权先于取凭据和下游查询。

方法是先跑现役回归，再固定 Planner 提案检查执行边界，按类型/语法/数量/当前历史/AUTO-FULL/参数省略交叉验证；对范围扩大再使用真实 MdsQueries 和模拟 HTTP 验证最终返回值。正例、反例和合法全局查询均保留。所有失败先归入根因，不以一个反例新增一个编号，也不以最近补丁通过替代整组覆盖。按 $ub-mode 的 Attack the Premise，本轮共享前提记录为：**被正则识别到的对象子集足以代表用户完整查询约束；只要模型提案的 ID 出现在原话中就可以授权执行。** 该前提分布在解析、业务授权和可选参数执行三处，模型本身不应承担补全确定性边界的责任。

| 层级 | 本轮能证明什么 | 不能据此声称什么 |
| --- | --- | --- |
| 模型 | 固定错误提案模拟误选能力、类型或省略参数，检查代码是否兜底；真实模型调用 0。 | 不能判定特定小模型真实出错率，也不能把代码放行归因于小模型能力不足。 |
| 框架 | 状态/渲染/执行范围基础约束通过；B-R10 有独立排序反例，C-1 是合成装配风险。 | 不能把合成 K=1 目录结果当默认 MDS K=6 的实机召回率，不能让 core 内置 MDS 术语补救业务解析。 |
| MDS 业务 | B-R7/B-R8/B-R9 在固定输入及提案下确定性复现，是解析、范围授权和领域校验顺序的代码问题。 | 大多数查询 handler 被 mock，不能把每次 mock 调用当真实请求成功；相关 JSON 另标 domainIdentValid。 |

### 2. 覆盖矩阵与计数

独立驱动及完整数据已持久归档至 [审核证据目录](validation/capability-routing-systematic-review-2026-12-04/README.md)，不依赖可被 clean 删除的 target。全部 **2,098 条断言：1,822 通过、276 未满足预期**。其中 **273 条属于四个确认根因，3 条属于 C-1 条件性契约风险**；失败数量包含同一根因的重复表达与模式组合，不等于独立缺陷数量、真实模型错误数或业务正确率。

| 矩阵 | 断言 | 通过 | 未满足预期 | 覆盖与归因 |
| --- | ---: | ---: | ---: | --- |
| [types](validation/capability-routing-systematic-review-2026-12-04/types.json) | 400 | 364 | 36 | 10 个 related 类型 × 10 目标类型 × 当前/历史 × AUTO/FULL；ROUTE 漏洞归 B-R7。 |
| [forms](validation/capability-routing-systematic-review-2026-12-04/forms.json) | 420 | 286 | 134 | 10 类 × 7 表达 × 正确类型/错误类型/正确历史 × 两模式；语法丢失类型或继承归 B-R7。 |
| [cardinality](validation/capability-routing-systematic-review-2026-12-04/cardinality.json) | 176 | 105 | 71 | 11 组 ID × 4 并列表达 × 当前/历史 × 两模式；少识别对象归 B-R7。 |
| [scope](validation/capability-routing-systematic-review-2026-12-04/scope.json) | 24 | 13 | 11 | 过滤省略/空值、当前/历史、错误列表能力及正确全局查询对照；B-R8。 |
| [syntax](validation/capability-routing-systematic-review-2026-12-04/syntax.json) | 28 | 24 | 4 | 领域合法 Recipe 写法、历史继承、裸 ID 与来源对照；B-R7 可用性子项。 |
| [domainValidation](validation/capability-routing-systematic-review-2026-12-04/domainValidation.json) | 8 | 0 | 8 | 4 类领域非法 ID × 两模式；HTTP 0 但凭据 1，B-R9。 |
| [framework](validation/capability-routing-systematic-review-2026-12-04/framework.json) | 23 | 19 | 4 | 历史挤占当前直接命中 1 条（B-R10）；Schema 更强约束预期 3 条（C-1）；预算、scope/格式先于凭据对照通过。 |
| [scopeHttp](validation/capability-routing-systematic-review-2026-12-04/scopeHttp.json) | 12 | 4 | 8 | 真实查询过滤与投影：两流程响应 × 当前/历史 × 缺省/空/正确 ident × 两模式；B-R8。 |
| [capabilityBoundary](validation/capability-routing-systematic-review-2026-12-04/capabilityBoundary.json) | 105 | 105 | 0 | 21 能力 × 正确参数/省略/非法/额外参数/候选外执行；验证目录执行层，不代表 21 能力自然语言路由全部正确。 |
| [stateMatrix](validation/capability-routing-systematic-review-2026-12-04/stateMatrix.json) | 902 | 902 | 0 | 896 个 status/configured/effective/fallback/候选空否组合，另 6 条去重、未知候选、空目录、负估算与不可变性。 |

八组含失败断言的驱动均 exit 1；capabilityBoundary/stateMatrix 为 exit 0；没有以 ERROR 结束的用例。保留“应拒绝却执行”和“应执行却澄清”的不同结果，不把观察到错误行为计为通过。成功调用正例要求一次凭据及一次 mock handler；拒绝反例要求凭据、handler 均为零。领域非法和范围 HTTP 组单独记录模拟 HTTP 次数。

### 3. 根因及关闭标准

#### B-R7：可信对象事实不完整（业务 P1，扩展既有编号；语法可用性子项 P2）

原 ROUTE 遗漏是这一根因的一个表现，本轮没有继续把同类问题拆成新编号。[MdsTurnContext](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 的 typed rules、独立版本 token fallback 与 Recipe 语法判断形成了有损对象事实；[MdsBusinessQuery.resolveIdent](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 将这些事实用于最终授权。四组相关矩阵合计 1,024 条，245 条未满足预期：

- **声明类型覆盖**：路径 ROUTE_A.0 被降为 type=null，错误 process/step 等类型可通过；沿用上轮证据，当前与历史都有反例。
- **明确类型因表达形式丢失**：“查询流程“FLOW_A.0”被谁引用了”，固定 object.related(step, FLOW_A.0)，AUTO/FULL 都为 BUSINESS_QUERY、凭据 1、mock 查询 1。原话明确流程，实际 context 却是 null 类型；该 step ID 也通过真实领域语法验证，因此不只是 mock 接受非法 ID。冒号、ASCII 引号、编号为、ID=、后置类型也纳入矩阵。
- **单次类型词覆盖多个对象失效**：“查询设备 EQ_A 和 EQ_B 的详情”或“EQ_A、EQ_B”只保留 EQ_A；固定 related(equipment, EQ_A) 可执行。重复写“设备 EQ_A 和设备 EQ_B”则能够拒绝，说明靠目前识别到的 mention 数量不等于用户实际对象数量。AUTO 裁剪偶尔拒绝不能补足 FULL 下业务边界。
- **领域合法语法被第二套 parser 遗漏**：MdsObjectType.resolveRecipe 接受 Default.RCP_A / NS.RCP_A 并确定性补 .0；MdsTurnContext.isRecipeIdent 未覆盖 NS.SEG 两段语法。当前原话可执行，合法追问“那它被谁引用了”在两模式中均被误拒为 QUERY_CLARIFY，共 4 条；是业务可用性 P2，不是模型不会指代。

**修复与关闭标准**：业务层对已声明类型和领域标识语法使用一致的结构化对象事实，保持 (type, ident) 与完整数量；支持范围内的表达不能静默降成无类型授权，无法可靠确定时应澄清。关闭需要跨类型、7 种表达、并列与历史矩阵整体通过，包含正确查询与领域合法 Recipe 继承正例，并保留 B-R1 至 B-R6 的既有正反例。不要用全禁 null 类型破坏合法裸 ID，也不要将 MDS 规则放入 core。这里的矩阵是有限支持范围，不承诺穷尽自然语言。

#### B-R8：缺省过滤及错误列表能力扩大用户查询范围（业务 P1，新增）

[MdsBusinessQuery.resolveIdent](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 仅在 requiresIdent 时补继承，仅在 ident 非空时调用 authorizesIdent。[目录](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java) 的 flow.latest.ident 可选、equipment.list 无 ident，使模型遗漏过滤或选错粒度时绕过对象约束。框架通用参数校验合法，不等于业务范围已授权。

代表输入“查询流程 FLOW_A 的最新版本”，固定 flow.latest + {} 或 {ident:""}，context 已识别 PROCESS/FLOW_A，但 AUTO/FULL 都执行 flows(token, "")；合法历史 FLOW_A 后追问同样如此。[MdsQueries.flows](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 使用 processId.isBlank() || processId.equals(row.processId)，空参数等于不过滤。

scopeHttp 用真实 MdsQueries、真实结果投影和 MockRestServiceServer 返回 FLOW_A.1 / FLOW_B.7 两条记录：8 条缺省/空参数用例均返回 **两条流程、total=2**；4 条正确 FLOW_A 参数对照仅返回 FLOW_A.1。全部模拟 HTTP、无真实下游调用。另有“查询设备 EQ_A 的主数据”被固定 equipment.list 无参提案执行为设备全集，以及 FULL 下指定流程部署状态被 flow.latest 无参提案扩大；这是业务范围约束缺失，不是跨账号权限突破的证据。

**修复与关闭标准**：明确建模全局查询与指定对象查询，过滤条件及能力粒度必须满足当前/唯一继承对象的范围约束；限定对象时补全可信过滤或在取凭据前澄清，错误全局列表能力不能执行。真实过滤结果必须只含目标对象；合法“查询最新版流程”“查询设备列表”保持可用，不能把全部 optional 参数简单改成必填替代业务判断。

#### B-R9：领域标识验证发生在取凭据之后（业务 P2，新增）

[BusinessQueryCatalog.executeScoped](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java) 先验证参数通用 format，再执行 handler.apply(credential.get(), arguments)。object.related 的通用 RELATED_IDENT 允许多种点分写法；专属 [MdsObjectType.resolve](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java) 发生在 handler/MdsQueries 内部。

4 个代表非法标识为 equipment/EQ_A.0、recipe/RCP_A.0、未启用配方版本控制时 lrcp/LRCP_A.7、edc_plan/PLAN_A.0。AUTO/FULL 共 8 条均最终 QUERY_CLARIFY、mock HTTP=0，**credential supplier=1**，而预期为 0。[MdsWeb](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java) 的 supplier 调用 sessions.issue，后者在 [MdsSessions](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsSessions.java) 走 /internal/maxkey/session；本轮只验证计数供应器，未实际调用真实 broker，不声称已发生真实会话请求或非法业务 HTTP。

**修复与关闭标准**：在业务执行边界完成专属对象 ID 与配置语义校验，再交给延迟凭据执行器；继续由业务持有领域规则。非法用例须 QUERY_CLARIFY 且凭据/HTTP=0，合法各对象及配置开关正例不回归。框架 scope 优先顺序保持成立，不为前移领域校验泄露候选外能力参数规则。

#### B-R10：历史评分可以挤掉当前直接命中（框架 P2，新增）

[LexicalCapabilityCandidateSelector.combinedScore](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/LexicalCapabilityCandidateSelector.java) 实际执行 currentScore + 0.35 × historyScore，历史权重较小不能保证当前直接命中优先。纯框架目录 current.cap/alpha、history.cap/beta、other.cap/epsilon，query 为 alpha noise1 noise2 noise3 noise4 noise5 noise6 noise7，K=1、阈值 0.10：无历史返回 current.cap；显式允许辅助历史 beta 后返回 history.cap。当前直接命中被历史独占项替换。

这是公开框架选择 API 对设计 §3.2“当前问句直接命中优先”的确定性反例，也否定 §8 原“仅无命中时辅助历史”的实现描述。本轮同步纠正 §8 状态表述，保留设计契约。**尚未证明默认 MDS K=6 和当前真实目录存在同等召回损失**，不按生产 P1 夸大。

**修复与关闭标准**：使历史辅助策略满足当前明确命中优先的契约，保持 historyAssistAllowed=false 隔离、无直接命中时合法历史补全以及低相关性 NO_MATCH；K=1 与默认 K=6、合成与真实目录均需有正反例。若要改变契约，应单独审议，不能只改文案抹去失败。

#### C-1：Parameter.format 与 ParameterSchema 的权威关系未收敛（框架装配/契约风险）

框架公开 Parameter 构造器允许 format=“.*”，同时 Schema 设置 enum=[OK]、maxLength=2 或 pattern=^[A-Z]+$。固定 Planner ident=bad 时三条均执行，凭据/handler 各 1，因为 core 只校验 format；MdsMcpToolAdapter 则独立校验 Schema。

本轮确实复现了不同约束来源可产生不同接受域，但未证实当前 21 项 MDS 参数存在这种装配；v9 同源元数据契约也未明确要求 core 通用执行所有 Schema。因此三条保留为**更强一致性预期未满足的风险证据，暂不计入已确认代码缺陷**。后续应明确格式/Schema 谁为权威、由谁保证协议投影与运行时接受域一致，并以构造期拒绝不一致或跨入口行为一致性测试落地；不据此扩建无需求的通用 JSON Schema 引擎。

### 4. 回归、工具、未覆盖范围与操作记录

JDK 25 离线命令 mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate：9 模块 BUILD SUCCESS，**465 项运行 / 457 通过 / 8 跳过 / 0 失败 / 0 错误**，core 31、MCP adapter 35、mds-assistant 160（154 通过 / 6 跳过），MdsPlannerRoutingTest 14/14；见 [Maven 日志](validation/capability-routing-systematic-review-2026-12-04/maven.log)。现役回归通过与新审核反例同时存在，说明现役测试未覆盖这些语义边界，不能用回归全绿否定反例。

按 $ub-mode 对 17 个生产文件执行 [crapper --no-coverage](validation/capability-routing-systematic-review-2026-12-04/crapper.log)（最大 CC=16，resolveRecipe；CRAP/coverage 为 N/A）、[dryer --threshold 0.8](validation/capability-routing-systematic-review-2026-12-04/dryer.log)（resolvePlain/resolveVersioned 相似度 1.00 候选，语义不同，未据此机械合并）、[mutator --scan](validation/capability-routing-systematic-review-2026-12-04/mutator-scan.log)（仅扫描）。分析范围比上轮增加 MdsObjectType/MdsQueries 等文件，不能沿用上轮 12 文件“CC=8、无重复”结论。未采集新覆盖率、未执行变异体，不宣称相关指标达标。

**未覆盖与继续阻断项**：真实模型误规划/JSON 解码的发生概率、新 AUTO/LEXICAL 同轮 FULL 对照和扩展黄金集仍是 B-V1；32/32 只是历史候选召回，旧 FULL L-14 6/6 仍不覆盖新策略。此轮未穷尽自然语言、任意目录/参数组合、全部 recipeVersionControl 开关和真实下游权限/数据；没有新增实机或生产验证。生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标 MDS 版本/错误包/SLA 与三方签收继续未关闭。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。

**后续复核规则**：每次修复需核对起始源码快照，按根因重跑整组正反例，再跑受影响矩阵及必要回归；关闭记录必须同时列支持类型、表达语法、当前/历史、AUTO/FULL、范围和副作用结果。修复不得只覆盖新增的一条句子。模型评测单独报告模型规划质量、代码拦截率与最终结果正确率；非法计划被正确拒绝是代码兜底成功，合法计划被误拒是代码可用性问题，错误计划穿透是执行边界缺陷，不能混记成“小模型不够强”。

本轮操作包括：读取最新文档与实现、核对 CodeGraph 结果并回退定向源码、保存起始快照、完成回归、构造交叉矩阵、验证范围返回值、复核静态工具、格式化独立驱动并重跑、长期归档、同步两文档与交付检查。开始快照 16 个生产文件 SHA-256 复核未变；新增源码仅是 docs/validation 下的独立审核工具，不改生产代码、现役测试或配置；不提交既有工作区改动。详见 [复验说明](validation/capability-routing-systematic-review-2026-12-04/README.md) 和 [操作及交付记录](validation/capability-routing-systematic-review-2026-12-04/action-log.json)。

---

<a id="gemini-stage-b-systematic-fix-20261204"></a>
## Gemini Stage B 系统审核根因修复与 2,098 条重放自验（2026-12-04，待 Codex 复核）

针对上节 [Codex 系统审核](#codex-systematic-routing-review-20261204) 归并的 4 项确认代码根因（B-R7、B-R8、B-R9、B-R10）与 1 项框架契约风险（C-1），本轮按第一性原理完成框架层与业务层结构化修复，不向 `agent-platform-core` 渗入业务词表，不动 MCP 路径，不启用 `HYBRID`，不修改 `docs/validation/capability-routing-systematic-review-2026-12-04/` 归档审核资产，设计契约保持 v9 不升版。

### 1. 根因修复与代码落点

1. **B-R10（框架 P2：当前直接命中优先于纯历史命中）**：
   - 修改 [LexicalCapabilityCandidateSelector.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/LexicalCapabilityCandidateSelector.java)：在 `ScoredCapability` 增加 `boolean directMatch = currentScore >= relevanceThreshold && currentScore > 0.0`，排序键改为 `directMatch` 降序 → 综合分降序 → 目录顺序。确保当前问句的直接命中在 `K=1` 及任意 `K` 下都不会被纯历史命中挤出，同时保持无直接命中时的合法历史辅助、`historyAssistAllowed=false` 隔离及低分 `NO_MATCH`。
   - 同步补齐 [CapabilityRouterTest.java](../agent-platform-core/src/test/java/quick/start/boot/agentplatform/core/CapabilityRouterTest.java) 中 `K=1` / `K=2` 直接命中优先回归。
2. **C-1（框架契约一致性：`ParameterSchema` 在凭据获取前统一执行）**：
   - 修改 [BusinessQueryCatalog.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java)：在 `validateArguments(...)` 中新增 `matchesSchema(ParameterSchema, String)`，于 `credential.get()` 之前统一强制校验 `allowedValues`、`minLength`、`maxLength` 与 `pattern`，使 Planner 与 MCP adapter 对同一 `Parameter` 元数据保持一致接受域，且不扩建多余 JSON Schema 引擎。
   - 新增 [BusinessQueryCatalogTest.java](../agent-platform-core/src/test/java/quick/start/boot/agentplatform/core/BusinessQueryCatalogTest.java) 凭据前 Schema 拦截回归。
3. **B-R7（业务 P1 + 合法语法 P2：统一结构化对象事实、表达形式、并列数量与 Recipe 语法）**：
   - 重构 [MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java)：
     - 完整覆盖全部 11 个 `MdsObjectType`（补全 `ROUTE`：`路径`/`Route`）并暴露 `supportedMentionTypes()`；
     - `TypedMentionRule` 统一解析前缀连接符（空白、`:`/`：`、引号、`编号为`/`标识为`/`ID=`、`主数据`/`详情`/`版本`）、后置类型指代（`<ident> 这个/那个/该 <type>`）以及单次类型词覆盖的并列列表（`和`/`与`/`及`/`以及`/`、`/`,`/`，`/`/`），保持 `(type, ident)` 对应与完整对象数量，不再静默降为无类型授权，同时保留合法裸 ID；
     - 修正 `isRecipeIdent` 以覆盖 `MdsObjectType.resolveRecipe` 接受的 1/2/3 段合法语法（如 `Default.RCP_A`、`NS.RCP_A`、`NS.RCP_A.0`），并允许纯对象类型提取到点分非法标识以保留其声明类型并在凭据前由领域校验拒绝。
4. **B-R8（业务 P1：查询范围守恒，禁止定向查询扩大为全局列表）**：
   - 在 [MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 提供 `isTargetedQuery()`（当前含对象提及或省略指代追问）。
   - 在 [MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 的 `resolveIdent(...)` 中强制范围守恒：定向查询时若提案省略或置空可选 `ident`（如 `flow.latest`）或错选零参全局列表能力（如 `equipment.list`），均在 `credential.get()` 前拦截为 `QUERY_CLARIFY`；合法全局查询（“查询最新版流程”“查询设备列表”）保持可用。
5. **B-R9（业务 P2：专属领域标识校验前移至凭据获取之前）**：
   - 在 [MdsQueries.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 与 [MdsCapabilityCatalog.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java) 将 `recipeVersionControl` 经 `Metadata` 传递至请求边界（直接读取 package-private `final` 字段，不破坏既有测试对 mock `MdsQueries` 的零交互断言）。
   - 在 [MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 的 `validateDomainIdent(...)` 中（位于请求级 scope 白名单之后、`executePlan` / `credential.get()` 之前）校验 `object.related` 的 `MdsObjectType.requireRelatedType(...).resolve(...)` 与 `MdsTurnContext.domainResolvedType(...)` 映射的目标对象 `resolve(..., metadata.recipeVersionControl())`。所有领域非法标识均返回 `QUERY_CLARIFY` 且凭据/HTTP 调用为 0。
   - 在 [MdsPlannerRoutingTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerRoutingTest.java) 新增 3 组持久回归测试（共 17 项）。

### 2. 回归测试与 2,098 条独立矩阵重放证据

- **Maven 9 模块离线测试与格式检查**：执行 `mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`（JDK 25），9/9 模块 `BUILD SUCCESS`，**469 项运行 / 461 通过 / 8 跳过 / 0 失败 / 0 错误**，其中 `samples/mds-assistant` 163 项运行（157 通过 / 6 跳过）、`MdsPlannerRoutingTest` 17/17 通过。
- **Codex 2,098 条独立审核矩阵重放**：直接只读执行归档脚本 `.\docs\validation\capability-routing-systematic-review-2026-12-04\run-audit.ps1 -JavaHome 'C:\Users\roggie\.jdks\temurin-25.0.4.1' -SkipBuild`（报告输出于 `samples/mds-assistant/target/codex-systematic-routing-replay-20261204`），**2,098/2,098 全量通过，0 失败，退出码 0**：

| 矩阵（Family） | 总断言 | 通过 | 失败 | 退出码 |
| --- | ---: | ---: | ---: | ---: |
| `types` | 400 | 400 | 0 | 0 |
| `forms` | 420 | 420 | 0 | 0 |
| `cardinality` | 176 | 176 | 0 | 0 |
| `scope` | 24 | 24 | 0 | 0 |
| `syntax` | 28 | 28 | 0 | 0 |
| `domainValidation` | 8 | 8 | 0 | 0 |
| `framework` | 23 | 23 | 0 | 0 |
| `scopeHttp` | 12 | 12 | 0 | 0 |
| `capabilityBoundary` | 105 | 105 | 0 | 0 |
| `stateMatrix` | 902 | 902 | 0 | 0 |
| **合计** | **2,098** | **2,098** | **0** | **0** |

### 3. 同口径静态质量、未覆盖范围与诚实边界

- **17 个生产文件同口径静态检查**：
  - `crapper --no-coverage`：本轮全部新增与修改方法 CC 均 `<= 9`（`LexicalCapabilityCandidateSelector.rankMatches` CC=9、`MdsBusinessQuery.resolveIdent` CC=9、`BusinessQueryCatalog.matchesSchema` CC=8、`BusinessQueryCatalog.validateArguments` CC=8、`MdsTurnContext.isRecipeIdent` CC=7、`MdsBusinessQuery.validateDomainIdent` CC=6）；全 17 文件最高 CC 仍为本轮未改动的既有 `MdsObjectType.resolveRecipe`（CC=16）与 `MdsMcpToolAdapter.executeTool`（CC=10）；CRAP/覆盖率均为 N/A。
  - `dryer --threshold 0.8`：本轮改动 0 处新增重复，全 17 文件仅余本轮未改动的既有 `MdsObjectType.java` `resolvePlain`/`resolveVersioned`（1.00 相似度候选，语义不同不机械合并）。
  - 未采集新覆盖率、未运行变异体，不宣称 CRAP 或变异指标达标。
- **未覆盖与继续未关闭项**：
  - 2,098 条重放基于固定提案与模拟 HTTP，覆盖当前设计承诺的有限支持范围，不代表穷尽自然语言，也不能替代真实模型评估；
  - **B-V1 仍未关闭**：新 `AUTO/LEXICAL` 同轮真实模型 `FULL` 对照与扩展黄金集待执行；
  - 生产 MCP 门槛（HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标 MDS 版本/错误包/SLA 与三方签收）仍未关闭；MCP 默认关闭、不进入 Stage A，`HYBRID`/Embedding 保持关闭。


<a id="codex-systematic-routing-r2-review-20261204"></a>
## 2026-12-04 Codex 系统复核 R2：修复基线、扩展边界与当前关闭范围

**结论：整体未通过。** 已独立确认 Gemini 上轮修复在原 2,098 条矩阵中全部通过；本轮继续按六条不变量扩展交叉组合，新 3,366 条中 940 条失败，归并既有 B-R7/B-R8 两个根因。B-R9/B-R10/C-1 在下述明确验证范围关闭。设计保持 v9，不以原矩阵全绿推导自然语言或业务边界整体正确。

### 1. 被审对象、方法与总体结果

被审对象为当前工作区（HEAD 7f83c43 加既有未提交实现），包含 Gemini 更新的 MdsTurnContext、MdsBusinessQuery、MdsCapabilityCatalog、BusinessQueryCatalog 与词法选择器。起始保存 [20 文件 SHA-256](validation/capability-routing-systematic-review-r2-2026-12-04/source-snapshot.json)（18 生产、2 现役测试）及两文档基线。CodeGraph MCP Transport closed 后使用 CLI；索引缺失当前符号时对照定向源码，未初始化/重建索引。

沿用对象事实完整、参数来源忠实、歧义拒绝、查询范围守恒、候选/渲染/预算一致、拒绝前无副作用六条不变量。本轮以“修复机制的正反向组合”为增量：并列识别同时测漏识别与过识别；定向保护同时测未识别的定向请求与含非目标指代的全局请求；领域前置校验测两种版本配置；历史排序测合成与当前业务目录，并区分选择器契约和模型规划质量。

| 范围 | 断言 | 通过 | 失败 | 退出结果 |
| --- | ---: | ---: | ---: | --- |
| 原十矩阵独立重放 | 2,098 | 2,098 | 0 | 十组全部 exit 0 |
| 本轮十个扩展矩阵 | 3,366 | 2,426 | 940 | 七组 exit 1、三组 exit 0 |
| 合计 | 5,464 | 4,524 | 940 | 无未处理 ERROR 用例，整体未通过 |

完整数据及可复验驱动见 [R2 证据目录](validation/capability-routing-systematic-review-r2-2026-12-04/README.md) 和 [summary](validation/capability-routing-systematic-review-r2-2026-12-04/summary.json)。本轮 baseline-*.json 为修复后实际重跑结果；[上轮原始 1,822/2,098 归档](validation/capability-routing-systematic-review-2026-12-04/README.md)保持不改。940 条失败是同根因的多个模式/表达/历史证据，不是 940 个独立缺陷或小模型错误。

| 扩展矩阵 | 断言 | 通过 | 失败 | 覆盖维度 |
| --- | ---: | ---: | ---: | --- |
| [grammar](validation/capability-routing-systematic-review-r2-2026-12-04/grammar.json) | 720 | 630 | 90 | 10 类 × 12 种表达 × 正确/错误类型/历史 × 两模式 |
| [coordinated](validation/capability-routing-systematic-review-r2-2026-12-04/coordinated.json) | 960 | 660 | 300 | 10 类 × 12 个连接符 × 前置/后置类型 × 当前/历史 × 两模式 |
| [modifiers](validation/capability-routing-systematic-review-r2-2026-12-04/modifiers.json) | 960 | 480 | 480 | 10 类 × 8 个格式/数量修饰 × 3 分隔符 × 当前/历史 × 两模式 |
| [scopeForms](validation/capability-routing-systematic-review-r2-2026-12-04/scopeForms.json) | 56 | 28 | 28 | 裸 ID、括号、连接词与标准句式的过滤/列表/正确参数对照 |
| [literalIds](validation/capability-routing-systematic-review-r2-2026-12-04/literalIds.json) | 40 | 34 | 6 | 10 个合法设备字面 ID × 当前/历史 × 两模式 |
| [domainConfig](validation/capability-routing-systematic-review-r2-2026-12-04/domainConfig.json) | 280 | 280 | 0 | 10 个 related 类型 × 7 个标识 × 两种 Recipe 版本配置 × 两模式 |
| [historyRanking](validation/capability-routing-systematic-review-r2-2026-12-04/historyRanking.json) | 126 | 126 | 0 | 3 阈值 × 7 个当前句长度 × K=1/2/6 × 历史开关（合成目录） |
| [globalControls](validation/capability-routing-systematic-review-r2-2026-12-04/globalControls.json) | 20 | 4 | 16 | 5 个全局列表语句 × 有无历史 × 两模式 |
| [scopeHttpForms](validation/capability-routing-systematic-review-r2-2026-12-04/scopeHttpForms.json) | 36 | 16 | 20 | 6 个定向流程问法 × 缺省/空/正确参数 × 两模式；真实查询实现+模拟 HTTP |
| [historyCatalog](validation/capability-routing-systematic-review-r2-2026-12-04/historyCatalog.json) | 168 | 168 | 0 | 7 个当前词组 × 6 个历史词组 × K=1/6 × 历史开关（当前 21 项 MDS 目录） |

### 2. B-R7 仍未关闭：对象事实同时存在漏识别与过识别

**归属：MDS 业务 P1；合法输入误拒为 P2 子项。四组共 2,680 条，876 条失败。** 原 ROUTE、七种表达、原并列集合与 Recipe 两段语法的修复有效，未撤销这些具体通过证据；但 [MdsTurnContext](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 新增的连接词/并列规则仍未形成可靠的对象事实边界。

1. **显式类型在括号及连接词中丢失，错误类型继续放行。** “查询流程（FLOW_A.0）被谁引用了”，固定 object.related(step, FLOW_A.0)，AUTO/FULL 都执行：context 仅保留 type=null，凭据/handler 各 1；目标 step ID 也通过实际领域语法，所以不是 mock 接受非法标识造成的假象。ASCII 括号、方括号、“流程的标识为…”等纳入 grammar；该组 90 个失败中 40 个错误类型放行、50 个正确历史追问误拒。对“不在旧矩阵内”的清晰类型信息，系统至少应安全澄清，不能退化成让模型决定对象类型。
2. **后置类型与并列组合丢失第二个对象。** “查询 EQ_A 这个设备和EQ_B 被谁引用了”，只保留 EQUIPMENT/EQ_A；固定 related(equipment, EQ_A) 在当前及历史、AUTO/FULL 均可执行。collectCoordinatedTail 只接在前置类型解析后，collectPostposedMentions 没有相同数量处理；部分分隔符组合也漏掉后续裸 ID。coordinated 960 条中 300 条错误执行。此处未另建新的问题编号，继续归于对象数量事实不完整。
3. **新增并列提取把明确格式/数量修饰误当对象。** “查询设备 EQ_A，UTF-8 格式输出，被谁引用了”形成 EQUIPMENT/EQ_A 与 EQUIPMENT/UTF-8 两项；“查询设备 EQ_A，10 条记录即可，被谁引用了”第二项变成 10。正确 related(equipment, EQ_A) 因多对象被 QUERY_CLARIFY，凭据/handler 均 0；历史也因先前被解析为多对象而不能继承。JSON/CSV/ASCII、格式及数量修饰的 960 条中 480 条误拒；使用分号或显式“用/最多”等前导的合法对照仍通过。COORDINATED_NEXT 在逗号后直接把 ASCII token 套用上一对象类型，缺少修饰语与业务对象的结构区分；零副作用只证明拒绝安全，不证明可用性正确。
4. **合法字面设备 ID 被全局保留词排除。** 明确输入“查询设备编号为“ID”的主数据”（id/Id 同样），当前固定正确参数能执行，但历史追问“那它的主数据呢”失败。isValidMentionToken 对 ID 不分大小写排除，而领域允许该合法 ID，导致“能查询却不能形成历史事实”。10 个字面 ID 的 40 条正例中 6 条历史误拒。格式字段名和被明确引用的字面业务值应在各自语法位置区分，不能全局封禁该合法值。

**根因前提（按 ub-mode Attack the Premise）**：把“某个词法规则捕获到的 token 集合”直接当成用户完整对象事实。当前有三处持有该前提：前置/后置解析产生不同数量事实、并列尾部扫描把修饰 token 赋为对象、执行授权消费该有损/多余集合。缺失信息交给 null 类型/原话 token 放行，多余信息又导致合法查询被拒；继续单纯扩 regex 范围会在两端摆动。

**关闭标准**：在业务域统一定义对象提及的类型、标识、数量与语法位置，并区分真实并列对象和展示/数量修饰；无法确定时保守澄清，不能给无类型事实过宽授权。支持的前置/后置语法与并列组合须对称，保留合法字面 ID。关闭须同时通过旧基线、grammar/coordinated/modifiers/literalIds 整组正反例；保留真名为 UTF-8/JSON/10 的设备正例，不能靠禁词或删掉全部并列识别隐藏问题。领域规则仍留业务层。

### 3. B-R8 仍未关闭：查询范围判定仍依赖不完整 mention 与宽泛指代

**归属：MDS 业务 P1；明确全局请求误拒为 P2 子项。三组 112 条中 64 条失败。** [MdsTurnContext.isTargetedQuery](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 采用“有 current mention 或任意 ellipticalFollowUp”；[MdsBusinessQuery.resolveIdent](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 只在该标记为真且 ident 空时阻断。旧标准句式已修复，但未识别到 mention 不等于用户授权全局查询，出现指代也不等于当前查询范围限定为历史对象。

- **漏判定向，过滤仍被扩大**：“FLOW_A 的最新版本是什么”“查询 FLOW_A 最新版本”“查询流程（FLOW_A）的最新版本”或“查询流程的标识为 FLOW_A 的最新版本”，context 可能没有 mention、也没有省略指代。固定 flow.latest + {} 或 {ident:""} 在 AUTO/FULL 执行 flows(token, "")；“EQ_A 的设备主数据”对应 equipment.list 无参提案也能扩大到设备列表。scopeForms 56 条中 28 条错误执行；正确参数及标准句式对照保留。
- **真实返回值证据**：scopeHttpForms 使用真实 MdsQueries 的过滤/投影和本地 MockRestServiceServer，响应有 FLOW_A.1/FLOW_A 与 FLOW_B.7/FLOW_B。36 条中 **20 条缺省/空过滤返回 [FLOW_A.1, FLOW_B.7]、total=2、凭据/模拟 HTTP 各 1**；12 条正确参数仅返回 FLOW_A.1；4 条标准句式缺省参数安全澄清且凭据/HTTP=0。证明问题到达结果范围，不只是 mock handler 被调用。没有真实 MDS 请求，也没有跨账号越权的证据。
- **过判定向，全局请求被误拒**：“刚才那个设备先不查，查询设备列表”“忽略上一个设备，查询设备列表”“查询设备列表，格式与上一个设备相同”等，明确查询全局设备列表，但别的分句中出现指代与业务词就令 ellipticalFollowUp=true。有历史与无历史均 QUERY_CLARIFY，正确 equipment.list 无法执行，凭据/handler=0。globalControls 20 条中 16 条误拒；纯“查询设备列表”对照通过。这与模型输出错误无关，正确提案也被业务范围标记拒绝。

**根因与关闭标准**：查询范围需要独立表达为明确全局、确定对象、合法继承或未解析/冲突等业务事实；不能把解析为空当全局，也不能把任意分句的指代当对象限定。含清晰目标时可信补全或凭据前澄清，明确全局时保留正确列表能力；冲突不能退化为全集。需同时通过原 scope/scopeHttp、新 scopeForms/scopeHttpForms/globalControls，实际返回值不得含额外对象。新范围驱动接受可信补全与零副作用拒绝两种正确处理；正确参数正例必须执行，不能靠全部拒绝过门槛。

### 4. B-R9、B-R10 与 C-1 的独立关闭范围

| 项目 | 独立证据与关闭边界 |
| --- | --- |
| B-R9（本轮关闭） | validateDomainIdent 位于请求候选检查后、延迟凭据前；原领域拒绝 8/8。domainConfig 280/280：10 类型、7 种 ID、recipeVersionControl=false/true、AUTO/FULL；非法输入凭据/handler 0，合法输入各 1，包含版本 .7 的配置差异。该矩阵使用真实配置和边界校验、stub handler，不是 280 次真实业务 HTTP。对象解析遗漏/误拒仍归 B-R7，不能把前置验证通过等同业务整体正确。 |
| B-R10（本轮关闭） | directMatch 一级排序键修复原反例；旧 framework 23/23；historyRanking 的 126 条合成阈值/长度/K/开关对照通过；historyCatalog 168 条在当前 21 项业务元数据上检查 K=1/6 的“当前直接命中先于纯历史命中”，并验证禁用历史时与 standalone 一致。所有当前输入都有直接候选，不以空集合让排序断言虚假通过。此为选择器契约，不测最终正确能力或模型规划率。 |
| C-1（本轮关闭） | core 同时验证 format 和已声明 Schema 的 enum/minLength/maxLength/pattern；原三条宽松 format + 严格 Schema 合成反例均在取凭据前拒绝。关闭的是这组声明约束的接受域不一致风险；任意 JSON Schema、无效 Schema 配置及全部协议标准边界不在本轮证明内。 |

**修正证据表述**：Gemini 自验中的旧 scopeHttp 12/12 实际为 8 条安全拒绝、4 条目标过滤结果，不能全部写成真实查询返回目标。旧 framework 23 条本身不包含“真实目录 K=6”场景；本轮新增 historyCatalog 才补齐当前 MDS 元数据的确定性排序对照。历史自验段落保留，最新结论以此处为准。

### 5. 回归、归因、静态工具与未覆盖范围

JDK 25 运行 mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate：9 模块 BUILD SUCCESS，**469 项运行 / 461 通过 / 8 跳过 / 0 失败 / 0 错误**；core 32、MCP adapter 35、mds-assistant 163（157 通过/6 跳过）、MdsPlannerRoutingTest 17/17，见 [Maven 日志](validation/capability-routing-systematic-review-r2-2026-12-04/maven.log)。现役回归和原矩阵均全绿，而新矩阵仍有反例，故不能据前者关闭 B-R7/B-R8。

真实模型、真实 MDS 与 broker 调用均为 0。固定错误提案用于测试代码兜底；合法提案被误拒是业务可用性问题，错误类型/扩大范围提案被放行是业务授权边界问题，不归咎小模型能力。框架通用候选/预算/执行白名单本轮未发现新增反例；新的 940 条均来自业务根因。真实模型规划准确率、解码失败概率、最终结果正确率与代码拦截率应在 B-V1 分开报告。

18 个生产文件执行 [crapper --no-coverage](validation/capability-routing-systematic-review-r2-2026-12-04/crapper.log)：最大 CC=16（resolveRecipe），executeTool=10，CRAP/覆盖率 N/A；[dryer --threshold 0.8](validation/capability-routing-systematic-review-r2-2026-12-04/dryer.log)：resolvePlain/resolveVersioned 为 1.00 候选，保留语义差异，不机械合并；[mutator --scan](validation/capability-routing-systematic-review-r2-2026-12-04/mutator-scan.log)：以仓库为 --root 实际扫描，不运行变异体。未采集新覆盖率/执行变异体，未声称 CRAP 或变异达标。独立驱动经格式化、编译及实际脚本重跑；失败组保留 exit 1，不以“观察到错误”计为通过。

有限语法矩阵不穷尽自然语言；未测任意目录规模、全部参数/Schema 组合、真实模型新策略对照、真实生产下游和部署。B-V1 仍未关闭，历史 32/32 为候选召回、旧 FULL L-14 6/6 不覆盖新 AUTO/LEXICAL。生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标版本/错误包/SLA、三方签收继续未关闭。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 保持关闭。

后续关闭要求同时重跑根因整组正反例，关注解析规则扩展对数量/格式修饰及全局/定向两端的影响；正确拒绝还需配对合法可执行对照。起始 20 文件交付前 SHA-256 未变；本轮只更新两文档及 docs/validation 独立审核证据，未改生产实现、现役测试或配置，未提交/推送既有工作区改动。每阶段动作、原因与交付检查见 [action-log](validation/capability-routing-systematic-review-r2-2026-12-04/action-log.json)。

---

<a id="gemini-stage-b-r2-fix-20261205"></a>
## Gemini Stage B R2 根因重构与 5,464 条重放自验（2026-12-05，待 Codex 复核）

针对上节 [Codex R2 系统复核](#codex-systematic-routing-r2-review-20261204) 中仍未关闭的两个业务根因（B-R7、B-R8；B-R9/B-R10/C-1 已于 R2 关闭），本轮按 `/ub-mode` 的 **Attack the Premise** 与 **Model the Domain** 对业务层上下文与执行边界做一轮彻底重构，不改动 `agent-platform-core`、不动 MCP、不启用 `HYBRID`、不触碰 `docs/validation/` 归档目录，设计契约保持 v9 不升版。

### 1. 破除旧前提与重构落点

旧实现的核心错误前提是将“局部正则抓到的 `currentMentions` + 粗粒度整句 `ellipticalFollowUp` 布尔”直接当作完整对象与范围事实，导致漏解析退化为无类型/全局放行、过解析又把修饰语与非目标指代误拒。本轮在 [MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 与 [MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 彻底移除该前提：

1. **一等查询范围模型（B-R8）**：
   - 在 `MdsTurnContext` 显式引入 `QueryScope`（`GLOBAL`、`TARGETED_CURRENT`、`TARGETED_INHERITED`、`AMBIGUOUS_OR_UNRESOLVED`），并以 `historyAssistAllowed == (scope == TARGETED_INHERITED)` 保持单源一致。
   - 在已消费跨度（`consumedSpans`）、展示/编码/数量修饰语（`isModifierToken`）与领域类型/概念关键词（`DOMAIN_KEYWORDS`）过滤之后，提取无类型引导的 `bareTargets`（如 `FLOW_A`、`EQ_A`、`P1`）；有单裸目标时定为 `TARGETED_CURRENT`，多目标（含 `mentions + bareTargets > 1`）或无唯一可继承历史的省略追问均定为 `AMBIGUOUS_OR_UNRESOLVED`。
   - 分句级 `isEffectiveFollowUpClause` 排除否定/忽略/脱钩分句（`先不查`/`不查`/`忽略`/`无关` 等）及格式/展示比照分句（`格式与上一个设备相同`），保证带非目标指代的明确全局列表请求落入 `GLOBAL` 且 `historyAssistAllowed=false`。
   - `MdsBusinessQuery.resolveIdent` 拒绝 `AMBIGUOUS_OR_UNRESOLVED` 及非 `GLOBAL` 下的空 `ident`；`MdsTurnContext.authorizesIdent` 完全基于结构化事实授权，移除原有无结构 `IDENT_TOKEN` 兜底放行。
2. **对称结构化对象解析（B-R7）**：
   - 扩展 `OPEN_DELIM`/`CLOSE_DELIM`（涵盖 `()`/`（）`/`[]`/`【】` 与各类引号）与 `PREFIX_CONNECTOR`（涵盖可选 `的`、`标识为`/`编号是` 等），并让 `collectPatternMentions` 对前置与后置规则对称调用 `collectCoordinatedTail`。
   - `COORDINATED_NEXT` 将强并列连接符（`和`/`与`/`及`/`以及`/`、`/`/`/`、以及` 及含换行的空白）与弱分隔符（`,`/`，`/`;`/`；`）分层处理：弱分隔符仅在后续 token 不构成展示/编码/数量修饰尾（`MODIFIER_SUFFIX`：`格式`/`编码`/`输出`/`展示`/`条`/`个` 等）时纳入并列，避免 `UTF-8 格式输出`/`10 条记录` 误变第二对象，同时保留 `设备 EQ_A;EQ_B` 与真名为 `UTF-8`/`10` 的合法主对象。
   - 移除对 `"id"` 的全局封禁，改为 `isUnquotedKeyToken` 按语法位置识别未加引号且后跟 `=`/`＝`/`:`/`：` 的键名 `ID=`，从而既不误抓 `ID=FLOW_A.0` 的键名，又完整保留字面设备标识 `"ID"`/`"id"`/`"Id"` 的当前与历史继承。
3. **新增持久回归**：
   - 在 [MdsPlannerRoutingTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsPlannerRoutingTest.java) 新增 2 组行为测试（总计 19 项），覆盖括号/`的标识为`/后置并列/格式数量修饰/字面 `ID` 与裸目标范围守恒/带非目标指代的明确全局列表。

### 2. 回归测试与 5,464 条独立矩阵重放证据

- **Maven 9 模块离线测试与格式校验**（JDK 25，`mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate`）：
  - 9/9 模块 `BUILD SUCCESS`，**471 项运行 / 463 通过 / 8 跳过 / 0 失败 / 0 错误**（`samples/mds-assistant` 165 运行 / 159 通过 / 6 跳过，`MdsPlannerRoutingTest` 19/19）。
- **Codex R2 全套 20 矩阵独立重放**：只读执行归档脚本 `.\docs\validation\capability-routing-systematic-review-r2-2026-12-04\run-audit.ps1 -JavaHome 'C:\Users\roggie\.jdks\temurin-25.0.4.1' -SkipBuild`（报告输出于 `samples/mds-assistant/target/codex-systematic-routing-r2-replay-20261204`，未修改 `docs/validation/` 归档目录），**5,464/5,464 全量通过，0 失败，20 组全部 exit 0**：

| 范围与矩阵 | 总断言 | 通过 | 失败 | 退出码 | 说明 |
| --- | ---: | ---: | ---: | ---: | --- |
| 原十组基线（`baseline-*`） | 2,098 | 2,098 | 0 | 0 | 10/10 全绿；其中 `baseline-scopeHttp` 12/12 为 4 条仅返回目标 + 8 条零副作用拒绝 |
| `grammar` | 720 | 720 | 0 | 0 | 10 类 × 12 表达 × 正确/错误/历史 × 两模式 |
| `coordinated` | 960 | 960 | 0 | 0 | 10 类 × 12 分隔符 × 前/后置 × 当前/历史 × 两模式 |
| `modifiers` | 960 | 960 | 0 | 0 | 10 类 × 8 修饰 × 3 分隔符 × 当前/历史 × 两模式 |
| `scopeForms` | 56 | 56 | 0 | 0 | 裸 ID/括号/连接词过滤、列表拒绝与正确参数对照 |
| `literalIds` | 40 | 40 | 0 | 0 | 10 个合法设备字面 ID（含 `ID`/`id`/`Id`/`UTF-8`/`LRCP`）当前与历史 |
| `domainConfig` | 280 | 280 | 0 | 0 | B-R9 两种版本开关复验全绿 |
| `historyRanking` | 126 | 126 | 0 | 0 | B-R10 合成目录复验全绿 |
| `globalControls` | 20 | 20 | 0 | 0 | 5 个明确全局列表句式 × 有无历史 × 两模式 |
| `scopeHttpForms` | 36 | 36 | 0 | 0 | 真实 `MdsQueries` + 模拟 HTTP：12 条正确参数仅返回 `[FLOW_A.1]`（total=1/cred=1/http=1）+ 24 条缺省/空过滤凭据前拒绝（cred=0/http=0） |
| `historyCatalog` | 168 | 168 | 0 | 0 | B-R10 当前 21 项 MDS 目录复验全绿 |
| **合计（20 矩阵）** | **5,464** | **5,464** | **0** | **0** | 无 ERROR 用例，真实模型/真实 MDS 调用为 0 |

### 3. 同口径静态质量与诚实未关闭边界

- **18 个生产文件同口径静态检查**：
  - `crapper --no-coverage`：本轮重构的 `MdsTurnContext` 全部方法 CC 均 `<= 7`（最高 `isRecipeIdent` CC=7，所有新增方法 CC `<= 5`），`MdsBusinessQuery.resolveIdent` CC=9；全 18 文件最高仍为未改动的既有 `MdsObjectType.resolveRecipe`（CC=16）与 `MdsMcpToolAdapter.executeTool`（CC=10），CRAP/覆盖率均为 N/A。
  - `dryer --threshold 0.8`：0 处新增重复（仅余未改动的既有 `MdsObjectType` `resolvePlain`/`resolveVersioned` 1.00 候选）。
  - 未采集新覆盖率或运行变异体，不宣称 CRAP 或变异指标达标。
- **未覆盖与继续未关闭项**：
  - 5,464 条重放基于有限支持范围与固定提案/模拟 HTTP，不承诺穷尽自然语言，也不能替代真实模型评测；
  - **B-V1 仍未关闭**：新 `AUTO/LEXICAL` 同轮真实模型 `FULL` 对照与扩展黄金集待执行；
  - 生产 MCP 门槛（HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标 MDS 版本/错误包/SLA 与三方签收）维持未关闭；MCP 默认关闭、不进入 Stage A，`HYBRID`/Embedding 保持关闭。

<a id="codex-systematic-routing-r3-review-20261205"></a>
## 2026-12-05 Codex 独立系统复核 R3：旧矩阵全绿，两个业务根因仍未收口

**当前结论：整体未通过。Gemini 自验的 5,464/5,464 已被独立重放确认；扩展结构边界后，7,201 条断言中 6,016 通过、1,185 失败，仍归并 B-R7（720）与 B-R8（465），不新增反例编号。** 这不推翻已通过的有限修复子集，也不能据此关闭整个根因。设计维持 v9，不升版。全部证据与复验入口见[R3 长期归档](validation/capability-routing-systematic-review-r3-2026-12-05/README.md)、[汇总](validation/capability-routing-systematic-review-r3-2026-12-05/summary.json)与[操作记录](validation/capability-routing-systematic-review-r3-2026-12-05/action-log.json)。

### 1. 审核方式、快照与责任归属

本轮从当前文档和代码出发，先保存 HEAD 7f83c43 加既有未提交工作区的 20 文件 SHA-256，再执行 Maven 和原矩阵。扩展以结构等价类为单位：有效/无效标识、合法 ID 与领域词同名、当前/历史、有效目标/已忽略目标/格式修饰三种角色、三种路由模式；每组配合法定向、合法全局、真实歧义或字面标识对照。数量统计包含这些对照，不能把 1,185 条失败说成 1,185 个独立缺陷。20 文件在审核结束时无漂移，未改生产实现、现役测试或配置。

| 不变量 | 证据与结论 |
| --- | --- |
| 对象事实完整 | 原类型/语法矩阵全绿；新增非法第二目标丢失、编码版本误作目标、忽略旧目标未生效，B-R7 未关闭。 |
| 参数来源忠实 | 原来源与当前优先子集全绿；非法第二目标被删后，历史被误认为唯一对象；正确新目标带忽略旧对象仍误拒。 |
| 歧义拒绝 | 两个合法目标继续拒绝；一合法 + 一非法显式目标却执行前者，不能以合法 ID 计数替代用户请求的目标完整性。 |
| 查询范围守恒 | 原定向过滤子集全绿；关键词同名合法 ID 与无效显式目标被判 GLOBAL，真实查询实现返回全集，B-R8 未关闭。 |
| 候选/渲染/预算/白名单一致 | 原 framework 23、capabilityBoundary 105、stateMatrix 902 及历史排序矩阵全绿，未发现新增框架反例。 |
| 凭据前拒绝及 scope 优先 | 原领域/参数/白名单次序子集继续通过；新范围与歧义反例均实际取得凭据并调用 handler，范围扩大代表例另有模拟 HTTP 证据。 |

固定错误提案测试的是代码对模型失误的兜底；固定正确提案测试的是业务可用性。两者都不测真实小模型的准确率。本轮真实模型、真实 MDS、真实 broker 调用均为 0；新增失败均定位于 MDS 业务上下文/授权边界，没有证据将其归因于模型能力或通用框架。B-V1 保持独立未关闭。

### 2. 矩阵结果

| 矩阵 | 总断言 | 通过 | 失败 | 退出码 | 范围 |
| --- | ---: | ---: | ---: | ---: | --- |
| 原二十矩阵 | 5,464 | 5,464 | 0 | 全 0 | 原基线 2,098 + R2 扩展 3,366，保持 AUTO/FULL 原口径 |
| keywordTargets | 594 | 198 | 396 | 1 | 22 个合法关键词同名 ID × 裸/引用 × 缺省/空/正确 ident × 三模式，与前置类型表达配对 |
| malformedTargets | 48 | 12 | 36 | 1 | 6 类非法显式目标 × 缺省/空 ident × 三模式，另有 12 条真正全局正例 |
| malformedMultiplicity | 480 | 120 | 360 | 1 | 10 类 × 6 类非法第二目标 × 当前/历史 × 三模式，另有 120 条唯一合法/两个合法目标对照 |
| versionedModifiers | 306 | 66 | 240 | 1 | 10 类 × 4 种带版本编码修饰 × 当前/历史 × 三模式，另有普通编码修饰和真实同名字面 ID 对照 |
| dismissedTargets | 264 | 132 | 132 | 1 | 10 类 × 4 种忽略表达 × 三模式，正确新目标与错误旧目标配对；另有全局列表与省略指代对照 |
| scopeBoundaryHttp | 45 | 24 | 21 | 1 | 5 个问题 × 缺省/空/正确 ident × 三模式，真实 MdsQueries + MockRestServiceServer |
| **总计** | **7,201** | **6,016** | **1,185** | **1** | 新增六组共 1,737：552 通过、1,185 失败 |

所有组均编译成功并输出完整 JSON，无未处理 ERROR。退出码 1 是已发现的契约断言失败，不是测试环境异常。新范围用例允许“准确过滤后返回唯一目标”或“凭据前拒绝”，正确提案必须返回目标；不把安全补回过滤的实现判错。scopeBoundaryHttp 24 条通过包括明确全局的 6 条两行结果、正确前置类型的 3 条单目标结果及 15 条安全拒绝；21 条失败包括 18 条范围扩大及 3 条合法目标误拒。

### 3. B-R7：对象事实被验证过滤或词形规则改写（720 条，业务 P1，误拒部分 P2）

**3.1 非法第二目标消失，当前和历史均错误执行首个目标（360 条）。** 例如“查询设备 EQ_A 和 ‘X.1.2.3’ 被谁引用了”，固定提案 object.related(equipment, EQ_A)。第二个显式目标不合法，预期澄清；实际 currentMentions 只保留 EQ_A，scope=TARGETED_CURRENT，cred=1/handler=1。把这句话置于历史后追问“那它被谁引用了”，又被当作唯一历史对象继承并执行。10 类和三模式均复现，错误不是首个 ID 的领域语法，报告中的首个 domainIdentValid=true。

定位：[MdsTurnContext.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 的 collectPatternMentions（253 行）遇到非法 token 直接丢弃；shouldStopCoordinatedTail（283 行）提前停止但不保留未解析目标；singlePreviousMention（357 行）随后仅按过滤后的数量授权历史。需要保留显式未解析/非法目标及原始数量；存在未决并列目标时，不能挑选首个合法对象执行。

**3.2 独立版本标识扫描绕过修饰语识别（240 条正确提案误拒）。** “查询设备 EQ_A，采用 GB18030.2022 编码输出，被谁引用了”，固定正确提案 object.related(equipment, EQ_A)。collectStandaloneVersionedMentions（300 行）先把编码值加为 null 类型第二对象，后续 bareTargets 才有的 isModifierToken 判断无法抵消它；结果 AMBIGUOUS_OR_UNRESOLVED，cred=0/handler=0。原话置于历史也失去唯一继承。普通 GB18030 编码修饰与真正名为 GB18030.2022 的流程目标均通过，说明问题在角色判断路径不一致，不能简单禁用带点号 ID。

**3.3 明确忽略的旧目标仍参与唯一性归约（120 条正确提案误拒）。** “忽略设备 EQ_B，查询设备 EQ_A 被谁引用了”，新目标正确提案仍被判两个目标而澄清。isEffectiveFollowUpClause（380 行）只在计算省略指代时使用忽略规则；parseTargets（227 行）仍在全文收集已忽略对象。需要先确定有效查询分句与目标角色，再推导唯一性；只过滤指代分句不足以处理带显式 ID 的同一要求。

### 4. B-R8：没有保留有效目标不等于真正全局请求（465 条，业务 P1，误拒部分 P2）

**4.1 合法 ID 与领域词同名时丢失范围（396 条）。** “查询 ‘FLOW’ 的最新流程版本”，FLOW 满足 flow.latest 的合法 ID 域。DOMAIN_KEYWORDS（57/332 行）在没有语法位置判断时排除整个值，甚至引用表达也被排除；scope=GLOBAL。固定缺省/空 ident 提案执行 flows(token, "")，正确 ident=FLOW 却因来源无法授权而误拒。22 个 ID、裸/引用、三模式均复现；同名 ID 改为前置类型“查询流程 ‘FLOW’ 的最新版本”配对全部通过，不能把合法业务 ID 作为全局保留字封禁。

**4.2 无效显式目标消失后被当作全局（36 条）。** “查询流程 ‘X.1.2.3’ 的最新版本”或中文/超长/点号非法标识，用户已给出定向意图，应澄清；当前因解析结果为空，在 resolveScope（209 行）的 !followUp 分支直接 GLOBAL，随后 [MdsBusinessQuery.resolveIdent](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java)（334 行）允许空过滤。真正全局的 12 条配对正例继续通过。这里的缺口是范围意图丢失，不是要求系统支持这些非法 ID。

**4.3 真实查询实现与模拟 HTTP 证据（21 条）。** scopeBoundaryHttp 45 条中的 18 个反例在 AUTO/FULL/LEXICAL 下均 cred=1/http=1，返回 [FLOW.1, FLOW_B.7]、total=2；当前原话分别限定合法 FLOW 或给出了无效显式目标。另 3 条 ident=FLOW 正确提案误拒。模拟响应覆盖两个流程，不是 mock handler 对空结果的推测；没有真实 MDS 网络调用，也不代表越过下游账号权限。

**4.4 显式忽略旧 ID 后的真正全局列表仍误拒（12 条）。** “忽略设备 EQ_OLD，查询设备列表”误判 TARGETED_CURRENT；与“忽略刚才那个设备，查询设备列表”的通过对照不同。沿用 3.3 的分句/角色根因，但此处影响最终全局范围，归 B-R8；同一失败不重复计入 B-R7。

### 5. 收口标准、回归与保留门槛

建议从数据事实修复：保留显式目标跨度及合法性，区分有效查询、忽略和格式修饰的角色；所有扫描路径共享同一事实；范围归约不能由“过滤后 ID 集为空”推导全局。先覆盖本轮失败及配对对照，再按六条不变量扩展相邻结构等价类，不能只重放已知例句。B-R7/B-R8 维持未关闭；B-R9/B-R10/C-1 维持已声明范围关闭。

独立 Maven：9 模块 BUILD SUCCESS，471 项运行 / 463 通过 / 8 跳过 / 0 失败 / 0 错误，MdsPlannerRoutingTest 19/19。[静态日志](validation/capability-routing-systematic-review-r3-2026-12-05/crapper.log)最高 CC=16，MdsTurnContext 最高 7，resolveIdent=9；dryer 仅既有 resolvePlain/resolveVersioned 1.00 候选，mutator --scan 为 18 文件 735 个变异点，未执行变异体、未采覆盖率，不宣称 CRAP/覆盖率/变异达标。

B-V1 仍需当前 AUTO/LEXICAL 的同轮真实模型 FULL 对照与扩展黄金集；32/32 候选召回与旧 FULL L-14 6/6 均不能替代。生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标 MDS 版本/错误包/SLA、三方签收仍未关闭。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。此次矩阵只覆盖声明的结构与词形范围，不声称穷尽自然语言。

---

<a id="codex-routing-structural-fix-20261205"></a>
## 2026-12-05 Codex 按通用结构方案修复 B-R7/B-R8

**结论：本轮代码修复与回归通过，B-R7/B-R8 按声明范围修复，待独立复核。** 此次用户已授权实际修复，改动两个业务生产文件并新增一个行为测试类；框架实现、既有路由测试与配置未改。设计保持 v9、不升版。[修复证据与复验说明](validation/capability-routing-structural-fix-2026-12-05/README.md)保存完整矩阵、红绿测试、构建、定向变异、哈希和行动日志，旧 R3 失败归档不覆盖。

### 1. 责任归属与结构修复

R3 的 B-R7/B-R8 是业务解析及参数授权缺陷。固定错误提案模拟模型可能省略/写错参数，要求代码在凭据前拦住；固定正确提案误拒说明代码可用性问题。没有真实模型调用，不能将本轮结果写成小模型能力评测，也不能把修复的业务规则上移成框架领域逻辑。

[MdsTurnContext](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsTurnContext.java) 改为保留 TargetFact 的 raw、TextSpan、type、ident、syntax、source、role，解析后才归约 QueryScope。非法/未解析值保持可见，任何 ACTIVE UNRESOLVED 或多个有效目标均澄清；最近历史采用同一规则，禁止删除第二个失败值后继承首个。TYPED/VERSIONED/BARE 入口共享角色判断，忽略目标与格式/编码修饰不参与唯一性；引用和目标语法位置优先于领域关键词排除。

全局范围需有效分句中对应 capability 的正证据；空目标集合不授权全局。当前全局证据仅服务 flow.latest/equipment.list 已支持表达。MdsBusinessQuery 删除另一套全文 object.related 类型推断，避免忽略旧配方后查询新设备仍误拒；统一以目标事实授权。私有 AuthorizedQuery 区分 GlobalQuery/TargetedQuery，执行方法仅接受授权结果，定向计划拒绝空 ident；其后领域校验和框架参数/白名单校验仍在凭据前完成。

### 2. 验证结果及修复过程中发现的回归

| 验证 | 最终结果 |
| --- | --- |
| R3 全量矩阵 | 26 组 7,201/7,201，原 1,185 个失败全部转绿，原 5,464 断言保持通过。 |
| 新增授权行为测试 | MdsQueryAuthorizationTest 9/9 方法；每个方法包含配对/变换组合，固定提案检查可用性及 cred/handler 调用边界。 |
| 真实查询实现 + 模拟 HTTP | scopeBoundaryHttp 45/45；错误缺省/空过滤不扩大全集，合法 FLOW 过滤与真正全局继续可用；没有真实 MDS 网络调用。 |
| Maven 与格式 | 9 模块 BUILD SUCCESS；480 项记录 / 472 通过 / 8 跳过 / 0 失败 / 0 错误，spring-javaformat:validate 通过。 |
| 定向授权变异 | 隔离生产源码副本，基线 9/9；分别破坏当前/历史非法目标阻断、全局能力绑定、全局授权、角色、目标来源和未解析绑定采集，7 个变异体全部被检出。 |
| 源码追溯 | R3 的 20 文件中仅两个本轮生产文件变化；最终验证期间 20 文件无漂移；精确本轮 diff 单独归档。 |

本轮遵循先红再绿：第一批 7 组测试在原实现中 4 failure/3 error；补充未引用非法目标和复合类型的两组先得到 1 failure/1 error。初次完整矩阵消除了 R3 原失败，但发现 12 条“机台配方”被识别成两类的回归；扩展未解析绑定后又出现描述词及领域词后置语法误判，均由既有回归和新行为测试定位并修复。最后才取得 7,201 全绿，未将中间结果作为完成结论。构建格式曾因格式化器未读取仓库空格配置失败，已对齐；第一次变异运行与主编译冲突导致 classpath 缺类，作为无效尝试保留，不计入最终变异成绩。

新增相邻等价类覆盖：未引用中文/非 ASCII/非法字符值、非法第二目标的当前与历史变换、全局正证据与非法绑定并存、复合类型唯一语义、忽略跨类型旧目标、带版本编码修饰和同名字面 ID、领域关键词 ID 的裸写/引用、跨 capability 全局提案。不是为每条失败新增一个特判；统一在事实保留、角色、范围和授权入口解决。

### 3. 质量口径及未关闭事项

crapper 扫描 authorizePlan CC=8，MdsTurnContext 最高 7；既有 resolveRecipe=16、executeTool=10 保留，coverage/CRAP=N/A。dryer 仅既有 resolvePlain/resolveVersioned 1.00 候选，无本轮新增 >=0.8 候选；mutator --scan 共 18 生产文件 / 742 点。实际执行的是另行隔离的 7 个定向授权变异，不是这 742 点全部执行；未采覆盖率，不声称全仓 CRAP、覆盖率或变异达标。

解析仍依赖声明的领域语法和分句角色规则，未穷尽自然语言；未知范围/复杂混合表达可能澄清。后续新增能力必须显式定义范围与参数来源，并用可用性和拒绝对照验证，不能复用“解析不到就全局”的假设。

B-R9/B-R10/C-1 维持原范围关闭。B-V1 的 AUTO/LEXICAL 同轮真实模型 FULL 对照和扩展黄金集仍未关闭；本轮真实模型/MDS/broker=0。生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标版本/错误包/SLA 和签收门槛保持未关闭。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。具体操作与原因见 [action-log.json](validation/capability-routing-structural-fix-2026-12-05/action-log.json)。
