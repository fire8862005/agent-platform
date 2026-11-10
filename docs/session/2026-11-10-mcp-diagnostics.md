# MCP 连接诊断补强（2026-11-10）

## 范围

用户确认按评估建议补强异常诊断。本次仅改进 MCP 连接准备阶段的可排查性，保留当前按执行隔离连接和可选模块边界，不增加连接池、刷新重试或新协议适配层。此前统一接入记录见 [MCP 接入范式](2026-11-10-mcp-integration-pattern.md)。

## 操作记录

1. 读取最新 MCP 会话记录，按 `ub-mode` 与 `cn-repo-guardrails` 工作；先用 CodeGraph 定位异常、准备视图和执行日志，检查 Git 状态并保留用户原有 `.codegraph/`、安装日志。
2. 检查 SDK 0.18.3 的公开异常和 transport 字节码：部分 HTTP 拒绝仅进入消息，`McpTransportException` 没有状态 accessor。决定不解析异常字符串，不猜测 401/403，不为捕获 HTTP 状态另写 transport 或包装完整 HttpClient。
3. 先新增经平台入口执行的诊断测试。首次编译失败首先暴露缺失 `spring-web` 依赖，并非有效的行为红灯；明确增加该依赖以读取凭据解析器常用 `RestClientResponseException` 的结构化状态，不启用 Web 服务。随后实现分类和诊断字段。
4. `McpConnectionException` 新增 `category / httpStatus / errorType / rootCauseType`，保留 `connection / stage`。仅基于有类型的异常分类 HTTP、超时、网络、TLS、取消、JSON-RPC 和 transport；未识别的凭据错误标为 `CREDENTIAL`，其他为 `UNKNOWN`。cause 遍历使用 identity 集合防循环，最多 16 层，不读取消息、toString、headers、正文和协议 data，也不保留原始 cause。HTTP 状态只取 Spring HTTP 异常字段，SDK 缺失结构化状态时为 null。
5. 在通用 `AgentPreparationContext` 增加只读 `executionId()`，让准备阶段外部调用日志直接关联执行，不依赖 MDC/ThreadLocal 或引入 MCP 特有核心接口。`McpAgentTools` 每个连接准备失败记录一次 `agent.mcp.connection.failed`，字段为 executionId、连接、阶段、分类、HTTP 状态及类型。原平台终止日志继续使用同一 executionId；分类不决定重试，也不改变取消/期限语义。
6. 为证明实际障碍，使用隔离 javac 编译 HEAD 中修改前的两个 MCP 类，JUnit launcher 校验 CodeSource 后运行同一条公开入口日志测试：旧代码因缺少关联日志产生 `Expected size: 1 but was: 0`，新代码通过。最初证据脚本断言了错误的 AssertJ 文案，脚本自身失败；核对报告后只修正期望，未修改产品行为或放宽测试。证据在 `target/mcp-diagnostics-regression/{before,after}.log`。
7. 新增 6 项行为测试，验证带假敏感 headers/body 的 403、异步包装的各类型原因、原始 SDK 拒绝、伪造 HTTP 消息、防消息读取、循环和超深 cause、结构化 getter 与执行关联。复用既有本地 JSON-RPC 服务和 Agent 测试装配，没有用实际 token 或连接企业凭据系统。
8. 运行客户端与 demo/web 回归、RuoYi 协议契约测试和 Java 格式检查，再运行 JaCoCo、crapper、dryer、定向实际 mutation。诊断产物移到 ignored `target/mcp-diagnostics-review/`，未更改运行中的 RuoYi、适配服务或数据库；不执行根 `mvn clean`。
9. 更新模块说明与统一接入指南的日志字段、分类和未知状态口径；对本次变更执行全局 encoding guard 和 Git 空白检查后本地提交。仓库没有 remote，不 push。

## 验证

- 客户端 **23 项通过**，包含新增诊断 6 项，见 `target/mcp-diagnostics-coverage.log`；日志回归在修改前失败、修改后通过，脚本 `target/mcp-diagnostics-regression.py` 核验隔离类来源。
- reactor 中客户端 23、web 15、demo 393 共 **431 项通过，0 失败/错误/跳过**，格式检查通过，见 `target/mcp-diagnostics-regression-tests.log`。包含既有准备生命周期、诊断脱敏、流式和工具治理测试。
- RuoYi 配置和 HTTP/MCP 契约另 **28 项通过**，包括双用户并发与业务拒绝，见 `target/mcp-diagnostics-sample-tests.log`。本次合计 459 项测试通过；没有重跑真实 RuoYi 3 项、企业 IdP/broker 或在线模型，不沿用上轮 473 项数字充作本轮结果。
- `crapper --use-existing-coverage --threshold 9.99`：客户端最高 CRAP 8.0，新增分类/快照方法报告的指令覆盖率 100%；不将其等同全部分支覆盖。`dryer --threshold 0.8` 无重复候选。
- 实际 `mutator` 定向执行凭据默认分类、分类覆盖及超时/网络/取消类型分支 **7 位点，7 检出、0 存活**，见 `target/mcp-diagnostics-mutator.log`。基线先通过，隔离编译并校验 CodeSource，runner/编译失败不算检出；其他扫描位点未执行。测试脚本和逐位点日志在 ignored `target/mcp-diagnostics-mutation.py`、`target/mcp-diagnostics-mutations/`。
- 全局 `encoding_guard.py --check-question-runs --staged`、严格 UTF-8 解码和 `git diff --cached --check` 检查本次变更。原有未跟踪文件不纳入提交。

## 诊断边界

当前 SDK 对部分实际 HTTP 拒绝仍只能安全记录 UNKNOWN/TRANSPORT 与异常类型，httpStatus=null；凭据 resolver 使用 Spring HTTP Client 时可直接保留其有类型异常，由模块提取状态。该限制明确记录，不读取原始消息绕过。工具执行阶段继续使用平台既有 evidence 和终止日志，本次不重写官方工具回调。分类不等于授权判断，也不对已经发生的远端业务操作提供回滚保证。
