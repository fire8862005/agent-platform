# MDS MCP Stage 0 开发实机联调清单（2026-12-04）

> **用途（2026-12-06 调整）**：本清单只跟踪 Stage 0 开发联调，现行职责与协议以[MDS 结构化提案设计](capability-routing-architecture-design-2026-12-03.md)为准，状态见 [TODO](todo.md#stage-0-mcp-目标环境验收)。不再包含生产部署与签收任务；历史记录留在第 5 节，不作为当前推进要求。MCP 默认关闭，按实际业务需求验证和启用。

## 当前基线与执行顺序

当前业务目录为 38 项（含新增单项、固定组合、Route 有界操作历史、CN 绑定对象影响面、Fab 与跨域主数据整批），Stage 0 仍只暴露下列两项定向工具，全局查询关闭。新增 Web 能力不自动进入 MCP；现行目录的[离线回归与 fixture](validation/mds-master-data-batch-2026-12-06/README.md)和[第一批历史模型、权限证据](validation/mds-route-recipe-2026-12-06/README.md)分别留存，不代表本清单已重新完成实机联调。MCP 客户端直接提供工具参数，执行工具专属 Schema/领域校验；Web 内部 Planner 才输出六字段提案。不得为统一入口给 MCP 添加自然语言解析或旧协议适配。

1. 按开发使用需求核对可信 issuer、audience、scope 和每用户短期凭据；验证 L-04/L-05 过期竞态及凭据/下游调用计数，拒绝共享管理员回退。
2. 用当前构建重验 L-01～L-13：冻结暴露范围，缺对象、未知参数、类型/领域格式非法时在凭据与下游调用前拒绝；核验权限与数据 ACL、组合 fail-closed、超时和脱敏。下表本机通过项均保留为 2026-12-04 的历史证据，不能据此跳过受本次共享执行边界变化影响的复验。
3. 若保留 Web，按 L-14 前置条件给主体 A/B/C 在 Web 显式授予 `equipment.master` 与 `flow.step.overview`，用当前六字段 Planner 和有效会话对照跨入口执行、下游 MDS 数据 ACL 与投影一致性。Stage 0 MCP 不读取 Web 的 `mds.query-capabilities`，未获 Web 能力授权时的凭据前拒绝及入口差异属于设计预期。L-14 不替代 32 项基础样本加业务样本的真实模型语义评测；验证当前构建时分别留存跨入口执行/ACL 报告与模型语义报告，旧协议 L-14 结果不能关闭当前验收。
4. 按第 4 节核对新增工具的真实 API、字段、权限和预算，再逐项扩量。

MCP 是按需开发项，不阻塞 Web 定向业务功能。第 5 节保留当时执行记录和审核结论；其中生产门控、签收及旧路由推进安排均属于历史，本节和 TODO 才是现行计划。

## 1. Stage 0 冻结暴露范围与目标下游对照

| MCP Tool ID | 类型 | 下游 MDS 路径 | 权限机制 | 预期投影字段 |
| --- | --- | --- | --- | --- |
| `equipment.master` | 单项原子查询 | `POST /api/EQ01/SvcGetObjectInfo` | 请求头 `Authorization: Bearer <userToken>` + `MPERM_OP_ID: Equipment_Search` | `capability / source / displayMode / total / rows`（JSON 文本投影） |
| `flow.step.overview` | 固定两步组合 | 1) `POST /utility/flow/searchFlowDetail`<br>2) `POST /utility/flow/step/searchStepList` | 请求头 `Authorization: Bearer <userToken>` + MDS Utility 侧真实鉴权（`@PreAuthorize` / 网关策略） | `capability / source / displayMode / total / rows`（JSON 文本投影） |

## 2. 联调前置配置检查（严禁共享管理员回退）

- [x] **默认关闭核验**：未显式开启配置时启动 `mds-assistant`，确认 `MdsMcpConfiguration` 不装配，MCP 端点不对外暴露任何业务工具。
- [x] **显式最小暴露（本机已复测，当前构建变化后复验）**：联调环境仅开启 Stage 0 白名单：
  - `mds.mcp.enabled=true`
  - `spring.ai.mcp.server.enabled=true`
  - `mds.mcp.exposed-capabilities=equipment.master,flow.step.overview`
- [ ] **独立凭据桥接核验**：确认 MCP 请求认证主体来自可信 OIDC/MaxKey 上下文，按当前调用用户解析短期 `BusinessCredentials`（含有效 `expiresAt`）；禁止任何共享服务账号、静态 token 或管理员回退。
- [x] **测试账号准备（本机已有 A/B/C 与真实测试对象，目标环境需另行确认）**：准备 3 类真实测试主体与目标 MDS 测试数据：
  - **主体 A（完整只读权限）**：具备 `Equipment_Search` 及流程/步骤 Utility 只读权限。
  - **主体 B（部分受限权限）**：仅具备 `flow.step.overview` 第 1 步权限、无第 2 步步骤查询权限（或无 `Equipment_Search` 权限）。
  - **主体 C（无 MDS 权限 / 未登录 / 过期会话）**：用于验证认证与凭据过期 fail-closed。

## 3. 实机联调逐项验证清单

### 3.1 协议发现与零探测执行边界

| 编号 | 验证场景 | 操作方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-01 | `tools/list` 固定子集 | 已认证主体 A 调用 MCP `tools/list` | 仅返回 `equipment.master` 与 `flow.step.overview` 2 项；`inputSchema` 均为 `type=object`、`additionalProperties=false`、参数 `type=string` | 本机复测通过（2 项白名单与 Schema；LOCAL，见 5.2） |
| L-02 | 未暴露/未注册工具零探测拒绝 | 主体 A 分别调用已注册但未暴露的 `flow.detail`，以及已移除/未注册的 `equipment.list` 或任意底层路径 | MCP SDK 协议层返回 JSON-RPC `-32602`（`Unknown tool`），进程内 adapter/executor 独立返回 `UNSUPPORTED_TOOL`；凭据桥接调用数 = 0，下游 MDS 请求数 = 0 | 旧本机零探测拒绝复测通过（见 5.2）；当前构建的已注册未暴露/已移除未注册两类对照及每用户凭据 broker 零调用待复验 |
| L-03 | 非法参数零凭据拒绝 | 主体 A 调用 `equipment.master`，传入缺失 `ident`、非字符串值、越长值或多余字段；另对已暴露能力构造通过基础参数 Schema、但违反该能力装配领域约束的 `ident` | Schema 非法由 MCP SDK 前置拦截并返回 `isError=true`（进程内 adapter 独立返回 `INVALID_ARGUMENTS`）；领域格式非法由共享 `BusinessQueryCatalog.validateDomain` 在凭据与下游调用前拒绝，adapter 返回 `isError=true`、`code=INVALID_ARGUMENTS`。两类用例均要求凭据桥接调用数 = 0、下游 MDS 请求数 = 0 | 旧本机 5 类非法参数复测通过（见 5.2）；当前构建的领域格式非法用例及凭据/下游零调用计数待复验 |

### 3.2 每用户身份、短期凭据与授权隔离

| 编号 | 验证场景 | 操作方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-04 | 未认证/非法令牌拒绝 | 匿名请求或篡改后的 MCP Bearer 访问 MCP 端点 | 在传输认证层直接拒绝（HTTP 401）；不进入工具分发，下游 MDS 请求数 = 0 | 部分完成（本机匿名/非法令牌 401、下游 0 已复测；每用户身份链待验） |
| L-05 | 短期业务凭据运行期过期 | 使用构造时有效、执行时已过 `expiresAt` 的委托凭据调用 `equipment.master` | 返回 `isError=true` 且 JSON 文本含 `code=EXPIRED_MDS_CREDENTIAL`；错误消息不含 token/header；下游 MDS 请求数 = 0 | 部分完成（LOCAL 传输前过期 401、下游 0 已复测；执行前过期竞态及 JSON 码仍待每用户凭据 broker 实测） |
| L-06 | `/api` `MPERM_OP_ID` 权限实机校验 | 主体 A（有 `Equipment_Search`）与主体 B/C（无 `Equipment_Search`）分别调用 `equipment.master` | 主体 A 返回目标设备主数据；无权限主体返回 `isError=true` 且 JSON 文本含 `code=ACCESS_DENIED`，不回退共享账号 | 本机复测通过（A 成功、B/C JSON `ACCESS_DENIED`，真实 `Equipment_Search`；见 5.2） |
| L-07 | Utility 权限与组合第 2 步 403 fail-closed | 主体 B（仅第 1 步有权限、第 2 步无权限）调用 `flow.step.overview` | 整单 fail-closed 返回 `isError=true` 且 JSON 文本含 `code=ACCESS_DENIED`，不得伪装为空步骤列表或部分结果 | 本机复测通过（B 第 2 步拒绝、JSON `ACCESS_DENIED`，无部分结果；见 5.2） |
| L-08 | 并发多用户会话隔离 | 主体 A 与主体 B 并发交替调用 `equipment.master` / `flow.step.overview` | 各自仅使用本人 MDS 凭据与权限结果，无跨用户凭据串话或结果泄漏 | 本机复测通过（32 路、48 次下游请求；A 16 成功/B 16 拒绝，无串话；见 5.2） |

### 3.3 业务正确性、真实错误包与超时归因

| 编号 | 验证场景 | 操作方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-09 | 原子查询正常与对象不存在 | 主体 A 用存在设备 ID 与不存在设备 ID 调用 `equipment.master` | 存在时返回 `total=1` 及完整投影字段；不存在时确认目标 MDS 真实错误包与 `MdsQueries.isExactNotFoundMessage` 一致（返回空结果而非误判系统异常） | 本机复测通过（存在 total=1、不存在 total=0；首轮真实 HTTP 200 `code=400` 证据保留） |
| L-10 | 组合查询正常与父对象缺失短路 | 主体 A 用存在流程标识与不存在流程标识调用 `flow.step.overview` | 存在时返回步骤总览；父流程不存在时在第 1 步短路返回 `total=0`，第 2 步下游调用数 = 0 | 本机复测通过（正常 2 次下游请求；缺父对象 total=0、仅 1 次请求；见 5.2） |
| L-11 | HTTP 200 业务错误包与下游 5xx 脱敏 | 触发目标 MDS 返回 HTTP 200 非 0 `code`（含 `401/403` 权限码与系统错误码）或下游 5xx | `code=401/403` 映射 `ACCESS_DENIED`；其他非 0 `code` 与 5xx 映射为脱敏 `INTERNAL_ERROR`，公开响应为 `{"code","message"}` 且不含 Bearer token、`MPERM_OP_ID` 或原始响应正文 | 本机隔离注入复测通过（200 内 401/403→`ACCESS_DENIED`，500/HTTP 503→`INTERNAL_ERROR` 且脱敏；真实错误包待复验） |
| L-12 | 组合 deadline 与单请求超时归因 | 核对目标环境 `connectTimeout`、`readTimeout`、`mds.composite-timeout` 与网络基线 | 整单 deadline 耗尽返回 `DEADLINE_EXCEEDED`；未到期连接超时或独立单请求超时返回脱敏 `INTERNAL_ERROR` | 部分完成（20s 原子读超时→`INTERNAL_ERROR`、组合→`DEADLINE_EXCEEDED` 已复测；连接超时与网络边界待验） |

### 3.4 观测、日志与安全审计

| 编号 | 验证场景 | 检查方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-13 | 脱敏日志与低基数指标 | 检查应用日志与 Prometheus 指标 | 日志不含 Bearer token、原始 MDS 错误体或凭据 header；Web 与 MCP 均记录 `mds.assistant.queries` 等低基数指标，错误路径无指标 NPE | 本机修复复测通过（MCP 成功/拒绝/失败指标，Web unknown/failed 无 NPE，9 份结果/日志已知密钥匹配 0；当前构建脱敏复验待办） |
| L-14 | 跨入口执行与下游 ACL/投影一致性（如保留 Web） | 前置：主体 A/B/C 均已认证、会话有效，并在 Web 的 `mds.query-capabilities` 显式授予 `equipment.master` / `flow.step.overview`；再按各自下游 MDS 权限分别经 Web/MCP 查询同一设备与流程 | 两入口复用同一 `MdsCapabilityCatalog.Assembly` / `MdsQueries`，在 Web 能力准入已满足时对照下游数据 ACL、投影和过滤口径。Stage 0 MCP 不读取 Web 的账号能力配置；未授予 Web 能力时，Web 凭据前拒绝而 MCP 按其独立准入与下游权限执行，属于设计预期。匿名/过期会话按 L-04/L-05 另测。L-14 只证明跨入口执行及下游 ACL 同源一致，不替代 32+ 项真实模型语义评测；复验时分别留存两份报告 | 旧协议本机实机通过（6/6，见 5.4）；2026-12-05 六字段协议与账号能力授权已替换，当前构建需重新对照 |

## 4. 开发扩量条件

- 每项新增工具先确认真实 API、参数 Schema、对象范围、投影字段与空值语义。
- 使用当前身份的下游权限，逐项验证未授权、过期、错误和超时，不扩大账号权限以迎合测试。
- 固定组合明确依赖、调用/时间/结果预算；新增能力补边界回归与实机验证，保留 Web 时另补模型样本。

## 5. 2026-12-04 本机实机执行结果

> 以下开头为环境恢复时的历史快照；第 5.1 节补充业务实测，第 5.2 节为当前协议/观测复测结论。历史“尚未完成”描述不覆盖后续已取得证据；生产门控始终未放行。

**门控结论：未放行，不进入 Stage A。** 已恢复本机 MDS/MaxKey 并用当前源码启动助手，实机检查发现并修复完整应用中 MCP/Web 双 any-request 安全链冲突；完整回归和 HTTP 复验通过。可信 MaxKey → 每用户短期 MDS 凭据、A/B/C 权限矩阵及真实业务错误包尚未完成。全部 14 项均未整体签收，不将 LOCAL 空委托认证拒绝或单测通过计为生产验收。逐项证据、源码指纹和复验命令见[本轮实机记录](validation/mds-stage0-environment-2026-12-04/README.md)及[summary.json](validation/mds-stage0-environment-2026-12-04/summary.json)。

联调还必须明确配置 `spring.ai.mcp.server.protocol=STATELESS`，并显式选择 `agent.platform.mcp.adapter.mode`、`resource` 及对应模式的身份/委托配置。生产模式需要 HTTPS issuer、audience、凭据 broker URI/服务身份；不能仅开启第 2 节两个开关就认定完成真实身份链。LOCAL 空委托文件仅用于匿名/非法令牌边界检查，不提供业务凭据、不替代真实用户授权。

本轮保留 `127.0.0.1:8082` MDS、`8095/9095` 默认关闭助手、`8096` MaxKey 及所需既有依赖；`8097/9097` 显式开启探针实例完成检查后停止。恢复的 MaxKey 是本机 HTTP issuer，客户端 scope 只有 `openid,profile`，尚不具备获准的生产 MCP 调用授权配置；需补齐受信任的每用户桥接、真实测试主体/对象及请求计数，再从本表逐项继续。三方签收仍为空。

### 5.1 2026-12-04 第二轮真实业务与 MaxKey/MDS 实机验证及协议/观测修复

**门控结论：Stage A 仍未放行。** Codex 已自行准备 A/B/C 三类测试账号、权限与真实业务样本，在真实 MDS（JDK 8）与 MaxKey 上完成首轮完整业务行为实测，脱敏产物保存在 `samples/mds-assistant/target/stage0-fixtures-20261204/mcp-live-results.json` 与 `web-live-results.json`：

- **已实机通过**：A/B/C 真实 MaxKey 登录→Web→每用户 MDS 短期会话签发及登出后原 token 返回 `401`；A 查询设备成功、B/C `403` 且携带 `MPERM_OP_ID=Equipment_Search`；A 固定两步组合成功、B 第 1 步成功第 2 步 `403` 整单拒绝无部分结果；设备不存在真实返回 HTTP 200 `code=400` 投影为空结果、父流程不存在仅调用第 1 步；32 路 A/B 并发（48 次下游请求）零串话；匿名/非法令牌/LOCAL 过期委托均返回 `401` 零下游调用；隔离注入错误与 503 均脱敏，20s 时原子请求与组合 deadline 提示有区分。
- **本轮代码已修复（已通过本地 9 模块 119 项回归，待实机复测）**：
  1. `MdsMcpToolAdapter.toToolCallback` 捕获 `ToolExecutionException` 并以稳定 JSON 错误投影 `{"code":"<ERROR_CODE>","message":"<脱敏文案>"}` 交付协议文本（`isError=true`），补齐 `ACCESS_DENIED`/`DEADLINE_EXCEEDED`/`EXPIRED_MDS_CREDENTIAL`/`INTERNAL_ERROR` 等稳定错误码；
  2. `MdsMcpToolAdapter` 接入 `MdsQueryMetrics`（`MdsMcpConfiguration` 经 `ObjectProvider<MdsQueryMetrics>` 自动装配），MCP 路径开始记录低基数业务查询指标；
  3. `MicrometerMdsQueryMetrics.record` 补齐 `capability == null` 与 `outcome == null` 空值保护，修复 Web 模型连接失败路径指标上报 `NullPointerException`。
- **临时进程收尾**：已停止遗留的临时 MCP 助手（PID `9724`）、临时 Web 助手（PID `20548`）与计数代理（PID `28448`）。
- **仍待关闭项**：上述协议 JSON 错误码与 MCP/Web 指标的实机复测；生产 MCP 的 HTTPS、audience、scope 与每用户凭据 broker 验收（替代 LOCAL 委托）；启动 `127.0.0.1:11434` 模型服务补齐 L-14 Web/MCP 一致性验证；以及第 4 节三方签收。

### 5.2 2026-12-04 Codex 独立复测与交接（当前结论）

**协议错误码、MCP 指标和 Web null capability 指标修复已通过本机实机复测；生产门控仍未放行。** 当前打包应用的核心探针 24 组、超时探针 2 组及真实 MaxKey/OIDC Web 失败路径均通过。证据已从易清理的 target 目录归档到[复测记录](validation/mds-stage0-retest-2026-12-04/README.md)，包含脱敏响应、调用计数、复跑脚本、源码/JAR 指纹与操作日志。

- **执行范围**：MCP 使用 LOCAL 委托，A/B/C 凭据由现有签名桥接接口按各自真实 MDS 测试账号签发；不将其等同于生产 MaxKey/JWT → broker 身份链。本轮不修改业务数据或账号权限。L-02/03 实机直接观测的是下游 MDS 请求数为 0；凭据 supplier 零调用由垂直切片测试覆盖，生产 broker 计数尚无实机证据。
- **协议与业务**：A 查询设备成功，B/C 返回 JSON `ACCESS_DENIED`；B 固定组合第 2 步拒绝整单失败；真实不存在设备/父流程均 total=0，父流程缺失不调用第 2 步。32 路 A/B 并发返回 16 成功、16 拒绝，48 次下游请求归属符合预期。隔离代理注入 HTTP 200 内 401/403/500 和 HTTP 503，错误码及脱敏全部通过。原子读超时约 20.013s 返回 `INTERNAL_ERROR`，组合约 20.009s 返回 `DEADLINE_EXCEEDED`，均只有 1 次下游请求；未据此验收生产 connect timeout 与 SLA。
- **观测闭环**：MCP 成功/拒绝/失败路径均产生业务指标。真实 A 主体完成 MaxKey 登录和 Web 回调，使用创建好的 `conversationId` 查询，模型连接失败时返回 HTTP 200 SSE `QUERY_PLANNER_FAILED`，指标为 `capability=unknown / outcome=failed`，无 NPE。为隔离失败路径，该临时实例使用 `spring.ai.retry.max-attempts=1`；不代表默认重试或成功查询已验收。
- **纠正旧证据解读**：`MdsWeb.Chat` 在构造时校验 `conversationId`；本轮确认缺失该字段会前置返回 400。5.1 所引旧 Web 产物只记录三条 400，未留完整请求，不足以证明已进入模型或指标分支，不能据其归因模型连接失败。本轮完整请求的 SSE 与指标才是该修复的实机关闭证据。
- **相关模块验证**：9 模块 reactor 与格式校验通过；共 416 项，408 通过、8 跳过、0 失败/错误。其中 `mds-assistant` 119 项运行、113 通过、6 跳过。另重新 package 成功后执行实机探针。4 份生产文件的 crapper 未采覆盖率；dryer 阈值 0.8 无重复候选；mutator 只扫描 71 个候选点，未执行变异测试。
- **收尾**：A/B/C 本轮 MDS 会话撤销均返回 204，原 token 再访问均为 401；已停止本轮 MCP、Web 和代理实例。3 份结果与 6 份应用日志的已知密钥/注入泄漏标记精确匹配均为 0，详见 `cleanup.json`。

**Gemini 下一步顺序**：先在获准生产身份环境验收 HTTPS、audience、`mcp.invoke` scope 与每用户 broker，补 L-04/05 的执行前过期竞态和 broker 计数；再启动真实模型，用带有效会话 ID 的 Web 请求完成 L-14 同用户设备/流程及受限主体权限对照；最后补目标 MDS 版本/错误包/SLA 与三方签收。第 2 节生产凭据核验仍未勾选；MCP 默认关闭，Stage A、其余 19 项工具、内部 Planner 候选路由与 HYBRID 均未放行。

### 5.3 2026-12-04 L-14 本机真实模型推进与环境内存阻断记录

基于最新提交 `e07cb9b` 与当前工作区全部修复重新打包 `mds-assistant`，在本机 MDS (`8082`)、MaxKey (`8096`) 与 Ollama `qwen3:1.7b` (`11434`, `size_vram=0` 纯 CPU) 上执行了 L-14 实测（独立运行目录 `samples/mds-assistant/target/stage0-l14-live-20261204-v3`）：

- **清理遗留占用**：排查并停止了此前遗留占用 `18083` 的旧 `counting-proxy.cjs`（PID `44596`），确保本轮独立代理、Web (`8095`) 与 MCP (`8098`) 正常启动并在结束后全部释放（`8095/8098/18083` 监听数均归零）。
- **Planner 实测表现**：`qwen3:1.7b` 冷加载 `num_ctx=8192` 后，热态规划耗时收敛至 `4.3s–9.2s`，Web Planner 可在 90s 预算内正常返回。
- **本机环境阻断原因**：本机 WSL2/Docker 总内存限额 `9.715 GiB`，同时承载 `oracle19c`、`ollama-standalone-container`（约 `2.5 GiB`）、`maxkey`、`mysql`、`pulsar` 与 `nacos` 时触发内核内存耗尽，Oracle 实例访问 `MDS_TEST.dbf` 报 `ORA-01115 / ORA-27072 / Linux-x86_64 Error: 12: Cannot allocate memory`，导致 MDS 会话签发与业务查询超时失败。为保护本机 Oracle 数据文件安全，不再在同限额内强行并发压测；后续需将 Ollama 迁出 WSL2（独立宿主机/远端模型端点）或调高 `.wslconfig` 内存限额后再执行 L-14 实机对照。
- **门控状态不变**：L-14、生产 MCP 身份链（HTTPS/audience/scope/每用户 broker）与三方签收均未关闭，Stage A 维持未放行。

### 5.4 2026-12-04 WSL2 扩容至 18G 后 L-14 真实模型 6/6 全量通过

将 `%USERPROFILE%\.wslconfig` 的 `memory=18GB` 生效（`Docker MemTotal=17.57 GiB`）并修正 `prepare-consistency-run.mjs` 同时映射 `mdsId` 与 `username` 后，在独立目录 `samples/mds-assistant/target/stage0-l14-live-20261204-pass` 执行完整 `consistency-retest.mjs`（先以 1 次预热请求填充 `qwen3:1.7b` 2500-token 系统提示词 KV 缓存），**6/6 全部通过（`failures: []`）**，脱敏证据归档于 [consistency-results.json](validation/mds-stage0-retest-2026-12-04/consistency-results.json)：

- **模型与资源**：Ollama `0.20.2`，`qwen3:1.7b`（digest `8f68893c685c3ddff2aa3fffce2aa60a30bb2da65ca488b61fff134a4d1730e7`，纯 CPU）；峰值内存 `oracle19c` `4.76 GiB`、`ollama` `2.52 GiB`（共占 `17.57 GiB` 的约 53%，全程零 OOM）。
- **逐项结果（全部 `sameCredential=true / outcome=true / identity=true / counts=true / capability=true`）**：
  - `L-14-a-equipment`（Web `44.9s`）：Web 与 MCP 使用同一用户票据（`82dc6025...`），投影 `rowsSha256` 完全一致（`8f9f18ff...`），各 1 次下游 `Equipment_Search`。
  - `L-14-a-flow`（Web `25.0s`）：Web 与 MCP 使用同一用户票据，两步组合投影 `rowsSha256` 完全一致（`161c252b...`），各 2 次下游调用。
  - `L-14-b-equipment`（`22.5s`）、`L-14-b-flow`（`23.7s`）：Web 返回 `BUSINESS_PERMISSION_DENIED`，MCP 返回 `isError=true` + JSON `ACCESS_DENIED`，票据与下游次数（1 / 2）完全一致。
  - `L-14-c-equipment`（`23.7s`）、`L-14-c-flow`（`64.7s`）：Web 返回 `BUSINESS_PERMISSION_DENIED`，MCP 返回 `isError=true` + JSON `ACCESS_DENIED`，票据与下游次数（1 / 1）完全一致。
- **收尾与脱敏**：A/B/C 登出均返回 `302` 且原 MDS 票据复访均返回 `401`；12 项已知口令/token/票据精确扫描 0 命中；临时端口 `8095/8098/18083` 归零，退出前优雅停止 `oracle19c`。
- **剩余生产门控（Stage A 仍未放行）**：生产 MCP 身份链（HTTPS issuer、audience、`mcp.invoke` scope、每用户 broker 及 L-05 执行期过期竞态实测）与第 4 节三方签收仍未完成，MCP 默认保持关闭。
