# Spring Boot 4 / Spring AI 2 升级

本次只升级 `agent-platform`，不修改 Snail AI 或 RuoYi。版本来自 Maven Central 的正式发行记录，不采用 milestone、RC 或 SNAPSHOT 依赖。

| 项目 | 旧基线 | 升级分支 |
| --- | --- | --- |
| Spring Boot | 3.5.16 | 4.1.2 |
| Spring AI | 1.1.8 | 2.0.2 |
| 平台 Maven 版本 | 0.1.0-SNAPSHOT | 0.2.0-SNAPSHOT |
| Java 编译版本 | 21 | 21 |

## 分支与回退

- 本地基线 tag：`baseline/boot-3.5.16-spring-ai-1.1.8`，指向升级前的 `4d40c7d`。
- 升级开发分支：`codex/upgrade-spring-boot-4-spring-ai-2`。`master` 保持旧基线，未合并升级。
- 并行维护旧线：本地分支 `maintenance/boot-3.5`，检出目录 `D:\code\ai\agent-platform-boot3`；升级版仍在 `D:\code\ai\agent-platform`。旧版 worktree 从基线 tag 创建，当前干净，不包含升级改动。
- tag 是不可变快照；Boot 3 的后续维护在已创建的维护分支中进行。两个平台版本使用不同 Maven 坐标版本，避免本地 install 相互覆盖。
- 只在工作区干净或已保存改动后切换分支。当前仓库未配置 remote，本次不涉及远程发布。

```powershell
# 两个分支已分别检出到对应目录，直接在各自目录维护
git -C D:\code\ai\agent-platform status -sb
git -C D:\code\ai\agent-platform-boot3 status -sb
git -C D:\code\ai\agent-platform worktree list
```

## 应用需要迁移的地方

平台继续提供 `AgentDefinition`、`AgentRequest`、`AgentContextSupport` 和 `TaskAgentSupport` 组合入口。既有任务状态、RAG 证据、工具选择和执行治理没有改成另一个业务 API；使用原生 Spring AI 类型的代码需要重新编译并按新版契约调整。

1. Spring AI 1.1.8 的 ChatClient 请求 `.options(...)` 接收 `ChatOptions`，2.0.2 改为接收 `ChatOptions.Builder`；`defaultOptions(...)` 同样改为 builder。已有 options 用 `.mutate()` 构造 builder。平台的 `AgentPreparationResult.options(value)` 是平台 API，仍接收构建后的值。
2. Spring AI 2 的 options 通过 builder 创建/修改，但不要把所有 provider options 或其中的嵌套对象概括为深度不可变。平台的准备结果快照隔离及显式 copier 扩展点是平台自己的请求隔离保证。
3. 平台代码只使用推荐的 `ToolCallingAdvisor`。`ToolCallAdvisor` 在 Spring AI 2 虽仍保留但已弃用，这里只用于说明迁移背景，不在新版代码中使用。ChatClient 默认自动注册工具循环，但可通过 advisor 参数关闭，且当 advisor 链已含 `ToolAdvisor` 时不会重复注册。平台 `AgentContextSupport` 显式安装托管工具循环，以便每轮装配上下文并执行预算检查。`internalToolExecutionEnabled` 和 `toolNames` 是已移除的选项。
4. OpenAI 模型改用官方 OpenAI Java SDK；连接与模型参数放入 `OpenAiChatOptions`，通过模型 builder 的 `.options(...)` 配置。Spring AI 1.1.8 中 `streamUsage(false)` 会移除 `stream_options`；2.0.2 中显式 false 会产生 `stream_options: {"include_usage": false}`，而未设置时 2.0.2 默认请求 usage。同步请求不发送该流式字段。
5. MCP 客户端/服务端的包、配置入口及传输定制 API 随 Spring AI MCP/SDK 版本变化，例如 HTTP 请求定制使用 `httpRequestCustomizer`。这是 Java 接入 API 变化，不等于 MCP 协议语义变化。平台保留每次执行的凭据隔离、错误正文隔离和资源取消边界。
6. 新版 JDBC 聊天记忆 schema 增加 `sequence_id` 并按它排序。新版按 Spring AI 2 的 schema 使用新库；本项目不提供旧版 memory 表迁移，也不要求新版兼容旧 schema。`context-rag` 的 SQL 仅用于新库初始化。

## Jackson 与自动配置

Boot 4 默认使用 Jackson 3（`tools.jackson.*`），它与 Jackson 2 的 `ObjectMapper` / `JsonNode` 是不同类型。

- 新线的执行器、证据解析、JDBC 状态和样例统一采用 Jackson 3，移除 `spring-boot-jackson2` 与旧 jsr310 模块的显式依赖。默认执行器复用 Boot 4 的 Jackson Bean；使用旧线 Jackson 2 类型的应用需要修改 imports、通过 builder 配置 mapper，并重新编译。
- 独立的 `agent-platform-mcp-adapter` 及 RuoYi HTTP 适配使用 Boot 4 原生 Jackson 3，与新版 MCP、RestClient 保持一致。直接构造 `LocalDelegationStore` 的调用方改传 Jackson 3 ObjectMapper。
- Boot 4 拆分了自动配置和测试模块。HTTP 集成测试使用新的 TestRestTemplate 包与显式自动配置；HTTP 响应和框架测试统一使用 Jackson 3 JsonNode。Jackson 3 仍使用 `com.fasterxml.jackson.annotation` 注解包，此包名不表示依赖 Jackson 2 databind。
- 注入 `RestClient.Builder` 的 HTTP 适配应用显式引入 `spring-boot-starter-restclient`；不能继续依赖旧 Web starter 的传递装配。远程工具样例和 RuoYi 适配样例已声明该依赖。

## 与 RuoYi 的集成边界

如果 RuoYi 应用仍使用 Boot 3，不能直接混装这条升级分支的 Boot 4 / Spring Framework 7 依赖。可继续使用旧平台基线，或让升级后的 Agent / MCP 适配服务独立运行，通过 HTTP/MCP 调用 RuoYi 既有权限 API。是否升级 RuoYi 本身应作为另一个任务评估；本次没有修改它。

## 验证与版本依据

先用 `mvn -version` 确认 Maven 实际运行在 JDK 21+，再运行 `mvn -B -ntp verify`。本次操作使用进程内 JDK 22、Java release 21；没有改系统 JAVA_HOME。执行记录与验证边界见 [本次升级记录](session/2026-11-13-spring-upgrade.md)。

- [Spring Boot Maven metadata](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-parent/maven-metadata.xml)
- [Spring AI Maven metadata](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-bom/maven-metadata.xml)
- Spring AI 2.0.2 发布 POM 自身引用 Boot 4.1.2，与本分支选择一致。后续版本升级需重新核实，不能把 metadata 的 RC `latest` 当作最新正式版。
