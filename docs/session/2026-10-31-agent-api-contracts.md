# Agent API 语义修订（2026-10-31）

对上一轮接口收敛继续修订，消除会话设置副作用、原生响应命名歧义和超时属性交叉使用。当前接入示例见 [API 快速上手](../api-quickstart.md)。

## 最终契约

| 事项 | 当前行为 |
| --- | --- |
| 执行关联 | conversationId 与 metadata 只修改执行关联信息 |
| 记忆 | memoryConversationId 独立设置原生 ChatMemory.CONVERSATION_ID，仍需 Client 安装记忆 Advisor |
| 设置顺序 | 关联与记忆互不清除，交换两类设置的顺序不改变结果；同一关联字段重复设置时仍以最后一次为准 |
| 文本返回 | answer / answerStream，应用 EvidencePolicy 和文本输出限制 |
| 原生返回 | chatResponse / chatResponseStream，返回完整 ChatClientResponse，不应用文本输出限制或 EvidencePolicy |
| 执行期限 | execution-timeout，默认 3m，限制同步 Agent、executor.call 和流式执行阶段 |
| 流等待 | stream-idle-timeout，默认 60s，只限制执行流的相邻信号等待 |
| 定义查询 | registry-lookup-timeout，默认 60s，独立限制 Runtime 同步/流式注册表查询 |

三项超时均须为正数，不提供旧属性兼容或跨属性回退。执行计时不含此前的注册表查询、阻塞式业务生命周期回调或之后的网络交付；存储/HTTP 资源仍需自身超时。子查询与子执行继续受父剩余期限及取消约束，不能重置根 deadline。

所有同步模型/业务操作在 boundedElastic 上执行并等待；executor.call 的生命周期仍由调用线程驱动。同步底层执行器不再提供“默认不限时并保留操作线程”的分支。业务事务、认证或其他 ThreadLocal 不保证自动传播，所需数据显式传入。

子调用继承执行关联，不继承父 memoryConversationId；子请求可显式指定自己的记忆 ID。toolContextFactory 保持每次调用/订阅求值一次，注册表、选择器和工具共享本次对象，重复订阅隔离。

## 调用方与配置迁移

- 平台 demo、测试、HTTP 集合与当前指南使用新方法名和属性。
- learning WeatherAgent 显式提供 conversationId 与 memoryConversationId，保留独立请求预算；同步/流式期限统一为原流式配置的 3m，替代此前同步 90s、流式 3m 两个值。
- Lingclaw 的主聊天、子 Agent、回归评测与 Skills 修复调用已迁移；业务自身同名 chat 方法和 Guardrail 切点保留。
- Lingclaw application-dev.yml 仅将原 stream-max-duration: 2h 改为 execution-timeout: 2h，逐字节替换配置键，保留原值、文件编码、换行及其他已有编辑；application.yml 未修改。
- 早期同日记录保留历史信息并指向本文。

## 验证

- 平台 mvn -o -B -ntp install：198 项通过（demo 183、web 15），含 Java 格式校验；日志 target/api-semantics-install.log。
- learning mvn -o -B -ntp verify：40 项通过、1 项 live RAG 跳过，JAR 打包成功；日志 target/api-semantics-verify.log。
- Lingclaw admin 下 mvn -o -B -ntp -pl lingclaw-app -am test：149 项通过、1 项 live 跳过；日志 admin/target/agent-api-semantics-tests.log。

新增/调整测试覆盖记忆参数与 metadata 两种设置顺序的真实原生记忆隔离、仅关联不隐式启用记忆参数、子记忆显式提供及默认隔离；覆盖同步/流式查询可超过流空闲期限、定义查询独立超时且不启动模型，以及同步操作不受流空闲期限影响。Spring Boot 属性绑定验证三项默认值、独立覆盖和非法值启动失败。

本次文件通过全局 encoding_guard --check-question-runs，HTTP 集合另用 inspect_file 检查；两仓本次变更 git diff --check 通过。application-dev.yml 原有末尾空行保留，对其仅检查本轮配置键替换的差异。未提交 Git。真实 Ollama、PostgreSQL 与 Open-Meteo 本轮未重测。
