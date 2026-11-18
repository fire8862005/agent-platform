# 业务字段归一化统一入口

用户确认日期语义应由业务决定：框架和示例 Agent 不应默认自行理解或换算自然语言日期。只有业务明确需要时，才通过统一字段 normalizer 配置启用相对日期或其他格式解析。

1. task-state 已提供通用的 `FieldDefinition.normalizer`；订票业务用一个字段名到 normalizer 的 map 覆盖任意已注册字段，不为日期、预算、地点分别创建 Resolver。默认日期 normalizer 只解析 ISO-8601。
2. `BookingAgent` 不再把当前日期、星期或时区作为模型提示上下文，也不再由 Agent/Factory 接收仅用于提示日期的 `Clock`。模型仅提取用户原文中的字段值；业务归一化所需参考日期和业务校验使用 `BookingService` 的业务 `Clock`。
3. 默认无法解析时，工具明确说明当前日期未修改并要求用户按 `YYYY-MM-DD` 提供日期。日期归一化失败、证据不符或业务校验失败均不能生成补丁，原任务状态保持不变。
4. 删除不再参与默认路径的 `relative-date-eval.json`；保留此前使用小模型做离线评测的历史记录，但不将其视为默认日期解析能力或运行时行为。
5. 端到端测试读取 Spring AI `ToolResponseMessage.responses[].responseData`，验证默认澄清文案和状态不变；使用业务字段函数表验证自定义日期归一化。
6. 其他订票约束不再另建一组 Resolver：预算通过同一个 `FieldDefinition.normalizer` 入口归一化为两位小数，出发地和目的地继续使用业务规定的机场代码原值。新增约束仍需业务同时更新字段注册、领域补丁和最终校验。

本轮行动记录：

1. 按 `ub-mode` 和 `cn-repo-guardrails` 检查扩展方式与 UTF-8 编辑要求，并通过 CodeGraph 定位 `FieldDefinition`、`BookingService`、配置 Bean 及测试依赖。
2. 新增单一 normalizer map 覆盖日期与目的地，以及拒绝未知字段名的测试；把 Agent 端到端相对日期测试改为相同入口。
3. 删除日期专用 resolver 接口及测试，默认日期解析直接限定为 ISO-8601；Spring 配置不再创建日期专用 Bean。
4. 更新 booking README、框架能力说明和本 session 记录，明确框架、业务与模型职责。
5. 首次 Maven 调用使用 JDK 17，被 JDK 21 版本门禁拦截；随后改用本机 JDK 22，运行 `mvn -o -B -ntp -pl samples/booking-agent -am test`，5 个模块、booking 样例 45 项测试全部通过。
6. 运行 `mvn -o -B -ntp -pl agent-platform-demo-app -am test`，10 个模块共 422 项测试通过；`mvn -o -B -ntp -pl agent-platform-demo-app -am verify -DskipTests` 通过，包含 reactor 格式校验。运行 booking 与 demo 模块的 `spring-javaformat:apply` 后无剩余格式错误。
7. 对本轮 9 个修改文件运行 `encoding_guard.py --check-question-runs`，全部通过；`git diff --check` 通过。
8. 尝试 CRAP、Dryer、Mutator。CRAP 的 Maven 覆盖率子进程不能从 Python 环境启动；三个工具解析 Java 时都因 Tree-sitter grammar manifest 下载连接 GitHub 被拒而终止，未生成有效指标，不将其记为通过。

本轮补充交付边界：字段定义继续使用 task-state 的显式 `FieldDefinition`/字段 map/patchFactory API，不新增 `ServiceLoader` 式全局 SPI；订票业务的 `BookingSseEventMapper` 复用框架 `AgentSseEventMapper`，将结构化提议失败转换成用户文案。原始 evidence 仍保留在 `AgentExecutionException`、日志和服务端执行结果中，SSE 页面只渲染 `notice`。新增 `BookingSseEventMapperTest` 与控制器错误交付测试，验证用户文案和 evidence 保留边界。

本轮验证：先按 TDD 新增两个 mapper 行为测试和控制器错误交付测试，确认未实现 mapper 时编译失败；随后实现业务 `BookingSseEventMapper` 并接入 `BookingAssistantController`，定向测试 7 项通过。最后运行 `mvn -o -B -ntp -pl agent-platform-demo-app -am test`，10 个模块共 425 项测试通过；Spring Java Format 通过。原始模型证据不会作为前端对话正文展示，业务 `notice` 会说明结构化补丁未生效。

真实模型验证：停止旧的隔离实例后，以新打包的 demo jar 在 `18181` 启动本地 Ollama 测试实例，发送“请把出发日期改到下周五，预算提高到2200元。”。`qwen3:1.7b` 连续返回扁平 `date`/`maxTotalCny` 参数，未满足字段级 `ConstraintProposal` schema；服务端拒绝提议并保持任务 `version=0`、日期和预算不变。SSE `error` 事件只由业务映射出“模型未按结构化补丁格式提交修改，当前方案未变更……”提示，原始 `ToolEvidence` 仍保留在执行结果和 DEBUG 日志中。验证未停止用户的 `18180` 实例。
