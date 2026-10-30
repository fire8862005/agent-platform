# Agent API 易用性收敛（2026-10-31）

后续已修订记忆参数、原生响应方法名及超时配置；当前契约见 [API 语义修订](2026-10-31-agent-api-contracts.md)。下文为本日早期迁移记录。

本次按最佳接入方案实施破坏式 API 收敛，不保留旧长参数重载。当前接入规范见 [快速上手](../api-quickstart.md)。

## 最终接口

- AgentDefinition 是完整配置的唯一来源；builder 默认无工具、通用 EvidencePolicy，业务策略显式绑定。
- factory 只保留 create(definition)，AgentChatService 构造器不再公开。
- Service 与 Runtime 都提供 answer/answerStream/chat/chatStream，统一接收 AgentRequest，生命周期为可选第二参。
- Runtime 请求必须指定 agentId；绑定 Service 可省略 ID，收到其他 ID 时执行前拒绝。
- 两者移除 execute/executeStream，自建原生操作直接使用 AgentRequestExecutor.call/stream。
- 子调用统一 context.callAgent(AgentRequest[, lifecycle])。

定义 Bean 自动进入默认注册表，重复 ID 启动失败。无定义且有单一候选 Client 时创建 default 定义；单一候选定义自动提供默认 Service。自定义注册表仍使默认注册表退让。

所有聊天入口共用托管工具链路，未选中的 Client 默认或配置回调追加工具不能执行。文本入口应用 EvidencePolicy，原生入口保留 ChatClientResponse；Runtime 文本入口也支持受限子 Agent 委派。

## 请求与执行边界

AgentRequest.conversationId 同时设置执行关联与原生记忆参数，Client 仍需记忆 Advisor。metadata 只关联且清除便利记忆参数，两者最后设置者生效。静态 toolContext 做浅只读快照；toolContextFactory 每次调用或订阅求值一次，注册表、resolver 和工具共享本次状态，重复订阅独立。

子执行继承父身份与会话关联、deadline、共享预算及取消，不继承父记忆参数、工具或额外工具上下文；子请求显式记忆参数会保留。

同步 Agent 方法在 boundedElastic 执行并等待，call-timeout 为零时使用 stream-max-duration 上限。底层 executor.call 在关闭超时时仍保留调用线程行为。Runtime 同步与流式注册表查询均单独受 stream-idle-timeout 限制。关联数据显式传递，不依赖 ThreadLocal。

## 调用方迁移

平台 demo/sample、learning 天气与 RAG 测试、Lingclaw 主聊天/子 Agent/回归评测/Skills 修复均已同步迁移。learning 使用 weather 定义、统一请求 helper 和 toolContextFactory，预算每次订阅独立。Lingclaw 保留自己的数据库注册表、原生 Prompt/记忆/工具授权和 SSE 协议。

## 验证

| 范围 | 命令 | 结果 |
| --- | --- | --- |
| 平台全模块 | mvn -o -B -ntp install | 192 项通过：demo 177、web 15；含格式校验 |
| 最后导入整理 | mvn -o -B -ntp install -DskipTests | 编译、打包及格式校验通过，未重复运行行为测试 |
| learning | mvn -o -B -ntp verify | 40 项通过、1 项 live 跳过；JAR 打包通过 |
| Lingclaw admin | mvn -o -B -ntp -pl lingclaw-app -am test | 149 项通过、1 项 live 跳过；完整应用 reactor 成功 |

新增回归覆盖上下文工厂在注册表/选择器/工具间的一次求值及重复订阅隔离、真实原生会话记忆、绑定 ID 提前拒绝、同步/流式文本子委派，以及子记忆默认隔离和显式设置。

日志位于平台 target/api-install.log、target/api-final-compile.log，learning target/api-verify.log，以及 Lingclaw admin/target/agent-api-tests.log。本次使用本地模型协议替身及测试数据库，未重跑真实 Ollama、PostgreSQL 或 Open-Meteo 验收；天气多轮业务的既有局限仍以 learning 原验证记录为准。

本次文件运行全局 encoding_guard --check-question-runs，HTTP 集合另用 inspect_file 检查；两仓本次变更的 git diff --check 通过。未提交 Git，未修改用户已有应用配置。
