# Agent 开发脚手架审查与核实记录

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
