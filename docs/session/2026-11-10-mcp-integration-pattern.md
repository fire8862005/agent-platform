# 统一 MCP 接入范式（2026-11-10）

> 后续异常分类、executionId 关联和最新定向验证见 [MCP 诊断补强](2026-11-10-mcp-diagnostics.md)。

## 目标与设计

用户要求继续完善 MCP 接入，使业务方按统一口径使用。服务端已有可复用身份与业务凭据委托，但 Agent 侧连接、凭据选择和生命周期仍散落在 demo。此次新增可选 `org.dw:quick-start-boot-mcp-client`，不修改核心执行模型，不重复实现 MCP 协议，不把 RuoYi 登录或角色授权放入框架。

统一入口为 `可信连接配置 → McpTokenResolver → McpAgentTools.prepare → mcp::resolve → 现有 Agent 治理`。按每次执行/订阅建立独立连接，避免共享用户状态；以官方 SDK 和 `SyncMcpToolCallbackProvider` 完成发现、Schema 与调用。业务认证、token exchange、租户委托和最终权限仍由应用、IdP 与业务服务负责。完整接入契约见 [统一指南](../mcp-integration.md)。

## 操作与原因

1. 延续最新 MCP 适配与命名迁移记录，读取 `ub-mode`、`cn-repo-guardrails`，先用 CodeGraph 定位客户端、准备阶段和 RuoYi 调用链；保留用户已有 `.codegraph/`、安装日志、独立 PostgreSQL 和运行中的业务进程。
2. 先写客户端真实 HTTP 协议行为测试，新 API 未实现时出现预期编译红灯，记录 `target/mcp-client-red.log`；实现后首次通过见 `target/mcp-client-first.log`。后续测试覆盖新增边界，不将这一编译红灯当成全部行为的 TDD 证据。
3. 新增可信连接配置、短期 Bearer token 与按连接/主体/租户取 token 的 resolver。配置要求显式工具白名单，HTTPS 或本机 HTTP，拒绝凭据 URL、重定向和非法 endpoint；token 格式、有效期和每次出站校验集中处理，诊断脱敏。
4. 复用 `AgentRequestPreparer` 和 `AgentPreparationContext.register`：登记 Client 后初始化、发现；部分多连接准备失败也回收先前资源。SDK 请求超时取连接配置与准备时剩余期限的较小值，整次执行继续受平台期限和取消治理。
5. `McpAgentTools` 不实现全局 `AgentToolResolver`，Agent 显式 `.toolResolver(mcp::resolve)`，请求显式 `.prepare(mcp.prepare(...))`。工具名加连接前缀，连接名禁止 `__` 避免前缀歧义。元数据默认空，白名单仅允许至多 512 字符的字符串，不发送整个 ToolContext。
6. 初次并发与重复流测试误把 native `client.close()` 返回当成服务端已收到 DELETE。检查 SDK 字节码及服务端计数确认关闭会异步发送协议清理，改为等待具体 DELETE 事件，而非延时或重复重跑掩盖竞态；记录 `target/mcp-client-behavior.log`。取消测试证明无需等业务响应返回即可关闭 MCP 会话，不声称撤销远端副作用。
7. demo 删除启动时固定 Client/Provider 的装配，改用公共模块。新增独立 `/api/examples/mcp`、`/stream` 与 opt-in 配置，主体来自本机已登录操作者配置。使用专用包装 Bean 持有示例 Agent，避免新 `AgentClient` Bean 干扰原默认入口；启动阶段不连接远端。
8. RuoYi 登录脚本同时导出主体、租户、到期时间，不打印 token；JVM 环境变量固定，文档明确重新登录后需重启 demo，生产 resolver 应按次读取实际凭据服务。RuoYi 继续是普通 HTTP 服务，未修改业务源码。
9. RuoYi 测试探针增加公共客户端路径，迁移真实部门查询、双用户并发与权限拒绝到该路径；保留原生 SDK 的底层协议、伪造元数据、Schema、业务信封及真实数据范围测试，未用新增抽象替代这些证据。
10. 首次真实登录失败，检查日志和容器状态发现 sample MySQL/Redis 停止；显式设置原业务项目路径后仅启动本例 compose 容器，复用原数据卷。重新登录后真实权限夹具通过，测试负责删除所建临时角色/用户；没有修改独立 PostgreSQL。根 `target` 保留，不执行根 `mvn clean`。
11. 新增模块说明和统一接入指南，同步根、demo、场景、适配模块和 RuoYi 文档，区分已有 MCP 与普通 HTTP 服务、本机与生产、业务责任与框架能力。未知连接、缺少主体/准备、取凭据/初始化/发现失败均不回退身份。
12. 运行覆盖率、crapper、dryer、实际 mutation 和打包冒烟；检查变更范围、编码、PowerShell 语法与旧入口引用，再按模块能力、样例迁移分两次本地提交。仓库无 remote，不执行 push。

## 验证与证据

- JDK 22、Maven offline 全仓 `test`、Java 格式验证、JaCoCo 通过，见 `target/mcp-pattern-full-tests.log`。该次新模块为 14 项，真实联调因未设环境变量跳过 3 项；随后补充 3 项边界测试，并在设置真实凭据和 `RUOYI_LIVE_PERMISSION_FIXTURES=true` 后对客户端及 RuoYi reactor 再跑同一套测试与格式/覆盖率，见 `target/mcp-pattern-live-tests.log`。
- 最新各模块结果合计 **473 项，0 失败/错误/跳过**：web 15、demo 393、MCP client 17、MCP adapter 17、RuoYi sample 31。并非声称一次命令执行了 473 项；上述两次覆盖了全部最终行为。真实 RuoYi 3 项均通过，包括新客户端的部门查询及既有角色/部门数据范围验证。只有模型 HTTP 响应使用确定性替身。
- 新客户端行为包括双用户/双租户真实重叠并发、每次执行重新取凭据、每次流订阅独立连接、工具失败 evidence、模型失败、取消与执行期限、调用中取消、部分多连接准备失败、初始化/发现拒绝、缺失可信主体/准备、工具前缀、metadata 类型与 512 边界、重定向拒绝、到期 token、非法地址/超时、默认关闭和不替换全局 resolver。
- demo 及其依赖通过 `verify/install -DskipTests`，见 `target/mcp-pattern-package.log`，不将跳过测试的打包计为新测试。新客户端制品可从本地 Maven 仓库使用；未覆盖正在运行的 sample JAR。
- 新打包 demo 在随机端口启用 `mcp-example`，即使 MCP 地址不可达也能健康启动；请求新 HTTP 入口后返回携带 executionId 的托管失败，未泄露假 token。临时进程已终止，见 `target/mcp-pattern-smoke.py`、`target/mcp-pattern-demo-smoke.log`。未连接真实在线模型。
- `crapper --use-existing-coverage`：新客户端报告的方法最高 CRAP 4.0，demo 本次相关方法最高 3.0；记录对象紧凑构造器另作人工边界检查，工具报告不等于全部构造分支覆盖。`dryer --threshold 0.8` 在新模块和 demo 相关文件均无重复候选。
- 实际 `mutator` 执行连接选择与超时校验的 8 个位点，基线通过，**8 检出、0 存活**。隔离 javac 和 JUnit launcher 校验被测类 CodeSource，未将编译或 runner 错误当成检出。见 `target/mcp-client-mutator.log`、`target/mcp-client-mutation.py`、`target/mcp-client-mutations/`；其余扫描位点未执行，不声称全量 mutation 覆盖。
- 对本次暂存文件运行全局 `encoding_guard.py --check-question-runs --staged` 与 `git diff --cached --check`；对 `.imports`、PowerShell 及全部变更补严格 UTF-8 解码，脚本 AST 检查无错误。工具产物移入 ignored `target/mcp-pattern-review/`，不纳入制品源码或提交。

## 边界

生产协议与扩展口径可用，企业真实 IdP 的发现、公钥轮换、实际 token exchange/broker、租户映射和部署 TLS 仍需环境验收。公共模块默认 Bearer + Streamable HTTP，特殊传输、TLS 或 Async 场景可直接复用官方 SDK 和平台现有准备阶段；不逐一装饰原生 API，不引入连接池或框架内授权服务器。

每次执行重新连接存在初始化/发现成本，适合当前隔离要求；未以本次功能测试证明高并发吞吐。取消和 DELETE 不保证撤销远端已发生的业务操作，token 到期或断网时远端仍需自身会话过期机制。
