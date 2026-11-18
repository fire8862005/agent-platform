# Booking Agent 工厂与执行器复用

## 目标

减少订票 Agent 每次回答时重复创建执行器、注册表和 Runtime，同时保留 owner、任务状态和工具上下文的请求级隔离。

## 操作日志

1. 读取 `ub-mode`、编码守卫、最新 durable task 会话记录，并用 CodeGraph 核对 `BookingAgent`、`BookingAssistantService`、`AgentClientFactory` 和 `AgentRequestExecutor` 的调用关系。
2. 先新增 owner 隔离行为测试；测试先因缺少 `BookingAgentFactory` 编译失败。
3. 新增 `BookingAgentFactory`，由应用注入 `ChatModel`、`ChatMemory`、`Clock` 和共享 `AgentClientFactory`；每次只创建 owner 绑定的 `TaskAgentSupport`、业务工具、Agent 定义和 `AgentClient`。
4. `BookingAgent` 改为直接使用 `AgentClient`，移除每次创建的 `InMemoryAgentRegistry`、`AgentRuntime` 和 `AgentRequestExecutor`；保留独立命令行样例的默认构造路径。
5. `BookingAssistantService` 改为注入工厂；demo 配置接入 Spring 自动配置提供的 `AgentClientFactory`；README 更新职责和生命周期说明。
6. 运行 booking-agent 与 demo-app 相关 reactor `verify`，booking-agent 9 项、demo-app 420 项测试通过，Spring Java Format 通过。
7. 运行 `encoding_guard --check-question-runs` 检查本轮 7 个 Java/Markdown 文件，`git diff --check` 通过。
8. 按用户指定环境运行 CRAP、Dryer、Mutator；三项均因 Java Tree-sitter grammar 下载超时未形成有效指标，日志写入 `target/task-run-quality/`，未将其报告为通过。
9. 复核用户指出的长限定名；保留 Java 包声明、跨包 import、日志分类名和必要的静态 import，清理 `BookingAgent` 及其测试中不必要的表达式级完整限定名。

## 结果

Spring 运行路径复用容器中的执行器、配置、观测和工具治理；owner 绑定对象仍按请求创建，不共享跨用户的任务上下文。独立样例仍可通过原有 `BookingAgent(Dependencies, ChatModel)` 构造器运行。
