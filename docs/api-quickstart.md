# Agent 快速开始

先跑离线样例，再将最小 Agent 接入自己的 Spring Boot 应用。按需查看[切换大模型](#切换大模型)和[场景接入步骤](#5-按需运行示例)。模块职责和安全边界见[架构文档](architecture.md)。

## 1. 验证接入

使用 JDK 25 和 Maven。在 PowerShell 中点源仓库脚本设置当前终端，再运行 `mvn -version` 确认 Maven 使用 JDK 25：

~~~powershell
. .\scripts\use-jdk25.ps1
~~~

IDEA 的 Maven Runner JRE 也需设为同一 JDK 25。此设置只作用于当前 PowerShell 进程，不更改 Windows 全局 Java 配置。

在仓库根目录运行：

~~~powershell
mvn -B -ntp -pl agent-platform-app -am '-Dtest=SupportConversationHttpExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

这个样例不需要 API Key、模型服务或登录服务。确定性模型和本地 H2 验证同步与 SSE 共用入口、重连续聊、不同主体隔离，以及客户端不能自行选取高权限工具。

要体验浏览器里的订票流程，按 [demo 启动步骤](../agent-platform-app/README.md#启动与请求)启动并访问首页。页面需要本机 Ollama 或已配置模型；航空端是模拟器，身份是固定演示主体。

## 2. 接入 Spring Boot 应用

在平台仓库根目录运行 `mvn -B -ntp -pl agent-platform-spring-ai -am -DskipTests install`，将核心制品安装到本地 Maven 仓库。接入应用使用 JDK 25、Spring Boot 4.1.2 和 Jackson 3 配置。以 Ollama 为例，在应用 POM 的 `dependencies` 中添加以下两项，模型 starter 版本由 Spring AI `2.0.2` BOM 或显式版本管理。

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-spring-ai</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-model-ollama</artifactId>
  <version>2.0.2</version>
</dependency>
~~~

本地 Ollama 启动后运行 `ollama pull qwen3:1.7b`，在应用配置中设置 `spring.ai.ollama.base-url=http://127.0.0.1:11434` 和 `spring.ai.ollama.chat.options.model=qwen3:1.7b`。在应用自己的 `@Configuration` 类中注册定义，平台通过 Spring Boot 自动配置装配执行器和客户端。

~~~java
@Bean
AgentDefinition helpAgent(ChatClient.Builder builder) {
    return AgentDefinition.builder("help", builder.defaultSystem("你是帮助助手").build()).build();
}
~~~

这段示例的平台类型位于 `quick.start.boot.agentplatform.springai`，`ChatClient` 来自 `org.springframework.ai.chat.client`。定义唯一或有 `@Primary` 时，可在应用服务中注入 `AgentClient` 并发起调用。

~~~java
var request = AgentRequest.of("请介绍你能提供什么帮助");
var answer = agent.answer(request);
~~~

| 需求 | 入口 |
| --- | --- |
| 文本问答 | `answer` / `answerStream` |
| 原生响应、元数据或用量 | `chatResponse` / `chatResponseStream` |
| 结构化结果 | `entity(request, Summary.class)`；应用校验字段，不自动重跑 |
| 视觉输入 | `request.withImage(bytes)`；PNG/JPEG，启用上下文预算时另配多模态估算器 |

### 切换大模型

**同一厂商换模型。** 以 Ollama 为例，先在模型服务主机执行 `ollama pull qwen3:4b`，在应用启动环境设置 `SPRING_AI_OLLAMA_CHAT_OPTIONS_MODEL=qwen3:4b` 或更新 `spring.ai.ollama.chat.options.model`，重启应用后发一次问答。若定义或请求显式指定了模型，也要更新对应的 options。

**换厂商。** 例如从 Ollama 切到 OpenAI，将模型依赖替换为 `org.springframework.ai:spring-ai-starter-model-openai:2.0.2`，通过运行环境注入 `OPENAI_API_KEY`，在 `application.yml` 配置聊天模型并重启。使用第 2 节的通用 `ChatClient.Builder` 接线即可继续调用 `help`。业务定义若使用了 Ollama 专用 options，需改用目标厂商的 options。

~~~yaml
spring:
  ai:
    model:
      chat: openai
    openai:
      api-key: ${OPENAI_API_KEY}
      chat:
        options:
          model: gpt-4o-mini
~~~

**运行时按请求选模型。** 在 Ollama 应用中替换原来的 `helpAgent` Bean，分别绑定两个已下载的模型。业务代码根据场景和数据权限选择已注册的 Agent ID，`AgentRuntime` 负责执行对应定义。

~~~java
import org.springframework.ai.ollama.api.OllamaChatOptions;
~~~

~~~java
@Bean
AgentDefinition helpFast(ChatClient.Builder builder) {
    return AgentDefinition.builder("help-fast", builder.defaultSystem("你是帮助助手")
        .defaultOptions(OllamaChatOptions.builder().model("qwen3:1.7b")).build()).build();
}

@Bean
AgentDefinition helpDetailed(ChatClient.Builder builder) {
    return AgentDefinition.builder("help-detailed", builder.defaultSystem("你是帮助助手")
        .defaultOptions(OllamaChatOptions.builder().model("qwen3:4b")).build()).build();
}
~~~

~~~java
String agentId = useDetailedModel ? "help-detailed" : "help-fast";
var answer = runtime.answer(AgentRequest.builder(message).agentId(agentId).build());
~~~

多个定义可以各自注入指定的厂商 `ChatModel`，用 `ChatClient.builder(chatModel)` 构造客户端。上面的 `spring.ai.model.chat` 选择一个自动配置的聊天模型，同时接入多个厂商时由应用显式装配其他模型实例并用限定符绑定。固定调用也可用 `AgentClientFactory.create(definition)`。超时或失败由调用方处理，如需降级，由应用决定允许重试或切换的场景。

换模型后，用真实输入复验所用的流式响应、结构化输出、工具调用和视觉能力，并按目标模型校准上下文窗口与 Token 估算。MDS 样例通过 `MDS_OLLAMA_MODEL` 切换 Ollama 模型，同时核对 `MDS_PLANNER_CONTEXT_WINDOW`。RAG 的 embedding 模型独立配置，更换 embedding 时需按新模型重新生成索引向量。

## 3. 安全交付与普通多轮会话

HTTP/SSE 应用按需引入 `org.dw:quick-start-boot-web:0.2.0-SNAPSHOT`，并配置所用的 Spring Web starter。交付配置见 [Web 模块](../agent-platform-web/README.md#默认接入)。

~~~java
// 同步 Controller：只交付公开字段，不直接返回内部 Answer。
return AgentPublicAnswer.from(agent.answer(request));

// 流式 Controller：声明 text/event-stream。
return sse.adapt(agent.answerStream(request));
~~~

标准错误映射由应用显式注册 `AgentHttpExceptionHandler` 子类或自行实现。自定义 SSE mapper 也应白名单投影；默认响应不要直接返回工具参数、工具结果或内部 evidence。

普通登录会话可以先用 Spring AI 的 `MessageWindowChatMemory`。在配置类中注册一个共享实例，窗口大小按业务需要设置。需要跨进程续聊时，为它配置持久化的 `ChatMemoryRepository`。

~~~java
@Bean
AgentConversations supportConversations() {
    var memory = MessageWindowChatMemory.builder().maxMessages(20).build();
    return new AgentConversations("support", memory);
}
~~~

`MessageWindowChatMemory` 来自 `org.springframework.ai.chat.memory`。在服务端根据已认证身份和已授权会话构造 `Key`，同一会话的追问复用原来的 ID。

~~~java
var key = new AgentConversations.Key(tenantId, subjectId, conversationId);
var request = conversations.request(key, message, trustedToolContext);
return AgentPublicAnswer.from(agent.answer(request));
~~~

不需要按权限选工具时省略 `trustedToolContext`。该上下文由应用计算，不取客户端自报字段。不要重复安装记忆 Advisor；记忆的存储、保留、删除与完整消息历史由应用决定。

## 4. 有业务状态时再接任务模块

任务状态、确认及恢复按需引入 `org.dw:quick-start-boot-agent-task-state:0.2.0-SNAPSHOT`。

配置时共享 `TaskAgentSupport.of(store, projection)`，用 `support.configure(builder, budgetAdvisor)` 接入逐轮状态投影；每次请求只传由服务端认证并授权的 `TaskKey`：

~~~java
var request = support.request(authorizedTaskKey, conversationId, message);
return sse.adapt(agent.answerStream(request));
~~~

明确的 DTO 补丁用 `directTool`；自然语言字段提议需要证据和澄清时用 `proposalTool`。需要持久等待再引入 `TaskRunStore`：客户端提交快照里的当前 `interactionId`；收到 `INTERACTION_STALE` 时刷新快照、保留草稿，不自动重发。

正常完成只需一次状态与事件提交时，可参照 Legal 的 `TaskRunStreamSupport`。Booking 需要两条领域事件和自定义恢复，使用 `TaskRunLifecycle` 与受管同步工具退出信号：

~~~java
var execution = agent.streamExecution(request);
var events = execution.events();            // 交给 SSE，仅允许订阅一次
var toolsDrained = execution.toolsDrained(); // 独立观察，不启动执行
~~~

断连后也要收尾时，将业务写回接在退出信号之后，写回订阅独立于 SSE，阻塞 JDBC 另行调度。不要把退出信号当作远端交易已回滚。完整路径见 [BookingAssistantService](../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java)。

## 5. 按需运行示例

按业务所需的数据与执行行为选择组件。后面的样例表提供配置、启动或测试入口。需要从源码安装可选模块时，把第 2 节安装命令的 `-pl` 参数替换为对应模块目录，也可省略 `-pl` 与 `-am` 安装整个仓库。

| 场景 | 接入步骤 | 首次验证 |
| --- | --- | --- |
| 单轮文本或结构化响应 | 按[第 2 节](#2-接入-spring-boot-应用)注册定义并注入 Client。结构化输出传入应用的 DTO 类型并校验返回字段。 | 问一个固定问题，检查正文或 DTO，另测格式不符时的错误处理。 |
| HTTP 与 SSE | 按[第 3 节](#3-安全交付与普通多轮会话)引入 Web 模块。Controller 分别使用公开结果投影和 SSE 适配器，由应用接线认证与异常映射。 | 对同一个输入检查公开字段、SSE 完成事件和失败响应。 |
| 本地工具或已有 HTTP 服务 | 用 `@Tool` 封装业务方法或 `RestClient` 调用，借助 `ToolCallbacks.from(...)` 构造 `ToolCallbackProvider` 后通过 `.tools(...)` 绑定到定义。按身份选工具用 `.toolResolver(...)` 和服务端可信上下文，业务服务执行实际权限与参数校验。 | 检查工具返回值及无权主体的处理。参考 [本地工具](../samples/local-sample/README.md)与 [HTTP 适配](../samples/remote-sample/README.md)。 |
| 接入现有 MCP 服务 | 引入 `quick-start-boot-agent-mcp-client`，配置连接和工具清单，实现 `McpTokenResolver`，定义绑定 `mcp::resolve`，认证后在请求中设置可信主体并调用 `.prepare(mcp.prepare("business"))`。 | 以已认证主体调用允许的工具，检查缺少授权时的响应。见 [MCP 配置与装配](../agent-platform-mcp-client/README.md#配置与装配)。 |
| 普通多轮记忆 | 按[第 3 节](#3-安全交付与普通多轮会话)配置 Spring AI `ChatMemory`，用 `AgentConversations` 和服务端授权后的会话键创建请求。 | 同一会话追问成功，另一主体的会话独立。 |
| 完整聊天历史与删除 | 在应用存储中按 owner 和会话读取历史及 revision，按需通过 `AgentRequest.prepare(...)` 装配追问窗口。查询成功后按版本原子提交问答。应用提供历史、删除和过期清理入口。 | 检查重启恢复、主体隔离、删除和并发冲突。见 [Context RAG 会话边界](../samples/context-rag/README.md#会话边界)和 [MDS 多轮会话](mds-assistant-capability-guide.md#多轮会话)。 |
| 从已授权资料回答 | 引入 `spring-ai-rag`，为定义的 ChatClient 安装 RAG Advisor。应用的检索器按可信身份过滤资料，使用 `RetrievalEvidenceQueryAugmenter` 记录实际交给查询增强器的来源，并将可公开的引用返回给用户。 | 用有权、无权和无命中文档的请求检查返回及来源。见 [客服样例](../samples/customer-support-agent/README.md)。 |
| 查询实时业务数据 | 注册 `BusinessQueryCatalog` 的能力 ID、参数约束和 handler，用 `entity` 输出查询提案。服务端校验能力和参数后，以当前身份执行领域查询并投影结果。 | 检查已支持、缺参以及越权查询。见 [只读查询接入](identity-and-query-result.md#按业务能力接入只读查询)。 |
| 领域状态、审批和恢复 | 按[第 4 节](#4-有业务状态时再接任务模块)配置 `TaskStateStore`、领域状态投影和工具。需要持久等待时配置 `TaskRunStore`，用当前 `interactionId` 提交审批或继续。 | 检查版本冲突、过期确认和断连后恢复。见 [Booking](../samples/booking-agent/README.md)与 [Legal](../samples/legal-agent/README.md)。 |
| 多 Agent 委派 | 注册各子 Agent 的定义，由应用设定可委派目标和执行限额，通过 `AgentRuntime` 发起父执行，再在受管上下文调用子 Agent。 | 检查允许目标、禁止目标和子调用失败。见 [结构化交接样例](../samples/context-rag/README.md#编排边界)。 |

### 框架 Demo 与业务 Agent

| 场景 | 示例入口 |
| --- | --- |
| Agent 文本、SSE、原生响应、工具治理、准备和委派 | [框架能力 demo](../agent-platform-app/README.md) |
| 订票状态、人工确认、回执和重连恢复 | [Booking Agent](../samples/booking-agent/README.md) |
| 退款政策检索和排障工具按需查询 | [Customer Support Agent](../samples/customer-support-agent/README.md) |
| 案件状态、法规检索和审阅交互 | [Legal Agent](../samples/legal-agent/README.md) |
| MaxKey SSO、真实 MDS 流程/设备查询和跨接口组合查询 | [MDS 助手接入说明](identity-and-query-result.md#按业务能力接入只读查询)、[能力扩展范式](mds-assistant-capability-guide.md)、[MDS 助手启动类](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) |

### MDS 助手观测

MDS 助手将查询审计写入本地 H2 文件 `target/mds-assistant-audit`。部署时可设置 `MDS_AUDIT_JDBC_URL`、`MDS_AUDIT_DB_USERNAME` 和 `MDS_AUDIT_DB_PASSWORD` 指向批准使用的审计库。审计记录包含 request ID、MDS 账号、planner 意图、能力、结果状态、数据来源、数量、耗时和错误码，不包含问题正文、模型输出或业务数据行。保留期限和审计访问权限由部署及业务方确定。

Prometheus 指标端点为 `http://127.0.0.1:9095/actuator/prometheus`，health 端点为 `http://127.0.0.1:9095/actuator/health`。管理服务默认绑定 `127.0.0.1`，可通过 `MDS_MANAGEMENT_BIND` 和 `MDS_MANAGEMENT_PORT` 配置。只暴露 health 与 Prometheus 指标，health 不返回组件明细；若监控系统位于其他主机，应由部署侧提供受控网络入口。

框架执行指标通过 `AgentExecutionMetrics` 提供通用 recorder，默认不保存正文。检测到 `MeterRegistry` 时自动使用 Micrometer 适配，记录执行耗时、结果状态、工具调用量和已知 token。provider 未返回 usage 时计入 unknown，不能据此估算账单；业务应用决定能力标签、告警阈值、价格和预算口径。

审计和指标落库/记录失败不会改变业务查询响应。实现、测试和字段边界见[身份与查询结果模块说明](identity-and-query-result.md)；通用查询观察接口的条件和状态见[TODO 跟踪文档](todo.md)。

MDS 助手已经实现基于 MaxKey OIDC 身份隔离的持久会话，规则、接口和验收范围见[MDS 助手能力指南](mds-assistant-capability-guide.md)。追问 planner 从数据库直接读取最近 10 个完整轮次，历史读取仍返回保留期内的完整历史。可通过 `MDS_PLANNER_CONTEXT_WINDOW` 设置 planner 上下文窗口，默认值为 8192，系统预留 96 个输出 Token 和 512 个安全余量，估算超预算时在调用模型前停止本次规划。RAG 接入继续暂缓。MDS 与框架事项的状态及部署联调缺口见[TODO 跟踪文档](todo.md)。

### 能力与系统接入样例

| 场景 | 示例入口 |
| --- | --- |
| 持久会话、RAG、pgvector 资料发布和结构化交接 | [Context RAG](../samples/context-rag/README.md) |
| Spring AI 原生本地业务工具 | [Local sample](../samples/local-sample/README.md) |
| 既有 HTTP 业务系统的工具适配 | [Remote sample](../samples/remote-sample/README.md) |
| Agent 连接既有 MCP 服务 | [MCP client](../agent-platform-mcp-client/README.md) |
| 普通 RuoYi 服务通过独立 MCP adapter 提供业务能力 | [RuoYi MCP sample](../samples/ruoyi-mcp-adapter/README.md)、[MCP adapter 模块](../agent-platform-mcp-adapter/README.md) |

MDS 公共身份与查询模块的依赖、代码接线和业务/框架职责边界见[身份与查询结果模块说明](identity-and-query-result.md)。

仓库全量验收（前端测试需要 Node.js）：

~~~powershell
mvn -B -ntp '-Djava.io.tmpdir=target/junit-tmp' verify
node --test agent-platform-app/src/test/js/booking-replay.test.cjs
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

依赖已缓存时 Maven 可加 `-o`。不启用 RuoYi 实机环境时相关测试按条件跳过；测试报告在各模块 `target/surefire-reports/`。
