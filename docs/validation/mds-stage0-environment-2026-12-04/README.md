# Stage 0 本机环境恢复与实机验收记录（2026-12-04）

> **结论：门控未放行（BLOCKED_NO_STAGE_A）**。本轮恢复已有本机 MDS/MaxKey 联调环境，执行真实 HTTP 检查并修复完整应用启用 MCP 时的安全链冲突。每用户生产身份链尚未具备，14 个 L 项均未整体签收；不进入 Stage A。

## 环境与边界

| 服务 | 本轮验证 | 交付状态 |
| --- | --- | --- |
| MDS | `127.0.0.1:8082`，Oracle 健康 UP | 运行，绑定 loopback；关闭 Quartz 自动启动，未主动改业务对象/账号权限 |
| mds-assistant | `127.0.0.1:8095`，管理 `9095`，当前源码重新打包 | 运行；MCP 保持默认关闭 |
| MaxKey | `127.0.0.1:8096`，发现端点返回正确 issuer/JWKS/logout 元数据 | 运行；本机 HTTP，不能直接作为 PRODUCTION issuer |
| 临时 MCP 传输探针 | `127.0.0.1:8097`，管理 `9097`，完整助手含 Web 链 | 检查结束停止；LOCAL 空委托文件，无静态业务 token 或共享管理员回退 |
| 基础依赖 | 既有 MaxKey MySQL、Oracle、Nacos、Pulsar 容器 | 本轮恢复运行，未重建数据库 |

MDS 包为 `mycim-mds-foundation-F.26.1.3.0.XD-SNAPSHOT.jar`，修改时间 2026-11-20，SHA-256 `a3e91b03b16a3cff5aa544091184c1af55508eca0c94a61c16f611cc71b7934c`。该指纹仅固定本次执行的二进制，未确认其与外部 MDS 当前脏工作区源码对应，不构成部署版本签收。

配置从既有本机 Nacos 的 `local / DEFAULT_GROUP / mycim-mds-foundation-local.yml` 只读获取，在独立运行目录使用副本，未改共享配置。MaxKey Nginx 原 bind mount 中配置已缺失，本轮恢复代理，并将标准 issuer discovery 入口映射到原客户端发现端点，未修改用户或客户端授权。

## 实际执行与证据边界

- 默认完整应用健康 HTTP 200/UP；条件报告显示 `MdsMcpConfiguration` 未匹配，`POST /mcp` 返回 403。条件报告与端点拒绝共同支持默认关闭，不能仅凭 403 推导未装配。
- 显式开启完整应用的启动日志登记 `Registered tools: 2`，设置 `spring.ai.mcp.server.protocol=STATELESS`。尚无已认证 `tools/list` 证据。
- LOCAL 空委托模式下匿名/非法 Bearer 请求 MCP 均 HTTP 401；不能替代生产 MaxKey/JWT 验证和真实请求计数。
- OAuth 资源元数据根路径及 `/mcp` 对应路径均 HTTP 200；Web `/launch/assistant` 返回 303 到原登录入口。
- 真实 MDS 设备与流程接口匿名请求均 HTTP 401；无签名的 `/internal/maxkey/session` 请求 HTTP 401。
- 本轮应用启动日志中，配置的桥接密钥及两个客户端 secret 精确匹配数为 0；没有真实工具调用，不宣称已完成错误体脱敏与低基数指标验收。
- `probe.ps1 -IncludeTemporaryTransport` 共 8 项检查全部通过；停止临时实例后默认 `probe.ps1` 检查 4 项常驻环境状态。脚本不请求或保存有效 token。

## 逐项结论

| 编号 | 状态 | 证据与待办 |
| --- | --- | --- |
| L-01 | BLOCKED | 启动日志登记 2 个工具；缺少可信用户 MCP 凭据，未执行已认证 tools/list。 |
| L-02 | BLOCKED | 缺少已认证 MCP 主体及 broker/下游计数，不以匿名 401 替代 UNSUPPORTED_TOOL 验证。 |
| L-03 | BLOCKED | 缺少已认证 MCP 主体及 broker/下游计数，参数零调用待实测。 |
| L-04 | PARTIAL | 真实完整应用 LOCAL 空委托文件：匿名/非法 Bearer 均 HTTP 401；可信 MaxKey/JWT 生产链、下游计数待验。 |
| L-05 | BLOCKED | 未具备可控生命周期的每用户真实委托凭据；已有单测不替代实机。 |
| L-06 | PARTIAL | 真实 /api 设备接口匿名 HTTP 401；A/B/C 的 Equipment_Search 权限差异未验。 |
| L-07 | BLOCKED | 缺少仅有第 1 步权限的真实 B 主体，未触发第 2 步 403。 |
| L-08 | BLOCKED | 缺少独立 A/B 身份与业务凭据，不进行共享账号并发替代。 |
| L-09 | BLOCKED | 缺少获准设备标识、真实用户凭据及不存在对象错误包。 |
| L-10 | BLOCKED | 缺少获准流程标识、真实用户凭据与第 2 步调用计数。 |
| L-11 | BLOCKED | 无获准的真实业务错误/5xx 注入条件，未对运行中业务服务制造故障。 |
| L-12 | BLOCKED | 未具备独立网络故障注入和基线，不能用本地单测判实机通过。 |
| L-13 | PARTIAL | 本轮应用日志中配置密钥精确匹配数为 0；尚无真实工具调用、错误体与指标标签验收。 |
| L-14 | PARTIAL | MCP 开启实例中 Web 登录入口 HTTP 303；同用户跨入口数据/权限一致性未验。 |

`PARTIAL` 只表示有该条的部分实机证据；`BLOCKED` 表示核心业务场景缺少前置条件。没有任何 L 项被标记为完整通过。

## ENV-P1：完整应用的 MCP/Web 安全链冲突（本轮修复）

原 `mcpSecurity` 与 `MdsWeb.Security.security` 均为 any-request 链，实机启动抛出 `UnreachableFilterChainException`。框架链现只匹配配置的 MCP 端点及其 OAuth 资源发现端点，并在业务兜底链前执行。框架不引用 MDS 路由、对象权限或账号映射，业务 Web 链不变，没有兼容分支或双轨执行。

先增加共存回归并观察到同样的启动失败，再修复。收敛路径后发现 OAuth 挑战声明的资源发现入口被业务链拦截，补回归先复现 403，再将该链所属的根与 MCP 资源发现路径纳入匹配；最终真实 HTTP 与回归均通过。

持久回归位于 `McpProductionIntegrationTest`：

- `businessSecurityChainCoexistsWithMcpAuthentication`：业务公开路径不受无效 MCP Bearer 干扰，MCP 非法令牌仍 401，broker 调用为 0。
- `protectedResourceMetadataRemainsPublicAlongsideWebSecurity`：两个资源发现入口公开返回正确 resource，broker 调用为 0。

## 验证命令与结果

JDK：`C:/Users/roggie/.jdks/temurin-25.0.4.1`。

```powershell
mvn -pl samples/mds-assistant -am package
mvn -pl agent-platform-mcp-adapter -am test '-Dtest=McpProductionIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
mvn -pl agent-platform-mcp-adapter spring-javaformat:validate
& ./docs/validation/mds-stage0-environment-2026-12-04/probe.ps1
```

9 模块 reactor（含父 POM）BUILD SUCCESS；core 23、identity 5、spring-ai 140、task-state 64、knowledge 12（跳过 2）、web 18、MCP adapter 35、mds-assistant 117（跳过 6），均 0 failures/0 errors。格式调整后单独重跑 `McpProductionIntegrationTest` 通过，Maven 格式检查通过。

对修改的 1 个生产文件运行 `crapper --no-coverage` 与 `dryer --threshold 0.8`：`mcpSecurity` CC=2，无重复候选。CRAP/覆盖率 N/A；`mutator --scan` 仅列 5 个变异候选，未执行变异体。

- [summary.json](summary.json)：脱敏 HTTP 结果、L 项状态、源码 SHA-256、模块统计。
- [probe.ps1](probe.ps1)：可重复执行的无凭据 HTTP 探针。
- 详细本地证据：`samples/mds-assistant/target/stage0-live-20261204/` 内的 `evidence.json`、`security-coexist-before.log`、`metadata-before.log`、`final-regression.log`、`formatted-security-regression.log`、`format-final.log` 及服务启动日志。清理 target 会移除它们。
- `runtime-private.json`、`mds-local.yml` 包含私密配置，已撤销继承 ACL，仅授予本机运行账号与 SYSTEM；不纳入仓库或交给 Gemini。

## 待补齐的门控输入

1. 获准的目标 HTTPS issuer/JWKS、MCP audience/`mcp.invoke` scope 及客户端策略。本轮恢复客户端只有 `openid,profile`，无法据此确认 MCP 授权。
2. 可信主体到 MDS 账号映射及可运行的每用户短期 credential broker，或业务明确提供的 CUSTOM 认证/延迟委托实现，含失效与撤销口径。Web `MdsSessions` 依赖 OIDC 用户和 HttpSession，不能自动成为 MCP 凭据解析器；该映射归 MDS/身份业务适配，不应下沉框架。
3. 获准的 A/B/C 主体、设备/流程标识、真实 `MPERM_OP_ID` 与 Utility 权限矩阵、broker/下游请求计数，以及隔离的错误包和网络故障注入条件。配置开关存在不等于权限策略已签收。
4. MDS 部署版本关联及业务、MDS 运维/研发、安全身份三方签收。默认关闭，不扩展另外 19 项工具，不进入 Stage A。

## 操作记录

读取最新清单与配置 → 恢复既有容器 → 恢复丢失的 Nginx 配置 → 当前源码打包 → 独立 target 目录启动 MDS/助手 → 实机复现双 any-request 链 → 先失败回归再修复并保留资源发现 → 完整构建、格式与质量检查 → HTTP 复测 → 停止临时显式开启实例、保留默认关闭实例 → 同步清单、设计与审核记录。未替责任方签收，未暂存、提交或推送。

交付检查：全局 `encoding_guard --check-question-runs` 对本轮文件结果为 `inspected=7, skipped=1, missing=0`，7 项通过；`probe.ps1` 因扩展名被跳过，另已严格 UTF-8 解码并实跑通过。临时 8097/9097 监听已消失；4 项常驻环境复验全部通过。
