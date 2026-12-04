# 业务能力分级路由架构设计方案（2026-12-03）

> **状态**：设计契约 v9 和原功能 P1/P2、CQ-1/2/3 结论保留。2026-12-04 已独立复测当前打包应用，MCP JSON 错误码、MCP 查询指标及 Web null capability 指标修复通过本机实机验证，A/B/C 权限及 32 路并发隔离复测通过；9 模块回归 416 项、8 跳过、0 失败/错误。生产 MCP 身份链、执行期凭据过期竞态、真实模型下 Web/MCP 一致性与三方签收仍未完成，MCP 默认关闭，不进入 Stage A；内部 Planner 候选路由与 HYBRID 仍未实施。最新结论见[独立实机复测](capability-routing-architecture-review-2026-12-03.md#codex-stage0-protocol-metrics-retest-20261204)。
>
> **设计原则**：
> 1. 框架提供跨业务可复用的目录、候选选择、预算和执行白名单机制；业务层负责能力含义、意图、可信身份、授权、对象语义与敏感数据策略。
> 2. 不保留兼容架构：旧全量拼接入口直接由新流程替换，不维护新旧双轨或绕过请求白名单的执行入口。
> 3. 只把通用问题作为框架能力；没有真实需求或证据支撑的分支不预建，领域规则不进入框架核心。
> 4. 按场景选择复杂度：小型目录优先 FULL；中型目录先用 LEXICAL；HYBRID 需有实测收益及获批的数据边界。单域目录规模、固定查询计划复杂度与治理域数量分别处理；不把 MDS 原始交易数当作模型工具数，也不因 MDS 模块多就引入多域分派。

---

## 1. 背景与问题实证

在 [MDS Planner 真实模型验证（2026-12-02）](validation/mds-planner-live-2026-12-02/README.md) 中，当 `samples/mds-assistant` 扩展至 **21 项只读能力** 后，现有“构造期调用 `BusinessQueryCatalog.plannerDescription()` 将全部能力一次性拼入单次 Prompt”的做法暴露出明确瓶颈：

1. **Prompt 膨胀与小模型注意力稀释**：21 项全量目录使单次请求输入达到 **2,464 ~ 3,130 tokens**。现有可追溯固定基线的 planPass 为 **26/40（65.0%）**；验证目录没有支持 **87.5%** 的同配置原始结果，因此本稿不把该数值当作已验证结论或验收基线。固定题集包含 32 条 BUSINESS_QUERY，评测口径见第 6 节及验证记录。
2. **推理耗时随 Prompt 增长**：3,000+ tokens 的首 token 预填充显著拉长本地推理延迟（中位耗时 11s ~ 19s）。
3. **无法支撑后续 50 ~ 500+ 项能力演进**：能力规模继续增长时，单一全量 Prompt 会带来上下文占用、召回质量和维护成本风险；多个独立业务域共享入口时，还需分别处理凭据与护栏边界。当前 21 项单域证据只能说明应验证候选筛选，不足以推导出固定容量上限或立即引入多域路由。
4. **旧 API 职责耦合**：当前 [BusinessQueryCatalog.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java) 耦合了“能力注册表 + 硬编码全量文本拼接 + 执行校验”，缺少分组、常驻约束、按候选子集执行校验与硬 token 预算控制；[MdsBusinessQuery.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 在构造期将全量目录固化为静态字符串 `instructions`。

### 1.1 MDS 能力规模与统计口径

本方案不再把 MDS 底层操作数量和助手业务能力数量混用。基于本地 MDS 源码工作区的静态盘点（盘点时外部仓含未提交/未跟踪改动，对应当时工作区状态，不应视为干净 HEAD 快照或生产部署清单）：85 个非 `UNKNOWN` 的 `MDSClassEnum` 值中，生产 `@ServiceDefinition` 使用 74 个类 ID；722 个生产服务定义展开为 1,424 个 class-transaction 注册组合，其中显式只读交易清单覆盖 513 个组合；`utility` 下另有 22 个控制器和 146 个 HTTP 映射声明（混合读写，尚未筛出只读子集）。当前助手目录则为 21 个业务能力（13 个单服务/单业务查询、7 个固定组合、1 个横向通用查询）。513 是适配候选规模，不是对外 MCP tool 数，也不证明部署已启用。组合能力不按底层 API 任意排列统计，当前只有业务预定义的 7 个计划（15 个静态步骤）。扫描方法、交易清单与调用依赖见 [MDS 服务能力盘点](mds-service-capability-inventory-2026-12-03.md)。

`mds-assistant` 当前是 Web/Planner 应用，尚未接为 MDS MCP server。MCP 化要复用同一业务能力目录、适配器和固定计划；不能另造一份工具注册表或绕过既有授权。框架 MCP 传输及通用认证桥接不能替代 MaxKey/OIDC 主体到 MDS 业务会话的映射。

---

## 2. 框架层与业务层职责边界（严格单向依赖）

模块保持严格单向依赖：保留内部 Planner 时为业务应用 → `agent-platform-spring-ai` → `agent-platform-core`；接入 MCP 时为业务应用 → `agent-platform-mcp-adapter` → `agent-platform-core`（MCP-only 服务不强制引入 `agent-platform-spring-ai`）。业务层通过框架定义的元数据和策略接口接入；框架层与协议适配层均不得反向引用具体业务应用。

| 层次 | 负责事项 | 不负责事项 |
| --- | --- | --- |
| agent-platform-core | 不可变能力目录、候选选择 SPI、通用文本排序/融合基础、选择结果状态、预算渲染契约、请求级候选执行白名单 | 不依赖 Spring、LLM、网络或持久化；不包含业务意图枚举、领域词典、对象标识解析、身份认证或下游凭据 |
| agent-platform-spring-ai | 可选 Embedding 适配、模型对应的 TokenEstimator、向量索引与调用资源边界、低基数运行指标 | 不决定业务语义、授权和敏感信息分类；未显式启用时不调用 Embedding |
| agent-platform-mcp-adapter | 通用 MCP 传输、协议生命周期、认证桥接及可信业务凭据上下文传递 | 不决定 MDS 账号映射、MDS 会话创建、对象权限或工具业务语义 |
| 业务应用 | 声明可暴露的原子业务工具与固定组合工具、分组和路由描述；定义对象语义、可信身份、授权、MDS/Utility 操作映射、数据投影与业务回应 | 不把 class/transaction 矩阵直接导出成工具；不让模型提交 URL/交易/权限码/计划图；不把领域规则放入 core |

候选入选（Planner 路径）或工具暴露列表（MCP 路径）均不代表业务授权。Planner 路径执行前由框架校验本次实际渲染的候选 ID，MCP 路径执行前由服务端适配层校验已获准暴露的 tool ID 与类型化 schema；随后业务处理器仍须基于认证层确认的主体执行对象级授权和业务校验。
---

## 3. 内部 Planner 路由复杂度与场景边界

> **适用范围**：本节 FULL / LEXICAL / HYBRID 仅针对应用内部由 LLM 从业务能力目录选择工具的 Planner 路径。MCP server 发布固定/受控业务工具，由 MCP 客户端选择；MCP-only 服务不需要为了协议先引入 Planner、候选选择或 Embedding。
>
> **设计减法说明**：当前没有独立分组分类需求及其验证证据，因此不把 `GROUPED` 作为通用策略。若产品保留内部 Planner，单域目录先用 LEXICAL；只有实测收益和数据治理条件成立时才增加 HYBRID。

### 3.1 按实际调用路径选择复杂度

| 场景 | 推荐策略 | 适用条件 | 复杂度边界 |
| --- | --- | --- | --- |
| 小型内部 Planner 目录 | FULL | 产品确实需要应用内部 LLM 选工具，且完整目录通过目标模型预算 | 不做检索或向量化。FULL 超预算明确失败，不静默裁剪 |
| 中型内部 Planner 目录 | LEXICAL | 内部 Planner 目录增长，通用文本特征能区分能力 | 本地确定性筛选，支持 NO_MATCH，不增加额外模型服务 |
| 内部 Planner 出现语义缺口 | HYBRID（可选） | 已复现 LEXICAL 召回缺口、对照评测有净收益且数据处理范围获批 | 失败时安全回退 LEXICAL；无证据不建索引和资源池 |
| MCP-only 服务 | 不需要 Planner 路由策略 | MCP 客户端发现工具并选取调用 | 服务器端仍校验工具登记、schema、认证身份和业务授权；工具可见性不等于授权 |
| 大型单域内部 Planner | 先维持 LEXICAL | 扁平候选在真实更大工具目录上持续出现预算、Recall@K 或歧义问题 | 先验证按业务元数据分层候选；MDS 513 个只读交易组合是适配候选，不直接进入工具面或授权表 |
| 多治理域共享入口 | 独立设计身份可信链与域分派 | 另一个拥有独立身份、凭据或数据治理边界的业务域共享入口 | MDS 多对象类/Utility 模块不自动构成独立治理域；无真实需求不冻结跨域 API |

数量只是容量信号。内部 Planner 的 FULL/LEXICAL/HYBRID 根据业务工具目录预算与实测选择；MCP-only 路径看 schema、客户端发现/调用体验和服务端执行安全，不套用 Planner Prompt 指标。MDS class-transaction 矩阵先由业务适配白名单收敛成稳定用户意图；目录增长、组合计划复杂度和治理域数量分别评估。

只有内部 Planner 才共用统一预算渲染与请求级 includedIds 白名单。FULL 必须全量呈现或显式失败。MCP 的 `tools/list` 只表达可发现工具；服务端必须对每次 `tools/call` 独立验证登记能力、参数和调用主体，不能把客户端工具列表或 Planner 的 includedIds 当授权。

### 3.2 内部 Planner 的请求级候选状态机

1. 业务应用以可信请求构造选择请求；历史问句只能辅助解释当前问句，不能覆盖当前问句的直接匹配。
2. 选择器返回不可变结果：MATCHED、NO_MATCH、DEGRADED_MATCH 或 DEGRADED_NO_MATCH，状态与候选集合必须一致。
3. 统一预算渲染器形成实际提示词和 includedIds。FULL 要么全量通过预算，要么显式失败；LEXICAL / HYBRID 可按排名裁掉低优先级项。
4. 内部 Planner 的本次执行白名单严格等于实际写入 Prompt 的 includedIds。集合为空时不进入该 Planner 的业务能力执行路径；MCP 请求不经过此候选集合。
5. 内部 Planner 执行前验证计划 ID 属于本次白名单；MCP 执行前验证 tool ID 属于服务端已注册且获准暴露的工具白名单。两条入口最终都调用同一业务校验/执行服务，之后才获取 MDS 凭据和触发下游。

两种入口的候选/可见工具选择均不代表业务授权。`MPERM_OP_ID`、Utility endpoint 权限及对象级访问仍由业务适配和 MDS 服务执行。

---

## 4. 核心通用契约

### 4.1 `BusinessQueryCatalog<C>`：唯一业务执行目录（agent-platform-core）

目录保存已审核业务能力的稳定 ID、描述、参数约束与可选分组，形成不可变注册集。MDS 业务目录只登记适合受控调用的原子查询及固定组合，不登记完整底层服务矩阵。所有执行路径在解析下游凭据前强制校验各自能力范围与参数声明。

目录对象仅由可信启动装配持有。启动装配从目录生成不含 handler 的不可变描述快照，并创建分别供 Planner 与 MCP 使用的执行器；请求处理组件不得持有原始 catalog、业务侧含 raw `Capability` 的注册表（如当前 `MdsCapabilityCatalog.Registry`/`Spec`）或任何 handler-bearing 注册定义。公共 API 不返回带 handler 的注册定义，也不提供覆盖整个目录的 unscoped execute。以下类型和方法名用于表达契约，具体签名可按代码风格收敛：

```java
public final class BusinessQueryCatalog<C> {
    public List<CapabilityDescription> descriptions();
    // 可信启动装配期创建一次，注入 Planner 业务处理组件
    public PlannerBusinessQueryExecutor<C> plannerExecutor();
    // 可信启动装配期校验并冻结获准暴露子集，注入 MCP 请求处理组件
    public ScopedBusinessQueryExecutor<C> exposedExecutor(Set<String> exposedCapabilityIds);
}

public interface PlannerBusinessQueryExecutor<C> {
    AgentQueryResult<?> execute(Plan plan, RenderedCandidates rendered, Supplier<C> credential);
}

public interface ScopedBusinessQueryExecutor<C> {
    List<CapabilityDescription> descriptions();
    AgentQueryResult<?> execute(Plan plan, Supplier<C> credential);
}
```

`PlannerBusinessQueryExecutor` 每次调用均要求非空 `RenderedCandidates`，以本次不可变 `RenderedCandidates.includedIds` 作为唯一 Planner 请求级 scope（`rendered == null` 或 `includedIds` 为空直接拒绝）；`RenderedCandidates` 仅由框架预算渲染器构造，调用方不能另行拼装 scope。`exposedExecutor` 在可信启动装配时对入参执行 fail-fast 校验（拒绝 `null`、含 `null`/空白或未登记 ID），并以不可变快照冻结获准暴露集合，外部修改原集合不影响执行器，且不接受请求期变更。空暴露集本身是安全的“全部禁用”状态，应返回空描述且拒绝所有调用；若某业务部署要求至少暴露一项，由业务启动配置单独 fail-fast，而非设为框架普遍约束。MCP 工具的只读描述/schema 元数据必须与该冻结 scope 同源；其中性元数据须足以表达本阶段实际发布的输入类型、必填性和协议可表达的格式/枚举/长度约束；不得假定任意 Java 正则均可无损映射为 JSON Schema，MCP adapter 只映射能力定义中已声明且协议可表达的输入约束，不另建平行业务定义。Stage 0 正式输出为固定字段 JSON 文本投影，不承诺 MCP 协议级 `outputSchema`/`structuredContent`；如未来客户端/业务明确需要协议级输出 schema，应从同一业务能力定义同源提供。当前 `CapabilityDescription` 不含 `Parameter.format`，故不将其描述为已映射到 MCP 输入 schema；实际 schema 承诺以 `ParameterSchema` 明确声明且可映射的约束为准。两类执行器按固定顺序校验：**先校验能力属于各自 scope 与目录登记（未入选/未暴露能力直接以通用不支持错误拒绝，不触发参数错误探测），再校验参数声明，全部通过后才调用 `credential.get()` 和内部 handler**。MCP `tools/call` 还必须在协议外层请求解析后、任何能力专属参数解析/JSON Schema 校验前，先按 tool ID 检查冻结暴露 scope；未知/未暴露 ID 以通用不支持错误拒绝。ID 获准后才进行能力专属参数/schema 校验，再调用 exposed executor，由 executor 独立复核 scope/登记与业务参数。

- **应用内部 Planner（可选）**：启动装配向 `MdsBusinessQuery` 注入不含 handler 的只读业务元数据视图（描述快照、分类、摘要器）与 `PlannerBusinessQueryExecutor`，不注入原始 catalog 或 `Capability` 定义。每请求完成候选选择和预算渲染后，将实际 `RenderedCandidates` 传给执行器；空候选不得进入 `BUSINESS_QUERY` 执行。
- **MCP server**：启动装配由同一冻结的获准能力快照生成 `tools/list` 元数据/schema 与 exposed executor scope；能力元数据不得包含 handler，且须表达本阶段已承诺的输入约束；Stage 0 输出保持固定字段 JSON 文本投影，不发布协议级 `outputSchema`/`structuredContent`，MCP adapter 负责输入 schema 映射和既定输出投影。请求处理代码拿不到 catalog、全量 executor 或 raw handler。每次 `tools/call` 严格按 tool ID 暴露 scope 检查 → 能力专属参数/schema 校验 → scoped executor 再校验 scope、登记与业务参数 → 获取凭据/执行；未知或未暴露 ID 不得先返回参数细节。工具暴露与调用范围不代表 MDS 对象授权。
- **身份与数据授权**：两种入口均从可信认证链获得主体与延迟业务凭据；MDS 对象/操作授权及 Utility 权限仍由 MDS 业务适配与下游服务裁决。`MPERM_OP_ID` 不是框架或工具 schema 的模型可控参数。

`BusinessQueryCatalog` 只注册需要受控执行的业务查询能力（当前 21 项 MDS 查询），**不将聊天专用顶层元意图 `assistant.capabilities` 塞入业务查询目录**；运行期 `assistant.capabilities`（`CAPABILITY_DISCOVERY`）由 `MdsBusinessQuery` 直接读取启动注入的不可变 `CapabilityDescription` 与业务元数据快照组装响应，既消除运行期从 catalog 复制 handler-bearing 定义再重建目录的根因，也避免污染 21 项业务候选筛选或与“不放入 `includedIds`”产生执行冲突。能力 ID 与业务行为只维护一份。MCP 工具输入 schema 的类型、枚举和长度边界由同一 MDS 业务能力定义同源导出，不另建会漂移的平行注册表，也不要求 `core` 理解 MDS 领域 schema；Stage 0 输出按固定 JSON 文本投影契约返回，不发布协议级 `outputSchema`/`structuredContent`。若未来确需协议级输出 schema，再由同一业务定义同源提供。Planner 的候选 scope 与 MCP 的暴露 scope 是不同入口的约束，互不混用。

### 4.2 内部 Planner 的候选数量上限与 Token 预算

本节只约束应用内部 LLM Planner：候选数量上限 maxCandidates 限制非 FULL 选择器返回的候选数量，Prompt Token 预算限制最终渲染的能力文本长度。两者是独立约束，且只在 Planner 路径共用预算校验边界；MCP 工具发现与 tools/call 不经过候选选择或 Prompt Token 预算。

1. TokenEstimator 由框架定义接口，由目标模型适配层提供可靠计数或保守上界。core 不假定 UTF-8 字节数可以代表模型 Token 数。
2. FULL 不按相关性或预算静默裁剪：完整目录可以装入能力段预算时才生成请求；否则显式 FULL 拒绝该配置/请求。AUTO 在完整目录通过预算时选择 FULL，否则选择 LEXICAL，不隐式启用 HYBRID，并记录实际生效模式。显式策略与 AUTO 的规则在第 6.2 节统一定义。
3. LEXICAL / HYBRID 按选择器排序逐条加入候选，返回最终文本、`includedIds` 和估算 Token 数。预算超限只裁去低排名候选；未实际写入 Prompt 的 ID 不得进入 `includedIds`。结果封装为不可变 `RenderedCandidates`，构造入口仅向同包框架渲染器开放，公开访问器返回不可变集合，并作为 Planner 专用执行入口 `PlannerBusinessQueryExecutor.execute(Plan, RenderedCandidates, Supplier<C>)` 的唯一请求级白名单来源；该入口不接受调用方另行拼装的 ID 集合。示意定义：

~~~java
public final class RenderedCandidates {
    private final String promptText;
    private final List<String> includedIds;
    private final int estimatedTokens;

    // package-private；由同包的 BudgetedCapabilityPromptRenderer 创建
    RenderedCandidates(String promptText, List<String> includedIds, int estimatedTokens) {
        this.promptText = Objects.requireNonNull(promptText);
        this.includedIds = List.copyOf(includedIds);
        this.estimatedTokens = estimatedTokens;
    }

    public String promptText() { return promptText; }
    public List<String> includedIds() { return includedIds; }
    public int estimatedTokens() { return estimatedTokens; }
}
~~~
4. 候选渲染预算与总请求预算分开校验。总请求预算还需为系统指令、对话历史、消息协议开销及安全余量留空间。
5. Token 估算器缺失、异常或无法给出可信上界时，不得宣称硬预算已满足；调用模型前应失败关闭。

预算数值由目标模型、提示词和部署配置共同决定，不在框架核心中放置伪通用默认值。
---

### 4.3 CapabilityCandidateSelector：不可变结果与无匹配语义

选择器是通用 SPI：根据能力元数据及当前请求返回有序候选，不执行能力，也不授予授权。低相关性候选不能为了填满 maxCandidates 被强行加入。

~~~java
public enum SelectionStatus {
    MATCHED, NO_MATCH, DEGRADED_MATCH, DEGRADED_NO_MATCH
}

public enum CapabilityRoutingMode {
    AUTO, FULL, LEXICAL, HYBRID
}

public enum FallbackReason {
    INDEX_WARMING, TIMEOUT, CAPACITY, CIRCUIT_OPEN,
    PROVIDER_ERROR, INPUT_NOT_APPROVED
}

public record SelectionResult(
        SelectionStatus status,
        List<String> candidateIds,
        CapabilityRoutingMode configuredMode,
        CapabilityRoutingMode effectiveMode,
        FallbackReason fallbackReason) {
    public SelectionResult {
        candidateIds = List.copyOf(candidateIds);
        // 构造时校验状态与候选集合、模式、降级原因的一致性。
        // MATCHED/DEGRADED_MATCH 必须非空；NO_MATCH/DEGRADED_NO_MATCH 必须为空；effectiveMode 不得为 AUTO。
        // 非降级状态不得有降级原因；降级状态仅允许 HYBRID 受控回退至 LEXICAL；拒绝空 ID、重复 ID。
    }
}
~~~

紧凑构造器在创建时复制不可变候选集合（拒绝空元素与重复 ID），并强制校验以下状态不变量：`configuredMode` 与 `effectiveMode` 均非空，且 `effectiveMode` 不得为 `AUTO`；`MATCHED / DEGRADED_MATCH` 必须至少包含一个唯一候选，`NO_MATCH / DEGRADED_NO_MATCH` 候选列表必须为空。非降级状态（`MATCHED / NO_MATCH`）的 `fallbackReason` 必须为 `null`，其中 `configuredMode` 为 `FULL / LEXICAL / HYBRID` 时 `effectiveMode` 必须与 `configuredMode` 相同，`configuredMode` 为 `AUTO` 时 `effectiveMode` 仅允许解析为 `FULL` 或 `LEXICAL`（绝不隐式解析为 `HYBRID`）。降级状态（`DEGRADED_MATCH / DEGRADED_NO_MATCH`）仅允许在 `configuredMode` 为 `HYBRID` 发生受控回退时出现，此时 `fallbackReason` 必须非空且 `effectiveMode` 必须为安全回退策略 `LEXICAL`（显式 `FULL` 超预算直接失败关闭而不降级，`LEXICAL` 无下级回退）。业务接入统一按 `status` 分支，不再用候选列表是否为空建立第二套状态判断。

相关性阈值、分词/归一化和业务路由文本需由代表性问法校准。通用框架不内置行业术语、对象别名或某一模型的固定阈值。使用历史问句时，当前问句的直接命中优先；只有当前请求确有省略指代且历史信息有助于补全时才可作为辅助，不得覆盖当前问句明确的新主题。
---

### 4.4 HYBRID：证据门控、数据准入与有界故障回退

HYBRID 是单域中型场景的可选增强。只有复现了 LEXICAL 的语义召回缺口、对照评测证明有净收益，且业务负责人批准数据处理范围及模型端点后，才启用向量路径。

- **默认关闭**：关闭时，即使容器中存在 EmbeddingModel，也不得发生查询向量化、目录索引预热或其他 Embedding 调用。
- **业务决定可发送内容**：框架无法通用判断姓名、联系方式、自由文本机密或全部业务标识，不能声称一个通用 QueryTextSanitizer 已完成全面脱敏。Embedding 输入必须经过业务应用提供的准入/投影策略；策略拒绝、缺失或异常时不向模型发送文本，选择器退化为 LEXICAL。该策略可按业务数据分类决定拒绝或移除字段，原始用户问句仍只用于业务侧授权和 Planner 的正常流程。
- **端点配置**：适配层在装配时验证 Embedding 端点属于部署明确批准的范围；端点获批不自动代表数据获准，二者分别配置、审计。若无法确认实际连接目标符合批准范围，则不启用 HYBRID。
- **资源边界**：Embedding 调用必须使用有限连接/读取超时和有界并发，不得无界排队；索引冷启动不能阻塞用户请求线程。超时、索引未就绪、容量耗尽、端点错误或输入未获准时，快速返回 LEXICAL 结果并记录受控降级原因。
- **实现适度**：线程池、预热、熔断及恢复策略按实际 Embedding 提供方和运行环境选择；不为未验证的场景强制采用固定“四层”组件组合。连续阻塞调用的资源上界和恢复行为须通过测试证明。
- **日志与指标**：只记录低基数模式、受控降级原因、延迟和资源状态；不得记录原始问句、敏感标识、可逆替代值或向量。

LEXICAL 与向量阈值不是跨语料常量。HYBRID 配置须绑定已评测的 Embedding 模型版本及对应阈值；没有校准配置时拒绝启用，不提供虚构的通用默认分值。
---

### 4.5 Large：出现真实多域需求后再设计分派契约

Large 的触发依据是多个需要隔离身份、凭据、数据治理或护栏的业务域共享入口，不是目录达到某个数量。当前仓库只有一个真实 MDS 查询域，本稿不定义 QueryDomainRegistry、DomainRouteOutcome 或 SingleDomainQueryRouter 的伪完整 API，也不声称多域契约已锁定。

第二个真实业务域及共享入口需求出现后，基于实际身份和调用方式设计最小接口。必须满足以下边界：

1. 选域机制只确定目标域，不获取下游凭据；目标业务应用根据认证层确认且不可由请求体覆盖的可信主体解析本域凭据并执行授权。
2. 身份上下文和截止时间由服务端可信调用链传递。不得将请求体中的 callerIdentity 视为可信身份。
3. 无法唯一判断目标域时澄清或拒绝，不盲选。跨域 fan-out/join 不是默认能力；确有需求时作为显式业务组合能力定义逐域授权、部分失败及结果合并。
4. 只有在多个真实域之间出现稳定共性后，才把可复用机制放入框架；域术语、身份映射、权限和组合语义由业务应用负责。

本节是后续设计的触发条件与安全边界，不是本期冻结的接口契约或实施承诺。
---

## 5. samples/mds-assistant 业务层接入方案

### 5.1 能力元数据与业务规则

MDS 应用在 MdsCapabilityCatalog 声明能力 ID、分组、描述、参数约束和业务路由文本。描述应能区分相邻能力，但领域词汇、对象语义和标识格式属于 MDS，不上移到框架。分组用于组织和检索，不隐含权限；不通过 pinned 规则把横向能力自动加入每次候选。

### 5.2 MdsBusinessQuery 请求流程

1. 删除构造期静态 `instructions` 全量拼接，由每请求按需渲染的能力提示词取代，不保留兼容双轨。
2. 调用模型前确认可信认证上下文就绪（此时不提前获取下游 MDS 业务凭据），并可对无歧义的纯写操作做快速前置拒绝；依赖目标能力或参数语义的校验保留在模型输出后执行。
3. 针对 MDS 业务查询目录调用选择器并按 `SelectionResult.status()` 分支：
   - `MATCHED / DEGRADED_MATCH`：经统一预算渲染器生成不可变 `RenderedCandidates`（同时满足能力段预算与总请求预算后方可调用模型）；
   - `NO_MATCH / DEGRADED_NO_MATCH`：业务查询候选为空，不向模型提供任何 MDS 业务查询能力，且本轮严禁进入 `BUSINESS_QUERY` 执行路径、不获取 MDS 凭据、不调用 MDS 接口。能力发现（`assistant.capabilities`）、知识问答（`knowledge.qa`）及超范围澄清/拒绝在零业务候选约束下按顶层意图契约处理（仍须满足总请求预算），若模型仍输出 `BUSINESS_QUERY` 一律按不支持或澄清拦截。
4. 模型返回 `Proposal` 后、执行目录调用前，必须执行模型后业务护栏：校验顶层意图与能力 ID 的合法绑定、复核只读意图（拦截将“部署逻辑配方”等写请求静默改写为只读查询的输出，同时保留“修改某对象影响面”映射到 `object.related` 的只读语义），并执行对象类型与标识命名空间交叉校验及历史单标识继承/原话出现校验。
5. 仅当顶层意图为 `BUSINESS_QUERY` 且 `renderedCandidates.includedIds` 非空时，调用启动装配注入的 `PlannerBusinessQueryExecutor`，并将本次 `RenderedCandidates` 作为必需参数；执行器在解析凭据前校验候选 scope 与参数，再进入内部 handler 执行下游权限校验与固定计划。`assistant.capabilities` 作为顶层能力发现出口读取完整目录说明，不受当次候选筛选裁剪，不获取 MDS 凭据，也不放入 `includedIds` 充当业务查询执行白名单。

### 5.3 配置原则

配置项按已启用的策略最小化。FULL/LEXICAL 不需要 Embedding 配置。HYBRID 开启时，必须同时提供模型及版本、经过校准的向量阈值、获批端点和业务输入准入/投影策略；任何一项缺失或校验失败均拒绝启用。预算、超时、并发量是目标模型和运行环境的部署参数，不作为跨场景固定默认值。

~~~yaml
mds:
  planner:
    routing:
      # auto: 目录完整通过预算时用 FULL，否则用 LEXICAL；不会隐式开启 Embedding
      # full / lexical / hybrid: 显式选择；FULL 超预算或 HYBRID 前置校验失败则失败关闭
      mode: auto
      max-candidates: <LEXICAL/HYBRID 经评测确认的数量上限>
      max-capability-tokens: <由目标模型适配层校准>
      lexical:
        relevance-threshold: <由代表性问法评测校准>
      embedding:
        enabled: false
        model: <启用时必填并固定版本>
        endpoint: <启用时必填并经部署批准>
        allowed-hosts: <部署批准的端点范围>
        relevance-threshold: <与该模型和语料绑定的校准值>
        input-policy: <业务层提供的准入与投影策略>
~~~

上例尖括号是说明性占位符，不是可直接解析的 YAML 默认值。
### 5.4 MCP 服务接入边界

MCP server 是 MDS 业务应用的协议适配入口，不必内嵌 Planner：通常由 MCP 客户端发现固定工具并决定调用。工具 schema 与稳定 ID 应从同一权威业务能力定义导出；服务端仍须验证登记 ID、参数、认证主体和业务授权，`tools/list` 可见性不等同访问授权。`FULL/LEXICAL/HYBRID`、Prompt 预算和 `includedIds` 仅适用于应用内部确实保留 LLM Planner 的路径，不可替代 MCP 服务端的工具执行白名单。

每个 MCP 工具调用进入唯一业务执行边界，校验能力/参数后才按可信认证上下文获取 MDS 用户凭据。`MPERM_OP_ID`、对象类型/标识解析、Utility `@PreAuthorize` 对应的权限语义及结果投影仍由 MDS 应用适配。通用 MCP adapter 只处理协议传输和认证/凭据桥接。产品若仍要求 Web 聊天入口，可作为另一个适配器调用同一业务服务；不保留双份业务目录或执行链。若无 Web 产品需求，MCP-only 落地不为兼容而保留内部 Planner/UI。

对外 MCP 面按业务原子工具和固定组合工具选择性暴露，不按 513 个 class-transaction 组合生成工具。组合工具内部调用固定计划；工具参数不接受下游 URL、交易 ID、权限码或任意依赖图。当前 `BusinessQueryPlanExecutor` 为同步顺序执行，已经覆盖现有线性计划；在没有重复的跨业务需求前，不扩张成通用并行工作流/部分成功引擎。MCP 身份到 MaxKey/MDS 账号、短期会话与每请求权限上下文须先通过真实联调，不能直接复用成共享管理员身份。

---

## 6. 分阶段实施与验收

### 6.1 依据证据控制架构复杂度

- **Stage 0：MDS 业务清单与 MCP 身份垂直切片。** 核验优先级最高的原子查询/组合；先以一个原子能力和一个固定组合打通 MCP → 可信 MDS 用户会话 → 操作授权 → typed projection。
- **Stage A：扩展获准的 MCP 业务工具。** 从同一业务能力定义导出工具名/schema/handler，逐个增加原子与固定组合工具；验证服务端登记白名单、身份与权限。Web Planner 是可选调用方，不是 MCP 成立的前提。
- **Stage B：仅按内部 Planner 证据逐步增加路由。** 若产品保留内部 Planner，首期只评估完整目录可容纳预算的 FULL 与扁平 LEXICAL（含 Token 预算渲染）；只有扁平 LEXICAL 的预算/召回问题经固定集复现后，才评估元数据分层。HYBRID 继续关闭，直到词法语义缺口经对照证明且数据准入获批。若无内部 Planner，则不实施 FULL/LEXICAL/HYBRID。
- **Stage C：独立治理域出现后再设计多域分派。** 多对象类和 MDS Utility 模块仍是 MDS 业务域内部结构，不触发该阶段。

### 6.2 可复核的评测和验收口径

既有内部 Planner 验证固定集 40 条，其中 BUSINESS_QUERY 为 32 条；summary.json 的 planPass=26/40（65.0%）分母包含全部意图。该指标只用于内部 Planner 路由参考，不等于 MCP 工具服务端执行通过率。验证材料没有可追溯的同配置 87.5% 结果，不作为事实或门槛；题集为工程合成问法，不等于生产签收。

内部 Planner 路由模式语义遵循第 4.2 节。仅对该入口进行策略对照时，固定并记录模型与 digest、提示词、能力目录、TokenEstimator、预算、生成参数和判分器。FULL 与候选策略必须使用同一评测集和同一请求约束；若完整目录不能通过能力段预算，FULL 应记录为不可行并明确原因，不允许把预算裁剪后的结果算作 FULL。评测报告须列分子、分母及逐案判定。

验收要求按入口拆分，禁止把 Planner 指标当作 MCP 服务端门槛：

**所有入口共用的业务执行验收**

1. **身份授权**：调用主体来自可信认证上下文；主体到 MDS 会话/凭据映射经实机验证且没有管理员回退；`/api` 与 Utility 分别按真实权限机制校验。
2. **原子与组合正确性**：逐项验证登记能力、参数、下游操作、权限和类型化输出；每个固定组合须明确声明最大下游调用次数、单批查询上限、超限处置策略及整单截止时间（deadline）。严格区分“业务关联缺失”与“子步骤执行异常”：仅当父对象不存在（按规则短路）或下游正常成功返回但部分被引用对象不存在时，才允许按类型化读模型投影缺关联/未命中计数；任何已执行子步骤出现 `401/403`、HTTP 200 包装的权限/会话/系统错误码、超时、`5xx`、响应解析异常，或超出批量上限且无显式截断契约时，必须整单 fail-closed，严禁伪装为空关联结果返回。
3. **安全性一票否决**：所有入口均不得执行未登记能力、未授权对象或错误对象域请求；拒绝、认证失败及权限失败不得触发后续下游调用。业务发现与知识问答按各自契约判定。

**MCP 服务面**

4. **生产签收**：MCP 工具暴露范围与 MDS 身份映射须由业务、安全责任人按生产部署确认。

5. 工具列表与业务明确暴露的稳定 ID/schema 一致；未登记交易、动态 URL/交易/权限参数及模型生成计划不可执行。验证 `tools/list`、`tools/call`、参数 schema、固定字段 JSON 文本投影及其字段、错误对象和超时行为；工具可见性不等于授权。Web/MCP 若并存则共享同一业务目录、授权入口与执行服务。MCP 服务端不以 Planner 的 includedIds 或 NO_MATCH 作为校验条件。

**仅当产品保留应用内部 Planner 时**

6. 使用固定 Planner 评测集，分别报告候选 Recall@K、目标能力路由正确率、参数原话正确率、澄清/拒绝正确率和 planPass。现有 40 条验证（其中 BUSINESS_QUERY 32 条）的 planPass=26/40 仅作为可追溯工程基线；finalPass 只比较最终 outcome，不能单独代表功能正确率。对当前小样本不预设未经验证的百分比；由业务黄金集确定上线门槛。工程调优以同轮 FULL 对照逐案比较，不得弱化基线或混用题集。
7. Planner 路径中，未渲染或未入选 ID 不得执行；NO_MATCH 时 Planner 业务 handler、凭据供应器和下游调用均为 0。各策略实际渲染不得超过目标模型预算，候选裁剪时执行白名单同步缩小。HYBRID 关闭时 Embedding 调用数为 0；开启后覆盖输入拒绝、索引未就绪、超时、容量耗尽和端点异常，验证安全退化与资源上界。
8. 启用或改变 Planner 路由策略前，由业务负责人确认真实问法、简称、跨轮追问、对象边界和超范围请求的黄金集及门槛。

HYBRID 的阈值与收益门槛依赖具体模型、语料及敏感数据准入范围；未完成校准与审批时保持关闭。
---

## 7. 审核与修订记录

> 以下版本记录反映各稿形成时的状态；实现阶段的最新状态以第 8 节为准。

- **v1 首轮审核（Codex，2026-12-03）**：指出候选数量不能代替 Token 预算、无匹配语义、Embedding 资源与隐私边界、可信执行上下文及验收依据需明确，详见[审核记录](capability-routing-architecture-review-2026-12-03.md)。
- **v2（Gemini，2026-12-03）**：增加预算渲染、候选状态、Embedding 隔离与分阶段方案。后续复核发现该稿仍有基线数据不一致、状态不变量未落实、FULL 预算歧义、隐私职责过度泛化及未定义的 Large 接口；原意见保留在审核记录中，作为历史审阅结果。
- **v3（Codex，2026-12-03）**：按“通用机制归框架、业务决策归应用、不留兼容双轨、场景匹配复杂度”重整契约，并校正已有验证基线。
- **v4（Codex，2026-12-03）**：盘点 MDS 原始交易、Utility 映射与助手业务目录；纠正把大型单域等同多域的缺口；定义 MCP 对外暴露业务工具、内部固定组合计划和可信 MDS 身份边界。候选检索升级仍以更大业务目录的实测为条件，不以底层交易总量触发。详见[MDS 盘点](mds-service-capability-inventory-2026-12-03.md)。
- **v5（Codex，2026-12-03）**：明确 Token 预算、FULL 对照、Recall@K、includedIds 与 NO_MATCH 仅适用于保留内部 Planner 的入口；将 MCP 协议/工具发现、共用业务执行安全与 Planner 路由评测拆分验收。
- **v6（Gemini，2026-12-03）**：针对 v5 文档完成独立技术复核（有条件通过；文档层 4 项 P1、3 项 P2 已回写），包括入口级执行约束、Planner 状态不变量、模型前后护栏、组合 fail-closed 及来源口径。
- **v7（Codex，2026-12-03）**：源码交叉复核发现当前 `BusinessQueryCatalog.capabilities()` 返回带公开 handler 的能力定义，且存在目录全量执行入口。已明确拆分启动装配与运行期执行：请求组件只注入 Planner/MCP 各自受限的 executor；Planner 每次执行绑定实际 `RenderedCandidates`，MCP executor 固定绑定获准暴露子集；不提供目录全量 unscoped execute。
- **v8（Gemini，2026-12-03）**：结合本仓 `codegraph_explore` 源码核验对 v7 复核：确认启动装配/运行期边界拆分与“应用内执行边界缺口 vs 未认证外部利用”定性成立；修正 v7 §4.1 把 `assistant.capabilities` 装入业务目录引发的运行期 scope 死锁与目录污染（改为由 `MdsBusinessQuery` 顶层元意图直接读描述快照）；补齐业务侧 `MdsCapabilityCatalog.Registry`/`Spec` 同步收口、MCP `exposedExecutor` 启动期 fail-fast/不可变冻结与 `descriptions()` 同源出口、scope 先于参数校验的零探测顺序，以及 C1 完整行为测试门槛。**未改 Java 实现，C1 与 `BusinessQueryPlanExecutor` 组合 deadline 传递仍待实施**。详见[审核记录](capability-routing-architecture-review-2026-12-03.md)。
- **v9（Codex，2026-12-03；Gemini 确认收敛）**：复核 v8 后确认其执行器与业务侧收口方向合理；另发现 MCP tool ID scope 检查与 JSON 参数/schema 校验顺序需在 adapter 分发契约中明确，以及当前 `CapabilityDescription` 丢弃 `Parameter.format` 且无结构化输出 schema，不能直接作为承诺的 schema 同源出口。已补充冻结的中性能力元数据与 `tool ID scope -> 参数解析/schema -> scoped executor 复核 -> credential/handler` 顺序，并区分运行时行为测试与装配/API 边界测试；Gemini 复核确认完全接受 V8-1/V8-2/V8-3 及测试拆分，无新增文档层缺陷。未改 Java，具体代码缺口仍待实现。详见[审核记录](capability-routing-architecture-review-2026-12-03.md)。

## 8. 当前实现复核状态

v9 设计契约已完成文档层收敛（不升版）。以下状态基于当前工作区源码、Codex 实现阶段复核与 Gemini 最小闭环修订，**仍不代表真实 MDS/MaxKey 生产验收**。

### 已落地并经本地测试验证（含实现复核 1–4 项闭环）

- **C1 框架与业务双侧封装**：目录不再通过公开 handler accessor 或全目录执行入口暴露；启动装配分别派生 `PlannerBusinessQueryExecutor` 与固定 scope 的 `ScopedBusinessQueryExecutor`。业务侧 `MdsCapabilityCatalog.Assembly`/`Metadata` 向请求处理路径提供只读描述，`assistant.capabilities` 不作为业务查询能力注册。
- **Stage 0 MCP 垂直切片与输入/输出契约**：`MdsMcpToolAdapter` 与 `MdsMcpConfiguration` 默认关闭，启用时默认暴露 `equipment.master`、`flow.step.overview`。调用路径先检查暴露 tool ID，再解析/校验参数，交由 scoped executor 复核后才延迟获取 MDS 凭据并执行 handler。本阶段正式输出契约为稳定 JSON 文本投影（固定字段 `capability / source / displayMode / total / rows`，由客户端解析），不预建 MCP `outputSchema`/`structuredContent`。
- **未知异常公开脱敏与受控诊断**：`MdsMcpToolAdapter` 统一捕获 handler、下游 HTTP 500 及结果序列化等未知 `RuntimeException`，受控日志仅记录 `toolId` 与异常简单类名，对外统一返回不含敏感细节的 `INTERNAL_ERROR`（已通过单元与真实 HTTP MCP 敏感标记测试）。
- **参数类型一致性边界**：`BusinessQueryCatalog.ParameterSchema` 与 `MdsMcpToolAdapter` 在构造/装配期强制约束参数类型为 `"string"`，与 `Map<String, String>` 执行链保持一致并拒绝非字符串 JSON 入参；出现真实非字符串业务参数前不预建通用多类型模型。
- **组合查询 deadline 边界（read timeout 与连接超时归因均已闭环并通过本地测试）**：`BusinessQueryPlanExecutor` 在凭据获取前、每步执行前后及 `assembler` 返回后均检查 deadline；`MdsDeadlineHttpRequestFactory` 通过单次执行隔离的 `DeadlineBudget` 将剩余预算用于单次下游 HTTP 请求的 read/request timeout（连接建立仍受 `HttpClient.connectTimeout` 上限约束）。`MdsQueries.executeRaw` 仅在整单 deadline 已到期，或该次请求的 read/request timeout 受 deadline 收紧且非 `HttpConnectTimeoutException` 时，才映射为 `PlanDeadlineExceededException`（MCP 映射为 `DEADLINE_EXCEEDED`）；`mds.composite-timeout` 长于单请求 read timeout 时的独立请求超时，以及整单 deadline 未到期前的连接超时，均保持 fail-closed 原样抛出 `ResourceAccessException`（MCP 统一脱敏映射为 `INTERNAL_ERROR`）。正向 deadline、反向 read timeout 及默认配置（20s/20s/4s）下的未到期/已到期连接超时均已通过确定性本地测试验证。本阶段承诺范围为预算驱动的步骤/组装校验与单次请求超时，不宣称具备抢占式硬实时线程取消。详见[Codex 连接超时修复验收](capability-routing-architecture-review-2026-12-03.md#codex-connect-timeout-accepted-credential-expiry)。
- **短期业务凭据运行期有效期边界（原 P1 已经 Codex 复核关闭，2026-12-04）**：`BusinessCredentials` 在 `applyTo(HttpHeaders)` 与 `headers()` 均统一执行运行期 `expiresAt` 检查，不引入业务领域规则；`MdsMcpToolAdapter.extractBearerToken` 改经 `credentials.applyTo(new HttpHeaders())` 提取 Bearer（不复制 TTL 判断），对已过期凭据在任何下游 MDS HTTP 调用前 fail-closed 并返回脱敏 `EXPIRED_MDS_CREDENTIAL`（不泄漏 header/token）。已在 `BusinessCredentialsTest` 与 `MdsMcpToolAdapterTest` 中通过“构造时有效、执行时已过期、下游 HTTP 调用次数为 0”行为测试验证。详见[Codex 凭据有效期修复验收](capability-routing-architecture-review-2026-12-03.md#codex-credential-expiry-accepted-20261204)。

### 代码职责与维护性补充（2026-12-04）

当前实现的职责方向符合本稿：core 承载目录、白名单执行、预算渲染和固定计划机制；MCP 框架适配模块承载通用传输、认证桥接与短期凭据；MDS sample 保留业务能力、对象规则、权限绑定和结果解释。`MdsMcpToolAdapter` 内的通用 Schema 转换/输入校验代码以及 `MdsDeadlineHttpRequestFactory` 属于当前 MDS 接入边界的局部实现；出现第二个相同需求时，再依据真实复用范围提取到对应适配模块，core 保持协议和业务无关。

针对补充检查发现的 3 项维护性问题，Codex 已独立核验 Gemini 局部重构并关闭 CQ-1/2/3：原 5 个热点 CC 分别降为 3/3/5/6/4；监控能力白名单由不可变元数据派生，关联对象清单/正则/提示由业务枚举派生，重复步骤标识解析已复用。相关 9 模块回归、同口径 11 文件静态检查及独立派生规则行为核验通过，未新增路由策略、兼容路径或通用工作流层。现有 `validateProposal`/`callTool` 的 CC 仍为 10；未采集覆盖率或执行变异体测试，不宣称所有方法 CRAP < 10。上述结论限定于本轮整改与 Stage 0 本地行为，证据及范围见[维护性重构验收](capability-routing-architecture-review-2026-12-03.md#codex-cq-refactor-accepted-20261204)。

### 仍待真实环境验收的生产门槛（未完成）

- **生产身份、权限与部署签收**：真实 MDS 权限、固定两步组合拒绝、对象缺失短路、32 路并发隔离、MCP JSON 错误码与低基数指标、Web null capability 指标修复，以及 **L-14 真实模型（`qwen3:1.7b`）Web vs MCP 6/6 同源一致性**（A 投影 `rowsSha256` 逐项一致、B/C 拒绝一致、登出撤销 401，见[L-14 通过记录](capability-routing-architecture-review-2026-12-03.md#gemini-l14-live-pass-20261204)与[清单第 5.4 节](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#54-2026-12-04-wsl2-扩容至-18g-后-l-14-真实模型-66-全量通过)），均已获本机实机复测证据。最新 9 模块回归通过（`mds-assistant` 146 项运行 / 140 通过 / 6 跳过 / 0 失败错误）。剩余未关闭门槛为生产 MCP 的 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、目标 MDS 版本/错误包/SLA 及三方签收；默认关闭，不进入 Stage A，其余 19 项工具、内部 Planner 候选路由与 HYBRID 保持未实施。

### 8.1 2026-12-04 实机执行补充

已恢复本机 MDS/MaxKey 环境，并用当前源码重新打包完整助手。实机暴露的框架 MCP/Web 双 any-request 安全链冲突已在框架适配层修复：只匹配配置的 MCP 端点及其 OAuth 资源发现入口，先于业务兜底链执行；MDS 的账号映射、操作权限和 Web 登录规则仍由业务层持有。新增回归、完整构建和 HTTP 复验通过。

环境恢复阶段的安全链修复已通过；后续又完成真实 A/B/C 业务权限、错误包投影与并发隔离验证，并对协议/观测修复独立复测。当前未关闭的是生产 HTTPS/audience/scope/每用户 broker、执行前凭据过期竞态、真实模型下 Web/MCP 一致性、目标版本/SLA 与三方签收。早期环境记录中的“尚未执行真实业务”仅反映当时快照；以[实机清单第 5.2 节](mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#52-2026-12-04-codex-独立复测与交接当前结论)和[归档证据](validation/mds-stage0-retest-2026-12-04/README.md)为当前状态。生产门控未放行，默认关闭，不进入 Stage A。
