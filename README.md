# Agent Platform

基于 Spring AI 的 Java Agent 接入框架。用 `AgentDefinition` 声明 Agent，固定定义调用 `AgentClient`，多定义路由使用 `AgentRuntime`。普通会话可独立接入；公开 HTTP/SSE、持久化任务状态和 MCP 按需引入。登录、业务授权与领域流程由应用负责。

当前主线：Java 25+、Spring Boot 4.1.2、Spring AI 2.0.2、`0.2.0-SNAPSHOT`。构建和运行统一使用 JDK 25。

- [快速开始](docs/api-quickstart.md)：离线跑通入口，再按需接入会话、Web、任务和样例。
- [场景快速上手指南](docs/scenarios/README.md)：覆盖 9 大 Agent 场景的选型图、Maven 依赖、完整接入代码与验收命令。
- [架构文档](docs/architecture.md)：模块总图、执行时序、信任边界、任务恢复及 MCP。
