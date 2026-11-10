# MCP 准备耗时与工厂扩展（2026-11-10）

## 结论与边界

用户提出的两项意见存在实际收益，已完成：准备阶段可按执行追踪耗时；特殊认证/传输有原生同步 Client 工厂入口，继续复用工具发现、治理和资源回收。保持每次执行独立建连，不增加连接池、token 缓存、自动重试或全部 SDK API 的装饰。前次诊断记录见 [MCP 连接诊断](2026-11-10-mcp-diagnostics.md)。

## 操作记录

1. 读取最新相关会话和 `ub-mode`、`cn-repo-guardrails`，通过 CodeGraph 定位公共准备、异常和装配边界。保留用户原有 `.codegraph/`、`target-platform-install.log`；不操作运行中的服务，不执行根目录 clean。
2. 先写准备日志行为测试，实际运行因缺少 stage 日志而失败，见 `target/mcp-stage-red.log`。工厂测试先因不存在 `McpClientFactory` 编译失败，见 `target/mcp-factory-red.log`；这只证明缺 API，不当成行为红灯。
3. 引入只有一个 create 方法的 `McpClientFactory`，把默认 Bearer/Streamable HTTP 创建逻辑移入 `DefaultMcpClientFactory`，公共层仍负责登记、初始化、发现、工具白名单/命名、元数据边界和执行资源关闭。保留旧的 TokenResolver 和六参数 Connection 构造入口。
4. HTTP origin、路径和默认接入方式校验归默认工厂，避免自定义实现必须伪造 HTTP URL 或额外提供 Bearer resolver。公共连接名、工具集合和正超时继续校验。配置绑定拒绝未知字段，新增 transport/authentication 的默认值；不支持的模式启动失败，提示支持范围及工厂 Bean 入口。自定义专属参数由应用自己的配置类型管理。
5. 用单调时钟补 CREATE、默认工厂内 CREDENTIAL、INITIALIZE、DISCOVER 的 start/end 日志，结束记录成功/失败、毫秒与纳秒，关联同一个 executionId；成功发现记录允许暴露的 toolCount。保留之前安全分类，不输出原始异常或凭据；CREATE 包含 CREDENTIAL，文档明确不能相加。
6. 新增真实 JSON-RPC 服务与平台入口测试：自定义认证头、不同主体、无 Bearer/URL 配置、白名单和 evidence、重复创建与回收；null/已初始化 Client 拒绝；工厂部分失败和初始化失败关闭；取消后迟到的 Client 关闭且不初始化。默认路径已有并发、超时、订阅、业务拒绝、元数据和清理测试继续通过。
7. 新增耗时测试用 latch 阻塞取凭据，验证返回前已有开始日志，返回后计时覆盖实际等待、父阶段包含子阶段且不超过整次执行耗时。验证成功、发现失败和凭据失败日志及脱敏。第一次增强测试读取结束日志时没有等待 future 完成，测试出现 NoSuchElementException；修正为先等待结果，再检查结束日志，未用 sleep 或放宽断言。
8. 复核自动装配，发现业务自带 McpAgentTools 时新增默认工厂仍强制要求配置。先加测试并实际行为失败，见 `target/mcp-extension-autoconfig-red.log`；调整默认工厂的退让条件，同时尊重自带 McpClientFactory 与 McpAgentTools。新增及既有测试通过。
9. 运行格式、JaCoCo 和 crapper，发现迁移后的校验方法 CRAP 15；按 origin、scheme、endpoint 拆分职责，再跑客户端验证，所有方法 CRAP < 10。dryer 0.8 无重复候选。使用 mutator 隔离编译、校验类来源后实际执行定向变异；不把 runner 或编译错误算作检出。
10. 更新客户端 README 与统一接入指南，说明默认支持范围、自定义工厂职责、父子计时、取消/超时合约及原生 Async 入口。完成编码、空白、变更范围检查后本地提交；无 remote，不 push。

## 验证

- 最终 reactor：客户端 **33**、Web **15**、demo **393**，合 **441 项通过，0 失败/错误/跳过**，格式检查通过，见 `target/mcp-extension-regression.log`。客户端含本轮新增 10 项；不是沿用上轮数字。
- RuoYi HTTP/MCP 配置与权限契约 **28 项通过**，格式检查通过，见 `target/mcp-extension-sample.log`。本轮共 **469 项不同测试通过**。未重跑真实 RuoYi、企业 IdP/broker、特殊生产 transport 或在线模型，不将协议替身算生产验收。
- 最终客户端独立 JaCoCo/格式/33项测试同样通过，见 `target/mcp-extension-final-client.log`。`crapper --use-existing-coverage --threshold 9.99` 通过，最高 CRAP 8；新日志方法与主要工厂方法报告指令覆盖率 100%，scheme 方法 93.3%，不等同全部分支覆盖。`dryer --threshold 0.8` 无重复候选。
- 实际 mutator 定向验证日志结果/计时、已初始化 Client 拒绝、默认 origin/scheme/endpoint 安全边界 **27 个位点，27 检出，0 存活**。范围与未执行扫描位点分别保留，不能称全模块 mutation 覆盖。最终日志 `target/mcp-extension-mutator-final.log`，runner `target/mcp-extension-mutation.py`，逐位点证据 `target/mcp-extension-final-mutations/`；基线先通过，编译和工具基础设施失败不算检出。
- 提交前运行全局 `encoding_guard.py --check-question-runs --staged` 与 `git diff --cached --check`，仅检查本轮文件。质量工具产生的 `.metrics` 移至 ignored `target/mcp-extension-review/`，不提交临时 runner、凭据或原有未跟踪文件。

## 使用限制

工厂只接原生 `McpSyncClient`；STDIO/OAuth/特殊 TLS 由业务工厂配置官方 SDK，Async 继续原生 Provider 路径，不承诺内置实现。返回值须本次独占且未初始化；公共层无法识别业务把同一个未初始化对象并发返给多个执行的违约行为，也不能释放从未返回或登记的资源。工厂应立即登记部分资源、遵守剩余期限和中断，必要时注册终止回调。外部实现永不返回时只有开始日志与平台终止结果，无法保证立即出现结束计时。

新增日志不含身份、token、地址、参数或原始异常；SDK 自身日志仍由业务日志配置控制。SDK 部分 HTTP 错误没有结构化状态，httpStatus 仍为 null，不解析文本猜测。业务权限仍由原系统决定，工厂不是授权系统。每次重连成本现在可观测，是否引入池化应依实际性能数据另评估。
