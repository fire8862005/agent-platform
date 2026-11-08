# 框架能力原则评估（2026-11-08）

## 评估结论

以框架边界而非场景数量评估：现有定位总体符合原则。平台集中提供入口复用、调用治理、父子关联、工具门禁/证据、绝对期限与预算、生命周期和原生 Spring AI 组合；业务保留授权策略、数据权限、任务语义、存储/恢复及交付协议。

本次评估发现并修复一个通用治理边界缺口：`AgentExecutionScope.run` 的业务续行判断或下一轮准备若耗时越过共享 deadline，在最终轮可能仍报告成功。现在在两个回调前后核对绝对期限。回调运行中的阻塞无法被框架抢占，业务仍需使用 `ensureActive` 和下游期限。

## 原则映射

| 原则 | 现有能力与证据 | 评估 |
| --- | --- | --- |
| 通用机制由框架统一治理 | AgentClient/Runtime 与通用 AgentRequestExecutor 提供同步、Flux、原生响应、结构化输出、工具调用和子调用的共同治理；scope 跨轮限时、累计预算，callAgents 复用目标、期限、预算、取消与观测 | 符合；新增 API 与通用控制机制对应 |
| 原生生态优先 | Spring AI ChatClient、ToolCallback/Provider、Advisor、Options、Media、ResponseFormat 直接组合；MCP 仅示范官方 Client/Provider，不实现自有协议 | 符合；没有充分依据新增多模态平台 DSL |
| 业务语义留在应用 | resolver 选择工具，AgentDelegationTool 声明目标；认证、租户数据权限、审批、结果解释、继续判断、下一轮输入及业务存储由应用决定 | 符合；框架硬门禁不等于业务授权 |
| 故障与副作用边界清楚 | FAIL_FAST/COLLECT、失败证据、终止事件、deadline 与取消语义有测试和文档；取消不承诺撤销远端操作 | 符合；业务仍须做幂等与补偿 |
| 有界但不越权 | 批次并发有明确上限，scope 独占根执行且继承累计调用预算；MCP 元数据显式白名单；demo 外部连接 opt-in | 符合；没有声明全局递归并发上限 |
| 不把业务设施塞入核心 | EventSink 为同步尽力通知，强一致写入使用生命周期；平台没有任务数据库、可靠队列或恢复模型 | 符合；可靠投递和断点恢复应由独立适配/业务设施承载 |

## 已知边界

- scope.run 是同步顺序编排。流式多轮执行需在编排线程等待每轮完成，或手工订阅相同 scope；不提供 reactive DAG/workflow DSL。
- 续行回调、生命周期钩子和不可中断的下游 I/O 不保证可抢占；框架只做调用前后期限检查、取消传播及资源回调。
- MCP 只完成官方协议栈和本地协议替身验证。部署认证、TLS、服务端会话恢复、远端副作用及模型行为须在实际环境集成验收。
- 测试覆盖平台可控制的通用契约，不代表任意供应商 options/Advisor 组合、业务权限策略或外部系统语义都可被平台验证。

这些边界均符合当前框架职责，不构成应继续往核心增加 API 的理由。尚无证据要求新增多模态 DSL、持久化任务、可靠事件总线、审批模型或通用 DAG。后续若应用出现可重复的跨业务需求，应先提供独立样例和契约，再决定是否抽取可选模块。

## 本次回归与记录

先新增两个回归测试，确认继续判断和下一轮准备跨越 deadline 时的成功误报；修复后 `ExecutionScopeTest`、`ParallelAgentTest`、`ParallelExampleTest` 共 34 项通过。全量 JDK 22 offline `verify` 通过：demo 376 项、web 15 项，共 **391 项**，无失败、错误或跳过，含 Java 格式检查；日志 `target/continuation-review/final-verify.log`。

基于最终 JaCoCo 报告，`crapper --use-existing-coverage --threshold 9.99` 通过，`AgentExecutionScope.run=1`、`ensureBeforeDeadline=2`，全仓最高 CRAP 9.0；`dryer --threshold 0.8` 未发现应抽取的新重复逻辑。scope 12 个定向变异均由实际 JUnit 失败检出，无存活、无效编译或基础设施失败；执行使用隔离源码编译和 CodeSource 核验。报告位于 `target/continuation-review/`。

按 `cn-repo-guardrails` 执行 `python C:/Users/roggie/.codex/tools/encoding_guard/encoding_guard.py --check-question-runs <本轮文件>`，本轮 5 个源代码/中文文档文件全部通过，并检查 UTF-8 解码和行尾空白。完整范围见本目录 `changed-files.txt` 与 `encoding.log`。
