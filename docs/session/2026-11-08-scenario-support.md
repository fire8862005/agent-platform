# Agent 场景支持（2026-11-08）

## 范围与结果

按用户“按照建议进行”的授权及明确调用的 ub-mode，落实三项高优先级能力：MCP 官方 Client 接入示例与协议验证、受控并行子 Agent、跨轮共享执行期限和预算。不引入持久化任务、恢复调度或工作流引擎。

接续 `2026-11-08-api-design-optimization.md` 的基线，原有 353 项测试。开始时保留已有未跟踪 `.codegraph/` 和 `target-platform-install.log`。未创建 worktree，仓库未配置 remote，无法推送。

## 操作记录与原因

1. 读取 ub-mode、cn-repo-guardrails 和最新 API 优化记录，核对执行、上下文、Runtime 和工具装配。CodeGraph MCP 返回 Transport closed，随后采用定向源码读取，没有重建索引或改动已有索引。
2. 确认依赖由 Spring AI 1.1.8 BOM 管理，在 demo 模块增加 spring-ai-mcp。原配置的 Maven 镜像不可用；使用 target/scenario-support/settings.xml 临时镜像下载依赖，未修改机器配置，此后均 offline 构建。
3. 新增本地 JSON-RPC 协议替身，用真实官方 Streamable HTTP Client 和 SyncMcpToolCallbackProvider 验证发现、Schema、筛选、调用与证据。发现默认元数据转换会序列化平台上下文，改用显式白名单；测试核对实际 tools/call，避免把序列化失败误认作远端错误。
4. 加入 mcp-example profile，只有显式启用并提供服务地址才创建连接。初始化失败关闭 Client，正常退出由 Bean 关闭。补 ApplicationContextRunner 验证默认无连接、真实 profile 装配以及字符串 requestRef 白名单。
5. 先写 ParallelAgentTest，确认缺失批量 API 的编译红灯，再实现具名成功/失败结果和批次调度。复用既有 callAgent 门禁、预算、关联及取消，不另建线程池或授权模型。用门闩验证实际并发、顺序、可变上下文隔离、快速失败和排队项停止。
6. 先写 ExecutionScopeTest，确认缺失 scope API 的编译红灯，再增加进程内绝对期限、累计计数和单活动根执行租约。请求复制保留 scope，子执行自动继承，Flux.using 仅释放成功取得的租约；拒绝并发进入不会释放另一个活动执行的租约。
7. 将 scope 贯通 Client 文本、原生、流和结构化入口以及 Runtime 查询。验证全部十类入口消耗轮次、重复订阅、查询超时、轮间期限、连续流不刷新截止时间、关闭作用域及重复关闭。补跨轮子预算、后代工具预算、嵌套深度与禁止替换 scope。
8. 新增 ParallelAgentExample，离线运行两轮、每轮两个并行子任务并共享总预算；通过 ParallelExampleTest 核对完整结果。更新 README、模块说明、快速上手和扩展契约，集中场景指南说明认证、元数据、并发及生命周期等待边界。
9. 仅格式化本轮 Java；运行全量 Maven verify、JaCoCo、crapper、dryer 和定向 mutator。变异源码单独编译，JUnit launcher 在不初始化类的情况下核对 CodeSource，避免误用基线 class。
10. 审计变异结果和重复代码候选，将工具产物保存在 target/scenario-support。运行全局 encoding_guard、UTF-8/空白检查，核对暂存范围；本地提交本次功能及验证说明，不包含原有未跟踪文件。

## API 与边界

- `context.callAgents(requests, maxConcurrency, AgentChildFailureMode)` 返回输入顺序的 `AgentChildResult.Success/Failure`。FAIL_FAST 取消其他等待；COLLECT 保留单项错误。父终止和超时始终终止整批，并发上限只约束当前批次。
- `new AgentExecutionScope(timeout, limits, maxRounds)` 的 maxRounds 包含首轮，timeout 从构造时起计算。`scope.run` 自动绑定每轮请求；手动调用可用 request.executionScope。每次根订阅消耗一轮，子调用不消耗根轮次，所有轮次共享累计工具与子调用预算。
- 每轮执行上下文、证据和生命周期保持独立；禁止同时使用同一个 scope 执行两个根请求，子调用可并行。关闭 scope 取消本地等待，不保证远端计算停止或业务副作用回滚。生命周期 onStart/终态清理及业务续传回调中的阻塞 I/O 仍须应用限时。
- MCP 使用官方协议栈，示例白名单仅发 requestRef；真实服务认证、TLS、SSE 重连、服务端恢复及模型质量未在本地替身测试中验收。指南见 [agent-scenarios.md](../agent-scenarios.md)。

## 验证证据

- JDK 22、offline 全量 `mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 通过：**386 项测试**（demo 371、web 15），无失败、错误或跳过，全部格式检查通过。相对基线新增 33 项：MCP 4、并行 11、scope 17、组合示例 1。日志：target/scenario-support/final-verify.log。
- 首轮红灯及迭代记录：parallel-red.log、scope-red.log、mcp-test.log；最终定向验证见 combined-tests.log、mcp-config-tests.log。没有将本地协议替身说成第三方服务部署验收。
- crapper 基于最终 JaCoCo 报告运行 `--use-existing-coverage --threshold 9.99`；全仓最高约 9.0，新增 scope 和并行调度方法约 1～3，均低于 10。报告：crapper-final.log。
- dryer `--threshold 0.8` 检查的新增重复候选主要为具名 builder setter，与已有 API 的形状相同；不为单行赋值建立通用抽象。并行调度、跨轮计数和现有单次执行各有唯一职责，公共同步调用与工具门禁继续复用。报告：dryer-final.log。
- 定向变异 **28 个位点**：scope 12、并行 5、上下文绑定/门禁 8、根租约判断 3。**27 个 failed_tests、1 个等价存活**，无编译无效、基础设施失败或超时。存活是并发门禁 `< 1` 改为 `< 0`；0 仍被 Reactor flatMapSequential 拒绝，相同 IllegalArgumentException，不影响有效调用。保留入口正数校验，不为错误文案差异编写测试。审计：mutation-audit.json，独立编译/JUnit 日志在 mutation-runs；`--no-coverage` 表示手工指定范围，不代表全仓变异覆盖。
- 编码使用 `python C:/Users/roggie/.codex/tools/encoding_guard/encoding_guard.py --check-question-runs <本轮文件>`，并检查 UTF-8 解码及行尾空白；清单 changed-files.txt、结果 encoding.log。工具产物均在 target/scenario-support，不纳入源码提交。
