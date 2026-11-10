# MCP 工具错误与委托诊断治理（2026-11-10）

## 结论与范围

按用户“按照建议执行”的授权，修复框架评审中已复现的两项障碍：官方同步工具回调预先输出原始错误；默认 HTTP 凭据委托失败缺少安全诊断。延续 [准备观测与扩展记录](2026-11-10-mcp-observability-extension.md)，不增加协议模式、连接池、凭据缓存、自动重试或新的权限系统。

## 操作与依据

1. 读取 `ub-mode`、`cn-repo-guardrails` 和最新相关会话，通过 CodeGraph 定位工具调用、失败 evidence、凭据解析和依赖关系。保留用户已有 `.codegraph/`、`target-platform-install.log`；不操作运行中的 RuoYi、数据库或身份服务，不执行根目录 clean。
2. 使用协议与 broker 诊断探针复现：远端工具错误同时进入官方 ERROR 日志和原始异常链；五类不同委托失败得到相同的诊断信息。探针位于 ignored `target/mcp-framework-review/`，不是新增产品入口。
3. 先新增两个边界的行为测试，实际运行失败，见 `target/mcp-errors-red.log`。客户端断言发现原始错误正文，服务端缺少委托诊断日志；不是用编译失败替代行为红灯。
4. 查看当前 Spring AI 1.1.8 `SyncMcpToolCallback` 的调用实现，确认外层 catch 无法阻止其提前输出日志。保留官方 Provider 的发现、命名和 Schema，仅在托管工具调用处直接使用 SDK `callTool`，不调整应用全局日志级别、不装饰全部原生 API。
5. 增加局部 `ManagedMcpToolCallback`：失败结果不读取正文；参数解析、SDK 调用和成功结果序列化失败均转为安全异常，不保留原始 cause。成功保持官方 `content` JSON 语义和 null/false `isError` 处理。白名单元数据转换和原始工具名保持一致。错误仍经过平台现有工具治理，记录 FAILED evidence 并回收连接。
6. 从连接异常抽取包内 `McpFailureDetails`，工具调用复用同一安全类型分类逻辑，公共 `McpConnectionException` API 与原有分类语义不变。最多读取 16 层 cause 并防循环，不读取消息、headers、正文或协议 error data。
7. 默认 HTTP broker 增加每次独立的随机 `delegationId`、单调时钟 start/end、失败阶段和结构化类型诊断。拒绝所有非 2xx，包括重定向；HTTP 状态只读取结构化字段。对外保留通用拒绝信息并附诊断编号，不保留原始 cause，也不回退其他用户凭据。
8. 凭据构造处将既有过期检查改为包内有类型异常，仍属于 `IllegalArgumentException`，避免复制有效期决策或解析错误字符串。凭据使用时的到期检查保持原行为。适配模块不因诊断复用而新增对 Agent 核心或 MCP 客户端模块的依赖。
9. 扩展行为验证：真实 HTTP MCP 工具失败的日志/异常脱敏、evidence 与关闭；自定义 Client 的超时、Schema 保真且不修改官方 logger；成功 content、空参数、null error flag、无效输入、缺失结果与序列化异常；broker HTTP 拒绝、空/损坏响应、身份错配、无效请求头、过期、网络/TLS/取消、未验证身份、循环与超深 cause、毫秒/纳秒一致性和独立诊断编号。
10. 执行格式、回归、JaCoCo、crapper、dryer 和实际 mutator。首次变异发现成功委托的毫秒换算缺少断言，补充成功计时断言；两次变异与 Maven 重编译重叠，出现测试类暂时不可用的基础设施失败，明确不计入检出，最终在编译完成后重新执行并审计逐位点证据。
11. 更新两个模块 README 和统一接入指南，说明日志字段、排查方法、官方回调兼容范围和原生 Provider 的治理边界。质量工具产物只保留在 ignored target；完成编码、空白与范围检查后本地提交，无 remote，不 push。

## 验证结果

- 框架完整 reactor 回归通过：客户端 37、Web 15、demo 393、适配模块当时 22 项，见 `target/mcp-errors-regression.log`。随后只增强测试，最终两个模块完整回归为客户端 **37**、适配模块 **23**，0 失败/错误/跳过，格式检查通过，见 `target/mcp-errors-modules-final.log`。
- RuoYi HTTP/MCP 配置与权限契约 **28 项通过**，见 `target/mcp-errors-sample.log`。本轮合计 **496 项不同测试通过**；重复执行不重复计数。未运行真实企业 IdP/broker、在线模型或外部 RuoYi 服务，不把协议替身称为生产验收。
- JaCoCo 与 `crapper --use-existing-coverage --threshold 9.99` 通过：客户端最高 CRAP 8、适配模块最高 9。新增调用边界的执行、序列化、错误日志方法及两个安全类型快照方法报告指令覆盖率 100%，不等同全部分支覆盖。两个模块分别执行 `dryer --threshold 0.8`，无重复候选。
- 实际 mutator 定向执行 **28 个位点，28 检出，0 存活**：客户端调用与日志空值处理 5、broker 身份/响应边界及计时 12、安全分类与有界 cause 遍历 11。仅统计测试实际失败且类来源校验通过的结果；最终基线通过，基础设施失败和编译错误均不计入检出。日志见 `target/mcp-errors-client-mutator.log`、`target/mcp-errors-adapter-mutator-final.log`、`target/mcp-errors-adapter-details-mutator.log`，runner 为 `target/mcp-errors-mutation.py`，逐位点记录保留在对应 mutations 目录。扫描但未选择的位点不计为覆盖率。
- 交付检查使用全局 `encoding_guard.py --check-question-runs --staged` 和 `git diff --cached --check`，范围只含本轮 13 个文件。工具生成的 `.metrics` 移至 ignored `target/mcp-errors-review/`，原有未跟踪文件保持不变。

## 治理边界

`McpAgentTools` 的局部调用边界适配当前锁定的 Spring AI 1.1.8 / MCP SDK 0.18.3。升级依赖时应重跑行为测试并复核官方回调语义；若官方提供合适的安全错误策略，可移除局部适配。原生 Provider 直接装配、自定义工厂/resolver、SDK transport/wire 日志与成功业务结果不自动获得此错误收敛，不宣称框架能够清洗任意底层日志。

服务端 `delegationId` 只关联同一次委托开始、结束与通用异常，独立于 Agent `executionId`；没有引入跨服务 trace 或把模型元数据当认证来源。分类用于排查，不证明授权失败的具体业务原因，也不触发重试。企业 IdP、公钥轮换、真实 broker、TLS 部署及在线模型仍需环境验收。
