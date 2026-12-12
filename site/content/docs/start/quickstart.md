---
title: "快速开始"
description: "验证离线接入，再把最小 Agent 接进 Spring Boot。"
weight: 20
---

先跑离线样例，再将最小 Agent 接入自己的 Spring Boot 应用。接入优先验证框架调用与业务契约，模型解析准确率留作独立效果优化；先不需要调整模型参数。按需查看[切换大模型](#切换大模型)、[9 大场景详细上手指南](/docs/reference/scenario-matrix/)和[场景速查表](#5-按需运行示例)。模块职责和安全边界见[架构文档](/docs/architecture/request-lifecycle/)。

## 1. 验证接入

使用 JDK 25 和 Maven。在 PowerShell 中点源仓库脚本设置当前终端，再运行 `mvn -version` 确认 Maven 使用 JDK 25：

~~~powershell {tab="Windows / PowerShell" group="jdk-platform" value="windows"}
. .\scripts\use-jdk25.ps1
mvn -version
~~~

~~~bash {tab="Linux / macOS" value="unix"}
# 使用已安装的 JDK 25，确认 Maven 的 Java version 为 25
java -version
mvn -version
~~~

IDEA 的 Maven Runner JRE 也需设为同一 JDK 25。此设置只作用于当前 PowerShell 进程，不更改 Windows 全局 Java 配置。

在仓库根目录运行：

~~~powershell
mvn -B -ntp -pl agent-platform-app -am '-Dtest=SupportConversationHttpExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

这个样例不需要 API Key、模型服务或登录服务。确定性模型和本地 H2 验证同步与 SSE 共用入口、重连续聊、不同主体隔离，以及客户端不能自行选取高权限工具。

验证通过后，按业务复杂度选择[最小接入路径](/docs/reference/scenario-matrix/#接入时的最小选择与职责)：单次调用 → 单项工具/查询 → 固定多步组合；多轮/RAG、状态任务与多 Agent 按实际需求接入。每一步只提供当前需要的业务实现、参数与授权规则，不要求先完成复杂场景。

日常开发用确定性模型和受控下游验证成功、错误、隔离与恢复；真实身份/数据联调和模型理解效果分别记录。离线通过不等于真实系统联调通过，模型效果暂时不足也不阻塞框架和业务 API 的后续开发。

要体验浏览器里的订票流程，按 [demo 启动步骤](/docs/architecture/modules/app/#%E5%90%AF%E5%8A%A8%E4%B8%8E%E8%AF%B7%E6%B1%82)启动并访问首页。页面需要本机 Ollama 或已配置模型；航空端是模拟器，身份是固定演示主体。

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

本地 Ollama 启动后运行 `ollama pull qwen3:1.7b`，在应用配置中设置 `spring.ai.ollama.base-url=http://127.0.0.1:11434` 和 `spring.ai.ollama.chat.options.model=qwen3:1.7b`。在应用自己的 `@Configuration` 类中通过 `AgentClientFactory.builder(...)` 注册 `AgentClient` Bean，平台通过 Spring Boot 自动配置装配执行器、工厂和注册表。

~~~java
@Bean
AgentClient helpAgent(AgentClientFactory factory, ChatClient.Builder builder) {
    return factory.builder("help", builder)
        .system("你是帮助助手")
        .build();
}
~~~

工厂会自动克隆传入的 `ChatClient.Builder`，业务无需手动调用 `builder.clone()`；只有 `ChatModel` 时也可直接调用 `factory.builder("help", chatModel)`。这段示例的平台类型位于 `quick.start.boot.agentplatform.springai`，`ChatClient` 来自 `org.springframework.ai.chat.client`。应用服务直接注入 `AgentClient`（多助手时指定限定符、标注 `@Primary` 或使用 `AgentRuntime`）并发起调用。

~~~java
var request = AgentRequest.of("请介绍你能提供什么帮助");
var answer = agent.answer(request);
~~~

| 需求 | 入口 |
| --- | --- |
| 文本问答 | `answer` / `answerStream` |
| 原生响应、元数据或用量 | `chatResponse` / `chatResponseStream` |
| 结构化结果 | `entity(request, Summary.class)`；严格协议用 `entity(request, converter)` 在托管生命周期内解析原始输出，应用校验字段，不自动重跑 |
| 视觉输入 | `request.withImage(bytes)`；PNG/JPEG，启用上下文预算时另配多模态估算器 |

普通 DTO 转换不等于严格 JSON 协议校验；缺字段、重复键或类型等约束需要显式转换器验证，见 [MDS 示例](/docs/reference/proposal-design/)。

### 业务 Agent 请求路由

需要将同一入口的请求分派到不同 Agent 时，注入 `AgentRuntime` 并提供一个 `AgentRoutePolicy` Bean。默认策略保持请求中的 `agentId` 不变；自定义策略在注册表查找前执行，可使用服务端分类器和已校验的请求上下文。下例 `SupportRequestClassifier` 由应用提供；自然语言分类应由模型完成，无法确定时澄清或拒绝，不用原文关键词兜底，也不因路由自动扩大权限。示例只展示分类结果明确时的分派：

~~~java
@Bean
AgentRoutePolicy supportRoutingPolicy(SupportRequestClassifier classifier) {
    return request -> {
        if (!"support".equals(request.metadata().agentId())) {
            return request.metadata().agentId();
        }
        return classifier.isOutOfScope(request.message()) ? "general-help" : "support";
    };
}
~~~

`SupportRequestClassifier` 是应用自己的分类服务；`support` 和 `general-help` 都必须注册为 `AgentClient` Bean（或注册到 `AgentRegistry`）。该策略用于**调用前的请求分类/兜底分派**，不会在一次业务 Agent 返回 `BLOCKED` 或缺少证据后自动重试另一个 Agent。路由选择不等于权限判断：每个目标 Agent 的工具集合及其服务端鉴权仍必须独立配置。固定注入 `AgentClient` 的调用不会经过 `AgentRuntime` 路由。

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
AgentClient helpFast(AgentClientFactory factory, ChatClient.Builder builder) {
    return factory.builder("help-fast", builder)
        .system("你是帮助助手")
        .options(OllamaChatOptions.builder().model("qwen3:1.7b"))
        .build();
}

@Bean
AgentClient helpDetailed(AgentClientFactory factory, ChatClient.Builder builder) {
    return factory.builder("help-detailed", builder)
        .system("你是帮助助手")
        .options(OllamaChatOptions.builder().model("qwen3:4b"))
        .build();
}
~~~

~~~java
String agentId = useDetailedModel ? "help-detailed" : "help-fast";
var answer = runtime.answer(AgentRequest.builder(message).agentId(agentId).build());
~~~

多个助手可以各自注入指定的厂商 `ChatModel`，直接交给 `factory.builder(id, chatModel)` 构建；如需更多原生 `ChatClient.Builder` 能力（如自定义模板渲染器），可通过 `.nativeBuilder(...)` 访问隔离副本。上面的 `spring.ai.model.chat` 选择一个自动配置的聊天模型，同时接入多个厂商时由应用显式装配其他模型实例并用限定符绑定。超时或失败由调用方处理，如需降级，由应用决定允许重试或切换的场景。

换模型后，用真实输入复验所用的流式响应、结构化输出、工具调用和视觉能力，并按目标模型校准上下文窗口与 Token 估算。MDS 样例通过 `MDS_OLLAMA_MODEL` 切换 Ollama 模型，同时核对 `MDS_PLANNER_CONTEXT_WINDOW`。RAG 的 embedding 模型独立配置，更换 embedding 时需按新模型重新生成索引向量。

## 3. 安全交付与普通多轮会话

HTTP/SSE 应用按需引入 `org.dw:quick-start-boot-web:0.2.0-SNAPSHOT`，并配置所用的 Spring Web starter。交付配置见 [Web 模块](/docs/architecture/modules/web/#%E9%BB%98%E8%AE%A4%E6%8E%A5%E5%85%A5)。

~~~java
// 同步 Controller：只交付公开字段，不直接返回内部 Answer。
return AgentPublicAnswer.from(agent.answer(request));

// 流式 Controller：声明 text/event-stream。
return sse.adapt(agent.answerStream(request));
~~~

标准错误映射由应用显式注册 `AgentHttpExceptionHandler` 子类或自行实现。自定义 SSE mapper 也应白名单投影；默认响应不要直接返回工具参数、工具结果或内部 evidence。

普通登录会话可以先用 Spring AI 的 `MessageWindowChatMemory`。在配置类中注册一个共享 `AgentConversations` 实例，构建 `AgentClient` 时通过 `.apply(conversations.memory())` 挂载记忆，每轮调用复用同一个对象的 `request(...)`。需要跨进程续聊时，为 `ChatMemory` 配置持久化的 `ChatMemoryRepository`。

~~~java
@Bean
AgentConversations supportConversations() {
    var memory = MessageWindowChatMemory.builder().maxMessages(20).build();
    return new AgentConversations("support", memory);
}

@Bean
AgentClient supportAgent(AgentClientFactory factory, ChatClient.Builder builder,
        AgentConversations conversations) {
    return factory.builder("support", builder)
        .system("你是客服助手")
        .apply(conversations.memory())
        .build();
}
~~~

`MessageWindowChatMemory` 来自 `org.springframework.ai.chat.memory`。在服务端根据已认证身份和已授权会话构造 `Key`，同一会话的追问复用原来的 ID。

~~~java
var key = new AgentConversations.Key(tenantId, subjectId, conversationId);
var request = conversations.request(key, message, trustedToolContext);
return AgentPublicAnswer.from(supportAgent.answer(request));
~~~

不需要按权限选工具时省略 `trustedToolContext`。该上下文由应用计算，不取客户端自报字段。构建期已通过 `conversations.memory()` 挂载唯一记忆 Advisor，不可再叠加其他 `MemoryAdvisor` 或手动覆写 `ChatMemory.CONVERSATION_ID`；记忆的存储、保留、删除与完整消息历史由应用决定。

## 4. 有业务状态时再接任务模块

任务状态、确认及恢复按需引入 `org.dw:quick-start-boot-agent-task-state:0.2.0-SNAPSHOT`。

配置时共享 `TaskAgentSupport.of(store, projection)`，通过 `factory.builder(id, builder).context(budgetAdvisor, support.stateSource()).build()` 接入逐轮状态投影；每次请求只传由服务端认证并授权的 `TaskKey`：

~~~java
var request = support.request(authorizedTaskKey, conversationId, message);
return sse.adapt(agent.answerStream(request));
~~~

明确的 DTO 补丁用 `directTool`；自然语言字段提议需要证据和澄清时用 `proposalTool`。需要持久等待再引入 `TaskRunStore`：客户端提交快照里的当前 `interactionId`；收到 `INTERACTION_STALE` 时刷新快照、保留草稿，不自动重发。

Legal 与 Booking 都使用 `TaskRunStreamSupport` 统一认领、排空工具与提交事件批次。装配时提供实例 ID 和租约时长，执行入口接收完整执行信号：

~~~java
var streams = new TaskRunStreamSupport<>(runs, instanceId, Duration.ofSeconds(30));
return streams.resumeInput(key, interactionId, nextState, eventType, eventPayload,
        claimed -> TaskRunStreamSupport.ManagedExecution.from(agent.streamExecution(request)),
        completionDecision, terminationPolicy);
~~~

成功与中断回调只返回业务状态和事件决定，框架在同步工具退出后提交；断连清理中的 JDBC 在弹性线程池运行。工具退出信号不表示远端交易已回滚。完整路径见 [BookingAssistantService](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java)。

## 5. 按需运行示例

按业务所需的数据与执行行为选择组件。后面的样例表提供配置、启动或测试入口。需要从源码安装可选模块时，把第 2 节安装命令的 `-pl` 参数替换为对应模块目录，也可省略 `-pl` 与 `-am` 安装整个仓库。

| 场景 | 详细上手指南 | 接入要点与首次验证 |
| --- | --- | --- |
| 单轮文本、结构化输出与多模态 | [场景 01](/docs/scenarios/01-basic-structured-multimodal/) | 按[第 2 节](#2-接入-spring-boot-应用)注册定义并注入 Client；`entity` 提取 DTO 并校验字段，`withImage` 传 PNG/JPEG。 |
| HTTP 与 SSE 安全交付 | [场景 02](/docs/scenarios/02-http-sse-delivery/) | 引入 Web 模块，使用 `AgentPublicAnswer` 和 `AgentSseSupport`，配置 `AgentHttpExceptionHandler` 或自定义白名单 mapper。 |
| 本地工具或已有 HTTP 服务 | [场景 03](/docs/scenarios/03-local-and-http-tools/) | 用 `@Tool` + `ToolCallbacks.from` 封装本地/REST 工具，用 `AgentToolGroupRegistry` 和 `GuardedToolCallback` 限制工具与输出边界。 |
| 普通多轮记忆与持久化聊天历史 | [场景 04](/docs/scenarios/04-conversations-and-history/) | 轻量记忆用 `AgentConversations` 和 `ChatMemory`。持久化文本历史与轮次提交用 [ConversationSupport](/docs/concepts/conversations/)。 |
| RAG 知识问答与可控知识发布 | [场景 05](/docs/scenarios/05-rag-knowledge-qa/) | 用 `AgentRag.grounded/cited/augmented` 组合授权检索与编号引用，配合 `ContextBudgetAdvisor.textTokens(...)` 与 pgvector 版本发布。 |
| 实时业务只读查询与组合查询 | [场景 06](/docs/scenarios/06-readonly-business-query/) | `OidcBusinessSessions` + `BusinessQueryCatalog` + `BusinessQueryPlanExecutor` 白名单调度，返回 `AgentQueryResult`。 |
| 领域状态、审批和断连恢复 | [场景 07](/docs/scenarios/07-task-state-approval-recovery/) | `TaskAgentSupport` + `directTool`/`proposalTool` + `TaskRunStore` + `TaskOperationExecutor`，按需选 Legal 或 Booking 恢复模式。 |
| 多 Agent 委派与有界并行编排 | [场景 08](/docs/scenarios/08-multi-agent-delegation/) | 通过 `AgentDelegationTool` 声明白名单，用 `callAgent`/`callAgents` 与 `AgentExecutionScope`/`BoundedExecutionLoop` 控制预算。 |
| 接入 MCP 服务或构建 MCP 适配 | [场景 09](/docs/scenarios/09-mcp-client-and-adapter/) | 客户端用 `McpAgentTools.prepare` + `McpTokenResolver`；服务端用 `quick-start-boot-mcp-adapter` 暴露受控业务能力。 |

### 框架 Demo 与业务 Agent

| 场景 | 示例入口 |
| --- | --- |
| Agent 文本、SSE、原生响应、工具治理、准备和委派 | [框架能力 demo](/docs/architecture/modules/app/) |
| 订票状态、人工确认、回执和重连恢复 | [Booking Agent](/docs/samples/booking-agent/) |
| 退款政策检索和排障工具按需查询 | [Customer Support Agent](/docs/samples/customer-support-agent/) |
| 案件状态、法规检索和审阅交互 | [Legal Agent](/docs/samples/legal-agent/) |
| MaxKey SSO、真实 MDS 流程/设备查询和跨接口组合查询 | [MDS 助手接入说明](/docs/concepts/identity/#按业务能力接入只读查询)、[能力扩展范式](/docs/reference/mds-capabilities/)、[MDS 助手启动类](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) |

### MDS 助手观测

MDS 助手将查询审计写入公共 PostgreSQL 的 `quick_ai_local.mds_audit`，与会话、知识库共用 `spring.datasource.url/username/password`。连接配置、初始化和 schema 边界统一见[数据库管理](/docs/reference/database/)；原 `MDS_AUDIT_JDBC_URL` 及独立审计库凭据入口已退役。审计记录包含 request ID、MDS 账号、planner 意图、能力、结果状态、数据来源、数量、耗时和错误码，不包含问题正文、模型输出或业务数据行。保留期限和审计访问权限由部署及业务方确定。

Prometheus 指标端点为 `http://127.0.0.1:9095/actuator/prometheus`，health 端点为 `http://127.0.0.1:9095/actuator/health`。管理服务默认绑定 `127.0.0.1`，可通过 `MDS_MANAGEMENT_BIND` 和 `MDS_MANAGEMENT_PORT` 配置。只暴露 health 与 Prometheus 指标，health 不返回组件明细；若监控系统位于其他主机，应由部署侧提供受控网络入口。

框架执行指标通过 `AgentExecutionMetrics` 提供通用 recorder，默认不保存正文。检测到 `MeterRegistry` 时自动使用 Micrometer 适配，记录执行耗时、结果状态、工具调用量和已知 token。provider 未返回 usage 时计入 unknown，不能据此估算账单；业务应用决定能力标签、告警阈值、价格和预算口径。

审计和指标落库/记录失败不会改变业务查询响应。实现、测试和字段边界见[身份与查询结果模块说明](/docs/concepts/identity/)；通用查询观察接口的条件和状态见[TODO 跟踪文档](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md)。

MDS 业务查询须在 mds.query-capabilities 中显式为映射账号授予能力 ID，未配置默认拒绝；当前无服务端分页保障的全局查询已关闭。模型提案必须显式携带 scope，参见[提案协议与授权配置](/docs/reference/proposal-design/)。MDS 助手已经实现基于 MaxKey OIDC 身份隔离的持久会话，规则、接口和验收范围见[MDS 助手能力指南](/docs/reference/mds-capabilities/)。追问 planner 从数据库直接读取最近 10 个完整轮次，历史读取仍返回保留期内的完整历史。可通过 `MDS_PLANNER_CONTEXT_WINDOW` 设置 planner 上下文窗口，默认值为 8192，系统预留 384 个输出 Token 和 512 个安全余量，估算超预算时在调用模型前停止本次规划。MDS 另提供由 `mds.knowledge.enabled=true` 开启的可选 PG 知识问答接线，MDS 配置与身份边界见[能力指南](/docs/reference/mds-capabilities/#可选知识问答)，仓库依赖与事务约束见下方[知识发布接入](#可选postgresql-版本化知识发布)。MDS 与框架事项的状态及部署联调缺口见[TODO 跟踪文档](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md)。

### 能力与系统接入样例

| 场景 | 示例入口 |
| --- | --- |
| 持久会话、RAG、pgvector 资料发布和结构化交接 | [Context RAG](/docs/samples/context-rag/) |
| Spring AI 原生本地业务工具 | [Local sample](/docs/samples/local-sample/) |
| 既有 HTTP 业务系统的工具适配 | [Remote sample](/docs/samples/remote-sample/) |
| Agent 连接既有 MCP 服务 | [MCP client](/docs/architecture/modules/mcp-client/) |
| 普通 RuoYi 服务通过独立 MCP adapter 提供业务能力 | [RuoYi MCP sample](/docs/samples/ruoyi-mcp-adapter/)、[MCP adapter 模块](/docs/architecture/modules/mcp-adapter/) |

MDS 公共身份与查询模块的依赖、代码接线和业务/框架职责边界见[身份与查询结果模块说明](/docs/concepts/identity/)。

### 可选：PostgreSQL 版本化知识发布

需要持久化知识快照、验证后发布和租户/主体隔离检索时，引入 `org.dw:quick-start-boot-agent-knowledge-pgvector:0.2.0-SNAPSHOT`；普通 RAG 的内存或自有检索不需要此模块。从源码安装：

~~~powershell
mvn -B -ntp -pl agent-platform-knowledge-pgvector -am install -DskipTests
~~~

应用增加依赖，并保留所选模型 starter 和自身 DataSource 配置：

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-agent-knowledge-pgvector</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.postgresql</groupId>
  <artifactId>postgresql</artifactId>
  <scope>runtime</scope>
</dependency>
~~~

1. 从应用同一份模型配置取得 EmbeddingModel、维度和 embeddingProfile；使用 `PgVectorKnowledgeSchema.renderSql(...)` 生成 DDL，经迁移工具在目标 schema 执行，再构造仓库。仓库不会自动建表；新 schema 也由迁移准备。
2. 将解析/分块结果封装为 `KnowledgeSource / KnowledgeChunk`，先 `stage`，验证通过后单独 `publish`。首次发布的 expectedVersion 为 null，后续传入预期旧版本进行 CAS；失败不自动重试。
3. 由可信认证上下文构造非空 tenant/subject 的 `Reader`，调用 `retrieve`；不要接受请求或模型提供的身份/filter。source 的 subject=null 仍表示租户公开资料。

`stage / publish / retrieve` 必须在外层事务和 Spring 同步作用域之外调用；远程 embedding 不占用数据库事务。仅支持 NONE/HNSW，`hnswEfSearch=0` 不设置，`1..1000` 合法，其他值在 Options 构造时抛出 IllegalArgumentException。已有发布版本仍可读，旧指纹版本重新 stage 请改用新版本号，不默认清库。

最小 Java 调用与配置默认值见[模块 README](/docs/architecture/modules/knowledge-pgvector/)，可运行 CLI 和测试库命令见 [Context RAG](/docs/samples/context-rag/#导入发布与问答)。MDS 沿用 `mds.knowledge.hnsw-ef-search` / `MDS_KNOWLEDGE_HNSW_EF_SEARCH`，默认 100；Context RAG 固定 NONE。以上均为可选接入，不改变现有 Agent/SSE 默认装配。

仓库全量验收（前端测试需要 Node.js）：

~~~powershell
mvn -B -ntp '-Djava.io.tmpdir=target/junit-tmp' verify
node --test agent-platform-app/src/test/js/booking-replay.test.cjs
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

依赖已缓存时 Maven 可加 `-o`。不启用 RuoYi 实机环境时相关测试按条件跳过；测试报告在各模块 `target/surefire-reports/`。
