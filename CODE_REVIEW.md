# Agent 开发脚手架审查与核实记录

> 本文保留 2026-10-26 至 2026-10-27 各轮审查的历史基线、现象和验证结果。旧类型、当时的默认行为和测试数量不代表当前实现，也不是当前待办清单。现行职责与接入方式以 [根 README](README.md)、[Spring AI 增强文档](agent-platform-spring-ai/README.md)、[SSE 适配文档](agent-platform-web/README.md) 和 [demo 示例](agent-platform-demo-app/README.md) 为准；后续实现调整不回写历史结论。

核实日期：2026-10-26。

基线：`5719bf5`，以及本次针对构建环境与生成资源边界的修复。本文替换此前包含过时状态、未核实示例和重复建设建议的报告，不再使用缺乏度量依据的评分、工时或“生产就绪”评级。

## 已核实的结论

项目采用 Spring Boot 3.5.16、Spring AI 1.1.8、Java 21+，定位为 Agent 开发脚手架。原生工具协议、参数绑定、模型工具循环与模型/工具观测由 Spring AI 负责；脚手架补充默认装配、执行证据、回答交付和问答生命周期记录。

认证、租户、业务权限、脱敏规则与高风险确认属于接入应用和业务系统，不能因“企业级”标签而放入通用模块。

| 先前报告项目 | 源码与执行证据 | 处理结论 |
| --- | --- | --- |
| P0：编码导致构建失败 | 默认 `mvn -version` 使用 JDK 17；项目 Java release 为 21。Boot 父 POM 已提供 UTF-8 编码和 release 配置 | 根因是 Maven JDK 不匹配。加入 Enforcer，在 validate 阶段明确要求 JDK 21+；不重复配置 source/target/encoding |
| P0：EvidencePolicyTest 未追踪 | `git ls-files` 可查到该文件，已提交于 `5719bf5` | 结论已过时，无需 git add 修复 |
| P1：StreamChunk 使用 null 区分消息类型 | start/delta/complete 依赖字段组合，Controller 已有明确映射和测试 | sealed 类型可作为后续可读性优化，当前没有据此确认的功能缺陷，不作为阻断项；不改成 Optional 字段 |
| P1：ToolContext 固定字段白名单 | 上下文由应用入口构造；Spring AI 及业务工具可使用不同字段 | 不采纳框架固定 userId/tenantId/requestId 白名单。会丢失业务及原生上下文，不等于授权校验 |
| P1：演示异常包含 C1001 | C1001 是 README 与样例明确公开的演示编号 | 不作为安全缺陷。另建业务异常并不能自动脱敏，真实业务在异常产生边界控制敏感内容 |
| P1：框架必须内置限流 | 示例尚未接企业网关、安全与限流体系 | 不强制增加依赖；接入应用复用既有网关或组件 |
| P2：新增工具级 Observation | `AgentFlowTest` 已验证原生 `spring.ai.tool` 指标及流式观测父子关系 | 不重复创建 agent.tool Span/计时 |
| P2：手工 MDC 包装即可传播全部日志 | MDC 作用域仅覆盖当前线程；流式涉及多线程 | 不照搬同步 try-with-resources MDC 示例，沿用 Reactor Context 与 Micrometer 上下文传播 |
| P2：立即新增 starter 模块 | 当前已通过 AutoConfiguration.imports 自动装配，模型 starter 由应用选择 | 暂无必要；发布明确依赖组合时再考虑 |
| 全量 Javadoc / Logstash JSON 编码器 | 未发现需要依此解决的实际故障 | 按 API 和部署需求补充，不作为本轮必修项；不强制引入日志后端 |

## 本轮修复的真实缺口

### 构建环境提示

父 POM 使用 `maven-enforcer-plugin:3.5.0`，在 validate 阶段要求构建 JDK 不低于 `${java.version}`。提示检查 `mvn -version`、`JAVA_HOME` 和 IDEA Maven Runner JRE。

保持 Boot 已有的 UTF-8 和 release 设置。JDK 17 控制台编码可能为 GBK，不能根据日志乱码改写源文件；版本错误提示使用 ASCII，便于错误环境阅读。

### 生成资源边界

原实现只有流式空闲超时，无法阻止持续输出刷新超时。`StringBuilder` 没有容量上限，“请求级对象不会无限增长”的说法错误。

当前限制：

| 配置 | 默认值 | 作用 |
| --- | --- | --- |
| agent.stream-idle-timeout | 60s | 限制相邻模型内容信号之间的等待 |
| agent.stream-max-duration | 3m | 限制一次流式模型内容生成的总时长，不被持续输出刷新 |
| agent.max-output-length | 32000 | 按 UTF-16 code unit 限制累计正文，流式在追加缓冲和发送片段前检查 |

正文计数覆盖无证据而被丢弃的文本。超限取消上游，按失败处理；有工具记录时保留记录并返回回答级 BLOCKED，无记录时返回携带执行 ID 的执行异常。不能截断后标记成功。配置非正值在启动时失败。

同步接口只在完整返回后检查正文长度，网络超时与 Token 上限继续使用模型客户端原生配置。这里没有承诺同步内存预防或新增线程强制取消同步调用。

资源边界仍有范围：单个上游片段的初次分配、SDK 内部缓冲、工具参数/结果、证据总大小不受正文长度限制；生成总时长也不是网络交付总时长。取消不能保证终止远端计算、不可中断调用或回滚已完成业务操作。

## 对原报告事实性描述的修正

- `AgentProperties` 使用 record 构造器校验和 `@DefaultValue`，不是原报告示例中的 `@Min/@Max/@NotBlank`。
- 核实时未配置 Spring Configuration Processor；后续已按用户要求加入声明属性的 spring-ai、remote-sample、demo-app 模块，以 optional 依赖生成自定义配置元数据，需以编译产物验证，不能只根据注解推断已经存在。
- `AgentObservabilityTest` 已使用真实 `SimpleMeterRegistry` 和 ObservationRegistry，无需再将其从 Mock 替换。
- `AgentFlowTest` 是随机 HTTP 端口启动的 Spring Boot 集成测试，使用 Ollama 协议与既有 HTTP 服务替身；验证真实 Spring AI 工具循环与 SSE，不评估真实模型的工具选择准确率。
- 新增日志默认不记录 Prompt、问题、参数或结果，标准 Observation 错误使用脱敏异常。但第三方框架仍可能记录原始异常，不能宣称完成全局日志脱敏。
- `EvidenceTrace.snapshot()` 只返回列表副本，元素内的 Map/结果对象不因此变成深度不可变。
- `TOOL_RESULT_AVAILABLE` 只代表取得正常返回的工具结果，不保证业务成功、数据实时、摘要逐句正确或证据与问题语义匹配。
- `EvidencePolicy.evaluate` 控制同步与流式正常结束的最终结果，流式 delta 不是逐片段审核结果。需要过程内容审核时须单独设计，不能把最终拦截解释成文本从未发出。

## 验证方式与边界

构建验收使用 JDK 21+ 执行 `mvn clean verify`，同时验证 JDK 17 在 `mvn validate` 阶段被拒绝。不能在错误 JDK 下的构建失败基础上推断源码编码错误。

新增测试覆盖持续输出触发总时长上限、无证据输出也计数、累计长度超限、单片段超限、恰好达到长度上限、取消传播、已有证据失败保留和同步返回后长度校验；保留现有自动装配、策略替换、观测与协议集成测试。

本轮执行结果：默认 JDK 17 的 `mvn validate` 在版本检查处按预期失败；切换 JDK 22 后 `mvn verify` 通过，共 43 项测试，无失败和错误。Spring Java Format 检查包含在 verify 中。此结果验证当前修复，不代表性能或安全评估通过。

本文不声称已有性能压测、安全扫描、真实 MCP 联调、外部追踪部署或持久化审计。默认指标位于进程内，长期日志、指标与链路存储由接入项目配置。

## 后续按需改进

- 消息类型扩展到更多事件时，再评估 StreamChunk sealed 类型。
- 自定义配置元数据已通过 configuration-processor 生成；继续随属性类编译更新，不手工重复维护。
- 接入真实工具后，根据结果体量与并发证据确定大小或次数限制，不先设计没有场景支撑的通用治理系统。
- 管理端点、认证、限流、业务凭据与敏感字段遵循接入项目既有安全规范。

## 第二轮复核（2026-10-27）

基线：`6c564ce`。上文“本轮修复”所述改动已包含在该提交中，上文基线 `5719bf5` 仅对应首轮核实。本轮只审查与核对，不修改代码。

### 执行验证

| 项目 | 方式 | 结果 |
| --- | --- | --- |
| JDK 版本门禁 | 默认 JDK 17 执行 `mvn -N validate` | Enforcer 按预期拒绝，提示文本与 README 一致 |
| 全量构建 | JDK 22 执行 `mvn verify` | 通过；共 43 项测试（含格式检查），与上文数字一致 |
| 配置元数据 | 检查编译产物 | spring-ai、remote-sample、demo-app 均生成 `spring-configuration-metadata.json` |
| 配置默认值与非法值 | 对照 `AgentProperties`、`DemoWebProperties`、`RemoteToolProperties` 与 README 配置表 | 默认值一致；非正值和非 HTTP(S) 地址在启动时失败 |
| 生成限制语义 | 对照 `AgentChatService.answerStream` 与 `GenerationLimitsTest` | 总时长超限为 TimeoutException（`timed_out`），长度超限为 `failed`；丢弃文本也计数；与 README 一致 |

注意：单独执行 `mvn -pl agent-platform-demo-app test`（不带 `-am`）会使用本地仓库中旧版兄弟模块，出现 `NoClassDefFoundError: AgentChatService$Answer`。这是构建用法问题，不是源码缺陷；README 的命令已带 `-am`。

### 新发现的问题

#### 1. 中：`agent.execution` 标签键不一致，接入 Prometheus 后部分结果会被静默丢弃

位置：`agent-platform-spring-ai/src/main/java/com/example/agentplatform/springai/AgentExecution.java:64`

`error.type` 只在失败与超时时作为低基数标签添加，成功、拦截和取消没有该键。于是同名计时器存在两组标签键：`[error, mode, outcome]` 与 `[error, error.type, mode, outcome]`。

复现（仓库外临时程序，Micrometer 1.15.12 + `micrometer-registry-prometheus` 1.15.12，与 Boot 解析版本一致）：先记录一次成功、再记录一次失败。注册失败的那组只输出一条 WARN，之后降级为 DEBUG：

```text
The meter (... error.type=java.lang.IllegalStateException ... outcome=failed) registration has failed:
Prometheus requires that all meters with the same name have the same set of tag keys.
agent_execution_seconds_count{error="none",mode="sync",outcome="succeeded"} 1
```

影响：若进程内先出现成功，之后所有 `failed/timed_out` 都不会进入 Prometheus；若先出现失败，则丢失的是成功、拦截和取消。README 的“默认可观测性”和“需要 Prometheus 时按 Boot 依赖接入”与此行为冲突。现有测试使用 `SimpleMeterRegistry`，它接受不一致的标签键，所以测试无法发现这个问题。

建议：所有结束分支都设置 `error.type`（例如无异常时为 `none`），或者改为高基数字段，只保留在追踪和日志中。再补一条基于 Prometheus 注册表、先成功后失败的测试。

补充：`DefaultMeterObservationHandler` 生成的标准 `error` 标签取 `Observation.error` 传入异常的简单类名，所以失败时该值始终是 `SanitizedExecutionFailure`。README 中“`error` 标签不再为 `none`”的说法属实，但应说明它只区分有无失败，具体类型看 `error.type`。

#### 2. 中：远程样例异常携带下游响应体，流式失败时被 Spring AI 以 ERROR 级别完整打印

位置：`agent-platform-tool-remote-sample/src/main/java/com/example/agentplatform/sample/remote/RemoteCustomerClient.java:23-26`

`RestClient.retrieve()` 默认状态处理器生成的异常消息中包含响应体，`MethodToolCallback` 把它包装成 `ToolExecutionException`。在流式路径上，Spring AI 的 `MessageAggregator` 会以 ERROR 级别记录该异常和完整堆栈。重跑 `AgentFlowTest` 时，日志中 3 次出现：

```text
ERROR ... o.s.ai.chat.model.MessageAggregator : Aggregation Error
org.springframework.ai.tool.execution.ToolExecutionException: 500 Internal Server Error: "secret-database-password"
```

同步路径本次未观察到这条日志；响应体与脚手架自身日志也未泄露，现有断言成立。README 已声明第三方日志不在脱敏保证范围内，并要求“在异常产生边界控制敏感正文”。但样例本身就是这个产生边界，却没有遵守该约定，接入方很可能照搬这一写法。

建议：在样例的 `RestClient` 上用 `onStatus` 或 `defaultStatusHandler` 抛出只含状态码的异常。在 `AgentFlowTest` 的失败用例中用 `OutputCaptureExtension` 断言日志不含下游正文，与 `AgentObservabilityTest` 的做法保持一致。

#### 3. 低：直接工具接口在失败时不返回证据，其日志执行 ID 也无法被调用方关联

位置：`agent-platform-demo-app/src/main/java/com/example/agentplatform/demo/ToolDemoController.java:39-45`

- `callback.call(...)` 抛出异常后，FAILED 记录已写入 trace，但没有返回给调用方，请求以默认 500 结束（例如 `/api/tools/local-customer/unknown`）。README 第 69 行称其用于学习“带证据记录的工具执行”，实际只有成功路径能看到证据；测试也只覆盖成功。
- 这里使用三参数构造器，`EvidenceToolCallback` 自行生成随机 executionId（`EvidenceToolCallback.java:29`）。`agent.tool.end` 日志带有一个没有对应 `agent.execution.start` 的 ID，而 `ToolEvidence` 不含执行 ID，调用方无从关联。README 第 123 行“工具记录与本次问答共用执行 ID”只适用于问答链路，建议注明直接接口的情况，或者在失败时返回 FAILED 证据。

#### 4. 低：全局 `IllegalArgumentException` 处理器直接返回原始消息

位置：`agent-platform-demo-app/src/main/java/com/example/agentplatform/demo/ApiExceptionHandler.java:24-27`

目前能到达这里的只有 `validateMessage` 的固定提示：工具抛出的 `IllegalArgumentException` 已被 `MethodToolCallback` 包装为 `ToolExecutionException`，本轮堆栈也印证了这一点。所以现在没有泄露。但该处理器对整个应用生效，以后新增的任何代码抛出 `IllegalArgumentException`，其消息都会原样以 400 返回，与 README 第 109 行“只返回通用错误”的约定存在潜在冲突。建议改用专门的输入校验异常类型。

#### 5. 文档：总时长限制的计时范围

README 第 90 行和 spring-ai README 第 13 行把 `agent.stream-max-duration` 描述为“模型内容生成的总时长”。按实现，被计时的内容流包含 Spring AI 工具循环，工具执行时间同样计入。空闲超时的描述已明确写出“包含工具选择、执行”，总时长也应写明同样的范围，以免接入方据此为慢工具单独估算时间。

### 与文档核对一致的部分

- 自动配置注册、缺失时装配与退让，`ToolExecutionExceptionProcessor(true)` 的失败传播。
- 每次请求重新读取 `ToolCallbackProvider`；直接接口使用 `StaticToolCallbackResolver` 的启动时快照，与 README 描述一致。
- 输入校验在执行前完成并返回 400，不生成执行 ID；无证据异常通过 `AgentExecutionException` 携带 ID，映射为 ProblemDetail 和 SSE error。
- 有证据时失败返回 BLOCKED 并保留记录，无证据时抛出异常；`EvidencePolicy` 同时作用于同步与流式的正常结束。
- 脚手架自身日志（`agent.execution.*`、`agent.tool.end`）在本轮运行中不含问题、参数、结果或异常消息。

### 优先级建议

1. 问题 1：影响默认可观测性在常见指标后端下的正确性，修复成本低。
2. 问题 2：样例代码会被照搬，建议与日志断言一起补上。
3. 问题 3、4、5：文档澄清或小幅调整即可。

## 第三轮处理（2026-10-27）

针对第二轮新增问题已完成修复：

- `AgentExecution` 在所有终态都设置 `error.type`，无异常为 `none`；新增 Prometheus 注册表测试，验证成功、失败和取消共享同一组标签键。
- 远程 HTTP sample 使用 `RestClient.ResponseSpec.onStatus` 在读取响应体前抛出只含状态码的异常；集成测试通过 `OutputCaptureExtension` 验证下游错误正文不会进入测试日志。
- demo 的直接工具接口捕获工具异常并返回 `FAILED` 证据，新增本地和远程失败路径测试。该接口仍是学习用途，不与 Agent 问答生命周期共享执行 ID，文档已说明。
- `AgentChatService` 使用专用 `AgentRequestValidationException`，应用全局异常处理器只对该类型返回详细输入提示；其他 `IllegalArgumentException` 返回通用 400 文案。
- `agent.stream-max-duration` 的文档改为 Agent 流程总时长，明确包含工具选择和工具执行。

验证：JDK 22 执行 `mvn clean verify` 通过，共 45 项测试；JDK 17 的 `mvn validate` 仍在版本门禁处拒绝。未重复引入工具 Observation、MDC 或 ToolContext 白名单。

## 第四轮核对与第二轮建议自查（2026-10-27）

基线：`f7fb526`。只做审查与验证，不修改项目代码。回退验证都在仓库外的临时 git worktree 中进行，结束后已删除。

### 第三轮修复的核对结果

| 修复项 | 验证方式 | 结论 |
| --- | --- | --- |
| `error.type` 在所有终态保持一致 | 仓库外程序直接调用编译产物 `AgentChatService`，接 `PrometheusMeterRegistry`，先 blocked 后 failed；在 worktree 中回退该行后运行 `AgentMetricsTest` | 两条序列都能导出，blocked 带 `error_type="none"`、`error="none"`，failed 带 `error="SanitizedExecutionFailure"`；回退后 `AgentMetricsTest` 失败，说明测试能拦住回归 |
| 远程样例不再在异常中携带响应体 | JDK 22 `mvn verify` 完整日志 | 45 项测试通过；日志中下游正文出现 0 次；`MessageAggregator` 的 ERROR 只剩“远程客户系统返回 HTTP 500”和未注册工具两类消息 |
| 直接工具接口返回 FAILED 证据 | `directEndpointsReturnFailedEvidenceForBusinessErrors` | 通过；README 已说明返回 HTTP 200，执行 ID 与问答链路独立 |
| 专用输入校验异常 | 源码核对 | `ExceptionHandler` 按异常继承深度选择更具体的处理器，输入校验仍返回原提示；其他 `IllegalArgumentException` 返回通用文案 |
| `stream-max-duration` 文档范围 | 对照 `AgentChatService.answerStream` | 两份 README 已写明包含工具选择与执行 |

### 仍存在的缺口：日志泄露的回归测试放错了路径

第三轮记录写道“集成测试通过 `OutputCaptureExtension` 验证下游错误正文不会进入测试日志”。但这条日志断言只加在**同步**用例 `remoteFailureIsRecordedWithoutLeakingUpstreamBody` 上，而第二轮观察到的泄露只发生在**流式**路径，由 `MessageAggregator` 打印；同步路径修复前本来就不打印。

验证：在 worktree 中去掉 `onStatus` 修复，同时运行同步用例和 `streamingToolFailureRetainsEvidenceAndDoesNotExposeUpstreamError`，两者都**通过**，但日志中下游正文出现 6 次。所以现有断言拦不住这个回归。

建议：给流式用例 `streamingToolFailureRetainsEvidenceAndDoesNotExposeUpstreamError` 增加 `CapturedOutput output` 参数，并补上 `assertThat(output.getOut()).doesNotContain("secret-database-password")`。这条建议已在 worktree 中验证：去掉修复时该用例失败，保留修复时通过。

其余观察，不作为问题：

- `AgentMetricsTest` 中 `doesNotContain("meterRegistrationFailed")` 不会起作用，因为 scrape 输出本来就不含这个字符串。真正起作用的是“先 succeeded 后 failed，两种 outcome 都要出现”的断言，已验证有效。
- `AgentMetricsTest` 放在 demo-app 模块的 `com.example.agentplatform.springai` 包下，以便访问包私有的 `AgentExecution`。这与当前“平台测试集中在 demo-app”的做法一致，暂不调整。

### 对第二轮建议的自查

按三类缺陷逐条检查第二轮的 5 个问题：

| 问题 | 重复建设 Spring AI 工具观测 | 强加限流/权限/MDC 等平台能力 | 证据是否充分 |
| --- | --- | --- | --- |
| 1 `error.type` 标签键不一致 | 否，针对脚手架自有的 `agent.execution` | 否 | 部分不足：当时用仓库外程序模拟 `AgentExecution` 的打标签方式，并非运行真实代码。本轮已用真实代码与回退测试补齐。附带的备选方案“改为高基数字段”未经验证，应视为未验证选项 |
| 2 远程样例日志泄露 | 否 | 否 | 现象有日志证据。但严重度“中”偏高：泄露内容是测试替身的模拟响应，真实 `scripts/legacy-server.py` 只返回演示用 404 提示；这与首轮“演示数据不作为安全缺陷”的结论标准不一致，应为“低：样例写法”。另外测试建议没有指明流式路径，也没有事先验证，直接导致上面的覆盖缺口 |
| 3 直接工具接口失败返回 500 | 否 | 否 | “默认 500”是根据代码推断的，当时没有运行接口；结论方向正确，现已有测试覆盖 |
| 4 全局 `IllegalArgumentException` 处理器 | 否 | 否 | **不足**：当时已确认不存在实际触发路径，理由只是“以后的代码可能触发”，属于缺少失败证据的预防性建议。由此新增了平台公开类型 `AgentRequestValidationException`，它继承 `IllegalArgumentException`，兼容无害，但应记为可选改进，而非缺陷 |
| 5 总时长文档范围 | 否 | 否 | 有源码依据（工具循环位于被计时的内容流内），属于文档澄清 |

结论：第二轮没有提出重复工具观测、限流、权限或 MDC 一类建议，这类问题只出现在首轮，已在本文开头逐项撤回。第 1、3 条在提出时证据偏弱，现已补齐；第 2 条严重度偏高，测试建议也不够精确；第 4 条属于缺少失败证据的预防性建议。

后续审查约定：每条建议都应附带复现或回退测试；测试类建议需先证明“去掉修复会失败”；演示数据与测试替身中的内容不按生产数据定级。

## 第五轮处理（2026-10-27）

针对第四轮确认的测试回归防护缺口已完成修复：

- `streamingToolFailureRetainsEvidenceAndDoesNotExposeUpstreamError` 注入 `CapturedOutput`，在校验 SSE 结果的同时校验流式 `MessageAggregator` 日志不包含下游响应体。
- 保留当前 `RemoteCustomerClient.onStatus` 的运行时修复；本轮只补齐流式路径的回归断言，没有扩大平台日志脱敏职责。

验证：JDK 22 执行该流式用例通过；完整 `mvn clean verify` 通过，共 45 项测试。第四轮 worktree 回退验证已证明删除 `onStatus` 后该流式日志断言失败，本轮在保留修复的实现上重新验证通过；因此该测试能够覆盖本次修复的回归风险。
