# MDS MCP Stage 0 目标环境实机联调与生产验收清单（2026-12-04）

> **用途**：本清单用于完成 [业务能力分级路由架构设计方案（v9）](capability-routing-architecture-design-2026-12-03.md) 第 8 节保留的**目标环境实机门控**。本地 9 模块单测与垂直切片测试不能替代本清单中的实机验证；本清单全部必选项通过并签收前，`mds.mcp.enabled` 保持默认 `false`，不进入 Stage A 扩量。

## 1. Stage 0 冻结暴露范围与目标下游对照

| MCP Tool ID | 类型 | 下游 MDS 路径 | 权限机制 | 预期投影字段 |
| --- | --- | --- | --- | --- |
| `equipment.master` | 单项原子查询 | `POST /api/EQ01/SvcGetObjectInfo` | 请求头 `Authorization: Bearer <userToken>` + `MPERM_OP_ID: Equipment_Search` | `capability / source / displayMode / total / rows`（JSON 文本投影） |
| `flow.step.overview` | 固定两步组合 | 1) `POST /utility/flow/searchFlowDetail`<br>2) `POST /utility/flow/step/searchStepList` | 请求头 `Authorization: Bearer <userToken>` + MDS Utility 侧真实鉴权（`@PreAuthorize` / 网关策略） | `capability / source / displayMode / total / rows`（JSON 文本投影） |

## 2. 联调前置配置检查（严禁共享管理员回退）

- [ ] **默认关闭核验**：未显式开启配置时启动 `mds-assistant`，确认 `MdsMcpConfiguration` 不装配，MCP 端点不对外暴露任何业务工具。
- [ ] **显式最小暴露**：联调环境仅开启 Stage 0 白名单：
  - `mds.mcp.enabled=true`
  - `spring.ai.mcp.server.enabled=true`
  - `mds.mcp.exposed-capabilities=equipment.master,flow.step.overview`
- [ ] **独立凭据桥接核验**：确认 MCP 请求认证主体来自可信 OIDC/MaxKey 上下文，按当前调用用户解析短期 `BusinessCredentials`（含有效 `expiresAt`）；禁止任何共享服务账号、静态 token 或管理员回退。
- [ ] **测试账号准备**：准备 3 类真实测试主体与目标 MDS 测试数据：
  - **主体 A（完整只读权限）**：具备 `Equipment_Search` 及流程/步骤 Utility 只读权限。
  - **主体 B（部分受限权限）**：仅具备 `flow.step.overview` 第 1 步权限、无第 2 步步骤查询权限（或无 `Equipment_Search` 权限）。
  - **主体 C（无 MDS 权限 / 未登录 / 过期会话）**：用于验证认证与凭据过期 fail-closed。

## 3. 实机联调逐项验证清单

### 3.1 协议发现与零探测执行边界

| 编号 | 验证场景 | 操作方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-01 | `tools/list` 固定子集 | 已认证主体 A 调用 MCP `tools/list` | 仅返回 `equipment.master` 与 `flow.step.overview` 2 项；`inputSchema` 均为 `type=object`、`additionalProperties=false`、参数 `type=string` | [ ] 待验证 |
| L-02 | 未暴露工具零探测拒绝 | 主体 A 调用未暴露能力（如 `flow.detail`、`equipment.list` 或任意底层路径） | 返回 `UNSUPPORTED_TOOL`；凭据桥接调用数 = 0，下游 MDS 请求数 = 0 | [ ] 待验证 |
| L-03 | 非法参数零凭据拒绝 | 主体 A 调用 `equipment.master`，传入缺失 `ident`、非字符串值、越长值或多余字段 | 返回 `INVALID_ARGUMENTS`；凭据桥接调用数 = 0，下游 MDS 请求数 = 0 | [ ] 待验证 |

### 3.2 每用户身份、短期凭据与授权隔离

| 编号 | 验证场景 | 操作方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-04 | 未认证/非法令牌拒绝 | 匿名请求或篡改后的 MCP Bearer 访问 MCP 端点 | 在传输认证层直接拒绝（HTTP 401）；不进入工具分发，下游 MDS 请求数 = 0 | [ ] 待验证 |
| L-05 | 短期业务凭据运行期过期 | 使用构造时有效、执行时已过 `expiresAt` 的委托凭据调用 `equipment.master` | 返回 `EXPIRED_MDS_CREDENTIAL`；错误消息不含 token/header；下游 MDS 请求数 = 0 | [ ] 待验证 |
| L-06 | `/api` `MPERM_OP_ID` 权限实机校验 | 主体 A（有 `Equipment_Search`）与主体 B/C（无 `Equipment_Search`）分别调用 `equipment.master` | 主体 A 返回目标设备主数据；无权限主体返回 `ACCESS_DENIED`，不回退共享账号 | [ ] 待验证 |
| L-07 | Utility 权限与组合第 2 步 403 fail-closed | 主体 B（仅第 1 步有权限、第 2 步无权限）调用 `flow.step.overview` | 整单 fail-closed 返回 `ACCESS_DENIED`，不得伪装为空步骤列表或部分结果 | [ ] 待验证 |
| L-08 | 并发多用户会话隔离 | 主体 A 与主体 B 并发交替调用 `equipment.master` / `flow.step.overview` | 各自仅使用本人 MDS 凭据与权限结果，无跨用户凭据串话或结果泄漏 | [ ] 待验证 |

### 3.3 业务正确性、真实错误包与超时归因

| 编号 | 验证场景 | 操作方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-09 | 原子查询正常与对象不存在 | 主体 A 用存在设备 ID 与不存在设备 ID 调用 `equipment.master` | 存在时返回 `total=1` 及完整投影字段；不存在时确认目标 MDS 真实错误包与 `MdsQueries.isExactNotFoundMessage` 一致（返回空结果而非误判系统异常） | [ ] 待验证 |
| L-10 | 组合查询正常与父对象缺失短路 | 主体 A 用存在流程标识与不存在流程标识调用 `flow.step.overview` | 存在时返回步骤总览；父流程不存在时在第 1 步短路返回 `total=0`，第 2 步下游调用数 = 0 | [ ] 待验证 |
| L-11 | HTTP 200 业务错误包与下游 5xx 脱敏 | 触发目标 MDS 返回 HTTP 200 非 0 `code`（含 `401/403` 权限码与系统错误码）或下游 5xx | `code=401/403` 映射 `ACCESS_DENIED`；其他非 0 `code` 与 5xx 映射为脱敏 `INTERNAL_ERROR`，公开响应不含 Bearer token、`MPERM_OP_ID` 或原始响应正文 | [ ] 待验证 |
| L-12 | 组合 deadline 与单请求超时归因 | 核对目标环境 `connectTimeout`、`readTimeout`、`mds.composite-timeout` 与网络基线 | 整单 deadline 耗尽返回 `DEADLINE_EXCEEDED`；未到期连接超时或独立单请求超时返回脱敏 `INTERNAL_ERROR` | [ ] 待验证 |

### 3.4 观测、日志与安全审计

| 编号 | 验证场景 | 检查方式 | 通过标准 | 状态 |
| --- | --- | --- | --- | --- |
| L-13 | 脱敏日志与低基数指标 | 检查应用日志与 Prometheus 指标 | 日志不含 Bearer token、原始 MDS 错误体或凭据 header；指标标签仅含已注册能力白名单或 `unknown` | [ ] 待验证 |
| L-14 | 多入口同源一致性（如保留 Web） | 同一主体分别经 Web 与 MCP 查询同一设备与流程 | 两者复用同一 `MdsCapabilityCatalog.Assembly` 与 `MdsQueries`，数据、权限判定与过滤口径一致 | [ ] 待验证 |

## 4. 生产签收与 Stage A 扩量门控

进入 Stage A（扩展其余获准原子/固定组合 MCP 工具）前，需留存以下签收记录：

| 责任方 | 签收范围 | 签收结果 | 记录/日期 |
| --- | --- | --- | --- |
| 业务负责人 | 确认 Stage 0 投影字段语义、对象不存在/缺关联口径及后续 Stage A 获准暴露清单 | [ ] 待签收 | |
| MDS 运维/研发 | 确认目标 MDS 实例版本、`/api` `MPERM_OP_ID` 与 Utility 权限策略、HTTP 200 错误码包格式与响应 SLA | [ ] 待签收 | |
| 安全/身份团队 | 确认 MaxKey/OIDC 到 MDS 每用户短期凭据桥接、无管理员回退、日志脱敏与审计留痕 | [ ] 待签收 | |
