# Agent 开发脚手架

与 `lingclaw` 同级的多模块 Agent 开发脚手架，使用 Spring Boot 3.5.16、Spring AI 1.1.8、Java 21+。目标是为新项目提供符合 Spring 范式的默认装配、工具接入、问答交付和可观测性；按需配置或覆盖 Bean，不建设独立运营平台。仓库和模块仍沿用 `agent-platform` 命名。

构建前运行 `mvn -version`，确认 Maven 实际使用 JDK 21 或以上；IDEA 的项目 SDK 与 Maven Runner JRE 可能不同。父 POM 在 `validate` 阶段用 Maven Enforcer 检查版本，JDK 17 会直接给出配置提示。Boot 父 POM 已提供 UTF-8 编码与 Java release 配置，无需重复设置 source/target；终端日志乱码也不等于源码编码错误。

模块职责：

- `agent-platform-core`：纯 Java 的执行证据与请求内轨迹，不依赖 Spring AI 或业务权限模型。
- `agent-platform-spring-ai`：Spring AI ChatClient、原生回调的证据装饰器及回答策略。
- `agent-platform-tool-local-sample`：本地 Java Bean 工具。
- `agent-platform-tool-remote-sample`：既有系统 HTTP 工具。
- `agent-platform-demo-app`：组合模块的 Spring Boot 入口，提供直接工具调用和 Agent 问答接口。

统一链路：

```text
POST /api/agent
  -> AgentChatService（本次请求独立的 EvidenceTrace 和工具回调）
  -> ChatClient（向模型发送问题与工具描述）
  -> 模型可能返回工具调用请求
  -> EvidenceToolCallback（只记录实际执行，原样透传 ToolContext）
  -> 原生 ToolCallback（Spring AI 参数绑定、方法调用及结果转换）
  -> 本地业务方法 / 远程 HTTP 客户端
  -> 记录 ToolEvidence，把结果回传模型
  -> Spring AI 自动继续模型调用，取得摘要
  -> 回答策略发布正文、来源提示和 tools 证据
```

模型决定是否调用工具；程序不假设模型一定会调用。没有成功工具证据时，严格策略替换模型正文并返回 `BLOCKED`。有成功记录时返回 `TOOL_RESULT_AVAILABLE`，表示取得了工具结果，**不表示模型的每句话都经过事实校验**。调用失败后立即结束本次问答并保留记录；已经完成的写操作不会自动回滚。

`tools` 根据实际回调执行生成，不采信模型自称“已查询”。记录包含工具名、执行渠道、参数、结果、状态、记录时间和耗时。工具级状态为 `SUCCEEDED / FAILED`；回答级 `BLOCKED` 表示回答被拦截，不代表平台做了业务权限判断。`source=TOOL_CALLBACK` 只标明记录来自回调，不能证明下游数据来自 MCP、数据库或实时系统；具体来源应由业务工具在结果中提供。

在本项目目录运行，先在另一个终端启动远程样例：

```powershell
python scripts/legacy-server.py
```

该样例绑定 `127.0.0.1:19090`，与 Agent 应用是独立进程。本地与远程工具均只提供客户 `C1001` 的**演示数据**，未连接真实企业系统。

确保本机 Ollama 正在提供 `qwen3:1.7b`，再启动应用：

```powershell
mvn test
mvn -pl agent-platform-demo-app -am install -DskipTests
mvn -f agent-platform-demo-app/pom.xml spring-boot:run
```

接口：

```text
GET http://127.0.0.1:18180/api/tools/local-customer/C1001
GET http://127.0.0.1:18180/api/tools/remote-customer/C1001
POST http://127.0.0.1:18180/api/agent
POST http://127.0.0.1:18180/api/agent/stream
{"message":"查询客户 C1001"}
```

可以通过 `OLLAMA_BASE_URL`、`OLLAMA_MODEL` 环境变量切换模型，通过 `sample.remote-base-url` 配置切换既有系统地址。IDEA 中直接运行 `AgentPlatformApplication`。

```powershell
Invoke-RestMethod http://127.0.0.1:18180/api/tools/local-customer/C1001
Invoke-RestMethod http://127.0.0.1:18180/api/tools/remote-customer/C1001
$body = @{message = '使用既有系统工具查询客户 C1001'} | ConvertTo-Json
Invoke-RestMethod http://127.0.0.1:18180/api/agent -Method Post -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

两个 GET 接口用于直接学习带证据记录的工具执行，不经过模型；POST 才经过 Spring AI 工具循环。小模型可能直接回答，此时应看到 `BLOCKED`；提示词不能保证必调工具。

GET 工具样例在业务异常时仍返回 HTTP 200 和 `FAILED` 的 `ToolEvidence`，便于直接观察失败证据；它是 demo 学习接口，不代表生产 API 的错误协议。该直接调用会生成独立的工具日志执行 ID，不与 Agent 问答生命周期 ID 建立父子关系；正式入口应通过 `AgentChatService` 获取完整 Agent executionId。

流式接口使用 Spring AI `.stream().content()`，通过 Spring MVC 异步响应发送 SSE，保留同步接口。可使用 PowerShell 的 `curl.exe` 测试，按 `Ctrl+C` 停止接收：

```powershell
curl.exe -N http://127.0.0.1:18180/api/agent/stream -H 'Content-Type: application/json' --data-raw '{"message":"C1001"}'
```

SSE 协议：

| event | data 字段 | 客户端处理 |
| --- | --- | --- |
| `start` | `notice / executionId` | 标记任务开始，保留执行 ID 便于检索日志 |
| `delta` | `text / executionId` | 追加正文；仅在本次请求已有成功工具证据后发送 |
| `complete` | `result / executionId` | 使用最终的 `answer / evidenceStatus / notice / tools / executionId` 更新展示 |
| `error` | `notice / executionId` | 模型调用在取得工具记录前失败或超时；结束等待，不视为成功 |

未取得工具证据的前置文本会被丢弃，不会先流出再撤回。没有成功工具时，直接在 `complete` 返回拦截说明。已有工具记录但后续失败时，`complete` 返回 `BLOCKED` 和实际工具记录；此前已经发送的摘要片段只能作为过程展示，客户端应使用最终结果替换。有任意工具成功仍不证明模型摘要里的每个事实正确，`delta` 也不例外。

浏览器调用该 POST 接口时使用 `fetch` 读取响应流（原生 `EventSource` 不支持 POST），停止按钮用 `AbortController.abort()`。网络断开会取消上游订阅；每 2 秒的 SSE 注释心跳帮助检测等待中的断连。取消无法保证终止模型服务器已经开始的计算或撤销已执行的业务操作，也不会生成成功的 `complete`；当前没有持久化任务记录供断线后恢复。

`agent.stream-idle-timeout` 默认 `60s`，限制模型内容流相邻信号间的等待，包含工具选择、执行和后续生成阶段；不是总运行时长。`agent.stream-max-duration` 默认 `3m`，限制一次 Agent 流程的总时长，包含模型工具选择、工具执行和后续内容生成，持续输出也不会延长它。心跳不影响这两个时钟。`spring.mvc.async.request-timeout=-1` 让容器不以默认超时提前关闭 SSE，生成流仍受上述限制控制；生成结束后的网络交付不受该生成总时长限制。

`agent.max-output-length` 默认 `32000`，按 Java `String.length()` 的 UTF-16 code unit 计数，不是 Token 数。流式计算全部模型正文片段（包括因无证据而丢弃的文本），在追加 StringBuilder 和发送 delta 前检查累计长度。超限会取消上游，保留已有工具记录并返回失败，不能将截断内容当作成功摘要；总时长超限记为 `timed_out`，长度超限记为 `failed`。已发送片段需以最终结果替换。

同步调用只在模型返回后检查正文长度，无法预防 SDK 在返回前的分配，也没有额外创建后台线程强行实现同步总超时；同步网络超时和模型 Token 上限使用所选模型客户端的原生配置。流式限制也不等于总进程内存限制：单个上游片段、框架内部缓冲、工具参数/结果与证据记录不受正文长度限制。取消不保证停止远端计算或不可中断的业务操作。

职责边界：

| 归属 | 负责内容 |
| --- | --- |
| Spring AI | `@Tool`、Schema 生成、参数绑定、原生回调、工具执行循环；MCP 接入使用官方 Client |
| 平台 | 请求内执行证据、无证据回答拦截、明确摘要来源状态、同步与 SSE 交付、等待超时与取消传播 |
| 应用入口 | 使用已有 Spring Security / Sa-Token 等认证体系；决定向本次请求暴露哪些能力，以及从可信主体提供什么上下文 |
| 业务系统及其适配器 | 租户与数据权限、字段脱敏、业务参数约束、业务成功语义、高风险操作确认与幂等；下游始终保留最终授权校验 |

平台不定义权限码、角色、租户字段、风险等级或统一确认布尔值，也不根据工具要求自动授予权限。应用可以按既有授权规则提供允许调用的工具，但这不能替代下游的数据权限检查；当前示例把所有样例工具交给模型，不演示按用户过滤。

输入 Schema 由 Spring AI 根据注解和签名生成，这不等于完整 JSON Schema 输入/输出校验。业务工具需要自行判断字段约束和返回值中的错误标记。回调正常结束只代表 `SUCCEEDED`，不证明业务操作成功或模型摘要真实。当前严格策略只检查本次请求是否有成功回调，不做逐句事实核验或问题与证据的语义匹配。

样例没有接入认证或租户系统，也没有通用脱敏、确认单、证据持久化、结果过期策略和会话记忆。工具参数与返回值会进入响应，接入真实系统前应在应用或业务适配器中定义允许公开的字段；通用基座无法替业务系统猜测敏感字段。异常记录只返回通用错误，不公开原始异常细节。

**远程 HTTP 不等于 MCP**。当前只实现本地 Java 和既有 HTTP 系统样例，尚未配置或联调真实 MCP 服务。后续使用 Spring AI MCP Client 提供的 `ToolCallbackProvider`，不另写 MCP 协议、Schema 转换或工具循环。MCP 服务端自身仍负责业务授权；原生 ToolContext 的透传不等于自动将身份凭据发送给远端。

链路测试使用本地随机端口的 Ollama 协议替身与远程 HTTP 替身，覆盖真实 Spring AI 自动工具循环、成功证据、无工具回答拦截、失败证据和请求隔离；它验证程序行为，不衡量真实模型调用工具的准确率。

流式测试还覆盖 SSE 增量到达（模型结束前收到 delta）、无证据文本不泄露、失败证据保留、取消传播及等待超时。

默认可观测性：

- demo 引入 `spring-boot-starter-actuator`，复用 Boot 的 ObservationRegistry 与 MeterRegistry。核心模块不强制引入 Actuator；没有注册表时退化为 NOOP 观测，仍保留执行 ID 和应用日志。
- ChatClient、模型和工具使用 Spring AI 原生观测，不通过自定义 Advisor 重复计时。模型耗时指标为 `gen_ai.client.operation`，工具耗时为 `spring.ai.tool`；Token 指标取决于模型是否返回用量。
- `AgentChatService` 额外记录一次问答的 `agent.execution` 计时，低基数标签为 `mode=sync/stream`、`outcome=succeeded/blocked/failed/timed_out/cancelled`。执行 ID 只用于日志与高基数观测字段，不作为指标标签。
- `agent.execution` 的低基数标签集合在所有终态保持一致，`error.type=none` 表示没有执行异常；失败时仍通过标准 Observation error 标记失败，具体异常类型保存在 `error.type`。这样接入 Prometheus 时不会因标签键集合变化而丢失某一类指标。
- `executionId` 由脚手架生成。同步 Answer、执行失败的 ProblemDetail、SSE 的 start/delta/complete/error 均携带该 ID。流式每次实际订阅独立生成 ID 和观测状态，未订阅不算开始。输入校验失败发生在执行前，仍返回 400，不生成执行 ID。
- 生命周期日志为 `agent.execution.start/end`，工具记录为 `agent.tool.end`。结束日志包含状态、耗时、工具数量；失败还包含异常类型、根因类型和代码位置。工具记录与本次问答共用执行 ID，不记录业务身份或权限字段。
- 默认日志不打印问题、Prompt、生成内容、工具参数、工具结果或原始异常消息；完整工具证据仍在回答响应中，不会自动入日志或数据库。该约定针对脚手架新增日志，第三方框架自己的异常堆栈仍可能包含下游响应，适配真实业务时应在异常产生边界控制敏感正文，不能把它当作全局脱敏。
- `spring.reactor.context-propagation=auto` 配合 Micrometer 上下文传播，让模型、工具观测在流式切换线程后仍关联本次执行；不手工复制 MDC 或依赖 ThreadLocal 传递业务身份。

启动 demo 后可以访问：

```text
GET http://127.0.0.1:18180/actuator/health
GET http://127.0.0.1:18180/actuator/metrics
GET http://127.0.0.1:18180/actuator/metrics/agent.execution
GET http://127.0.0.1:18180/actuator/metrics/gen_ai.client.operation
GET http://127.0.0.1:18180/actuator/metrics/spring.ai.tool
```

指标在实际调用后出现。`succeeded` 表示本次生成流程完成且有成功回调，不代表业务写操作成功或摘要通过事实核验；已有工具记录的失败仍可能返回回答级 `BLOCKED`，运行指标则正确记录为 `failed`。问答观测在生成流程终止时结束，不代表全部 SSE 字节已送达浏览器。用户取消不会记作成功，也不能保证撤销下游业务操作。

默认只开放 health/info/metrics，健康检查不显示明细；接入项目通过既有安全配置控制管理端点访问。当前为进程内指标与控制台日志，没有持久化审计、日志存储或外部追踪后端。需要 Prometheus、OpenTelemetry 或日志文件时，按 Boot 的依赖、配置及部署设施接入；`executionId` 不等于分布式 traceId，后者需要追踪桥接与后端。业务自定义 Client 时继续使用 Boot 注入的 Builder，可保留框架原生观测配置。

Java 代码采用四空格缩进，方法体展开书写，控制分支使用大括号。统一格式命令如下（配置见 `.springjavaformatconfig`）：

```powershell
mvn io.spring.javaformat:spring-javaformat-maven-plugin:0.0.41:apply
```

已参照 framework 项目配置两层格式门禁：

- **构建检查**：父 POM 将格式校验绑定到 `verify`，各子模块继承。`mvn verify` 遇到格式错误会失败，不会改写源码。`mvn compile` 和 `mvn test` 不执行格式校验。
- **提交检查**：`.githooks/pre-commit` 先运行本机已有的全局编码检查（若已安装），再调用复用自 framework 的暂存区格式化脚本。只将已暂存 Java 版本的格式化结果写回 index，保留未暂存内容；格式化或安全合并失败则中止提交。

首次克隆或初始化 Git 后执行一次（钩子路径是本地配置，不会随克隆自动启用）：

```powershell
git config --local core.hooksPath .githooks
git config --show-origin --get core.hooksPath
```

钩子依赖 Git Bash、Python、Maven 和有效的 `JAVA_HOME`，IDEA 提交时也需要能访问这些环境。统一格式基线为 `11`，与 framework 相同；它是格式器配置，不改变项目 Java 21 编译版本。

可手动运行以下命令检查格式或验证双重门禁。后者在临时 Git 仓库中制造格式错误，验证构建拒绝、暂存区自动格式化及未暂存修改隔离，不修改本项目的 Git index：

```powershell
mvn spring-javaformat:validate
python scripts/verify-format-guards.py
```

格式化工具不强制给无括号的分支补大括号，这条仍为代码编写约定；当前两层门禁检查的是 Spring Java Format 支持的格式规则。

代码中的协议与常量按归属管理：

- `AnswerEvidenceStatus`：回答级来源状态枚举，JSON 仍使用 `TOOL_RESULT_AVAILABLE / BLOCKED`。
- `AgentStreamEvent`：SSE 事件枚举，明确映射到现有的 `start / delta / complete / error` 协议名。
- `AgentApiPaths`：路由公共前缀与流式路径，供 Controller 和断连处理共用。
- 各工具的 `ToolCatalog`：只保留工具名常量；描述、Schema、参数绑定与返回值转换交给 Spring AI。
- 超时、心跳、长度限制通过配置属性管理，耗时转换使用 `TimeUnit`。

Spring Boot 装配与注册约定：

| 位置 | 职责 |
| --- | --- |
| `AgentPlatformApplication` | 根包默认组件扫描，不逐模块 `@Import` |
| `DemoConfiguration` | 启用 Web 配置属性，无固定身份或默认授权 |
| `AgentAutoConfiguration` | 自动提供默认 ChatClient、回答策略和 AgentChatService，应用提供同类型 Bean 时退让 |
| `AgentToolExecutionAutoConfiguration` | 在 Spring AI 工具自动配置之前提供异常传播默认值，允许应用替换 |
| `LocalToolConfiguration` | 装配本地业务 Bean，通过 `ToolCallbacks.from(bean)` 暴露原生 `ToolCallbackProvider` |
| `RemoteToolConfiguration` | 通过 Boot 的 `RestClient.Builder` 装配 HTTP 适配器，再暴露原生 provider |

不再设置平台自己的工具注册中心。默认 `AgentToolResolver` 注入 `List<ToolCallbackProvider>`，每次请求读取原生回调并装饰证据记录；少量工具可以零配置使用默认全量集合，工具较多时可用 `AgentToolGroupRegistry` 注册工具组，再用 `AgentToolGroupResolver` 按场景选择集合。应用也可以声明自己的 resolver，按问题和可信上下文选择本次要暴露的工具。选择器只负责工具集合，`AgentChatService` 负责请求编排和证据包装，工具自身及下游负责业务校验与最终授权。样例直接调用接口使用 Spring AI 的 `StaticToolCallbackResolver` 按名定位。新增工具只需在扫描范围内配置原生 provider，无需修改问答编排；工具名必须全局唯一。不需要的样例模块从应用依赖中移除。

平台使用 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 注册自动配置，不要求接入应用扫描平台包，也不需要逐模块 `@Import`。demo 和 sample 的配置类仍由演示应用的根包扫描发现；接入方自己的业务配置由自己的应用管理。

默认使用方式：应用引入 `agent-platform-spring-ai`、所选模型的 Spring AI starter 和 Web 所需依赖，配置模型地址与名称，即可注入 `AgentChatService`。模型 starter 由应用选择；本项目只有 demo 引入 Ollama starter，平台不绑定模型供应商。默认服务还需要容器中的 Jackson `ObjectMapper`，通常由 Web starter 自动提供；无 ChatClient 或 ObjectMapper 时不会创建不可用的默认问答服务。

应用需要定制 Agent 的 Client 时，声明 Spring Bean 即可，不需要开启 `spring.main.allow-bean-definition-overriding`：

```java
@Configuration(proxyBeanMethods = false)
public class BusinessAgentConfiguration {

    @Bean
    ChatClient agentChatClient(ChatClient.Builder builder) {
        return builder
            .defaultSystem("你是企业客户服务助手")
            .defaultOptions(ChatOptions.builder().temperature(0.2).build())
            .build();
    }
}
```

这里的 `ChatClient` 就是 Agent 使用的 Client。没有自定义 Bean 时，平台自动创建默认 Client，并使用 `agent.system-prompt`；声明该 Bean 后，应用自己负责 system prompt、Advisor 和模型选项，`agent.system-prompt` 不再自动生效。共享配置使用 Builder 的 `defaultSystem`、`defaultOptions`、`defaultAdvisors`，不需要为每次请求重新构建 Client。

单次请求需要不同配置时，使用 `answer(message, context, configure)` 或 `answerStream(message, context, configure)`。第三个参数是 `Consumer<AgentPromptSpec>`，使用接近 Spring AI 的请求级写法：

```java
var answer = agent.answer(message, context, prompt -> prompt
    .system(system -> system.text("你是{domain}助手").param("domain", "订单"))
    .options(ChatOptions.builder().temperature(0.1).maxTokens(512).build())
    .advisors(spec -> spec.param("conversationId", conversationId)));

var stream = agent.answerStream(message, context, prompt -> prompt
    .system("你是企业客户服务助手")
    .templateRenderer(templateRenderer)
    .advisors(spec -> spec.param("conversationId", conversationId)));
```

`ChatOptions` 来自 `org.springframework.ai.chat.prompt`；也支持供应商的原生模型选项。示例中的 `conversationId` 由业务生成，供已注册且读取该参数的 Advisor 使用，不会自动启用会话记忆。请求级 `advisors` 还支持传入 Advisor 实例或列表；默认 Advisor 与请求级 Advisor 按 Spring AI 规则组合。

不调用对应配置方法时沿用 Client 默认配置；请求级 system 和 options 按 Spring AI 语义应用于当前请求，不修改共享 Client。仍可使用原来的两个参数调用，不要求业务提供配置函数。流式配置函数在每次订阅时执行，不应保留 `AgentPromptSpec` 或修改共享状态。

`AgentPromptSpec` 只开放 system、options、advisors 和 template renderer，不暴露原生 RequestSpec、工具注册、用户问题、ToolContext 或 `call/stream` 执行入口。框架在配置后统一设置本次用户问题、证据包装后的工具和业务上下文，并继续执行原有证据策略、超时和输出限制。请求级 options 如果携带工具 callbacks、工具名称、ToolContext 或关闭内部工具执行，会在调用模型前失败；这类配置应分别通过 `AgentToolResolver` 和 context 参数提供。这个入口不限制任意 Advisor 的内部实现，Advisor 不应另加未经包装的工具或绕过框架执行契约。

业务上下文由业务入口根据可信认证主体构造，再传给 Agent：

```java
@RestController
class AgentController {

    private final AgentChatService agent;

    AgentController(AgentChatService agent) {
        this.agent = agent;
    }

    @PostMapping("/agent/answer")
    AgentChatService.Answer answer(@AuthenticationPrincipal UserPrincipal principal,
            @RequestBody Question question) {
        Map<String, Object> context = Map.of(
            "tenantId", principal.tenantId(),
            "subjectId", principal.subjectId(),
            "roles", principal.roles());
        return agent.answer(question.message(), context);
    }
}
```

`message` 由业务提供，工具集合由框架选择和封装，context 的字段及其业务语义由业务负责。框架负责把这些输入写入请求；工具集合可为空列表，context 可为空 Map 或 null（按空 Map 处理）。入口会对 context 做浅层只读快照，resolver 与工具请求使用同一份字段快照；嵌套值仍应由业务保证稳定。不通过 `ChatClient` 默认配置替代这些输入。不要在 Client 上配置 `defaultTools`、`defaultToolCallbacks` 或模型选项中的默认工具：Spring AI 可能将它们与请求级工具合并，额外工具不会自动经过平台的工具选择和证据包装。工具统一通过 `ToolCallbackProvider` 接入，由 `AgentToolResolver` 选择；平台目前不会反查和校验自定义 Client 的全部内部默认配置。

如果应用中声明多个 `ChatClient`，应使用 `@Primary` 明确哪个 Client 供 `AgentChatService` 使用；当前框架没有额外的多 Agent Client 路由机制。

`EvidencePolicy`、`AgentChatService` 和 `ToolExecutionExceptionProcessor` 也采用缺失时装配。通常只需定制 Client 和提供工具；替换服务或异常处理器意味着接管相应行为，应自行维持所需的证据与失败处理契约。原生默认工具或会新增工具的 Advisor 不会自动被当前请求的证据装饰器包装；业务工具统一通过 provider 接入。

同步与流式复用同一服务、Client、工具和最终结果契约，业务工具不需要识别交付方式；HTTP JSON 与 SSE 仍保留两个薄入口。平台没有自动暴露业务 HTTP Controller，路由、认证主体提取和响应协议入口由应用负责，demo 提供参考实现。

配置按职责分组，使用 `@ConfigurationProperties` 构造绑定，默认值在属性类中定义；非法长度、超时或远程地址会在启动时失败：

声明属性的三个模块已配置可选依赖 `spring-boot-configuration-processor`，版本由 Boot 管理，不传递给接入项目。编译时生成 `META-INF/spring-configuration-metadata.json` 并随模块打包，供 IDEA 等 IDE 在 YAML/properties 中补全属性名、类型和默认值；它不替代运行时绑定或校验。导入 Maven 变更并编译后即可读取元数据，新增属性应修改 Java 属性类，不手工维护生成文件。

| 属性类 | 配置项 | 默认值 |
| --- | --- | --- |
| `AgentProperties` | `agent.max-message-length` | `2000` |
| `AgentProperties` | `agent.stream-idle-timeout` | `60s` |
| `AgentProperties` | `agent.stream-max-duration` | `3m` |
| `AgentProperties` | `agent.max-output-length` | `32000` |
| `AgentProperties` | `agent.system-prompt` | 要求业务事实通过工具查询的系统提示 |
| `DemoWebProperties` | `agent.web.heartbeat-interval` | `2s` |
| `RemoteToolProperties` | `sample.remote-base-url` | `http://127.0.0.1:19090` |
| `RemoteToolProperties` | `sample.connect-timeout` | `3s` |
| `RemoteToolProperties` | `sample.read-timeout` | `10s` |

可以通过 YAML、环境变量或启动参数覆盖这些属性。系统提示在默认 Client 构建时生效；严格证据策略仍独立执行，修改 Prompt 或替换 Client 不会自动关闭无证据回答拦截。

`EvidencePolicy` 由容器注入；`EvidenceTrace`、正文缓冲和 `EvidenceToolCallback` 是请求级执行状态，每次执行创建，不能作为共享单例。

应用可声明 `EvidencePolicy` 子类 Bean 并覆盖 `evaluate(answer, trace, executionId)`，统一决定正常结束时的正文、证据状态和提示；同步与流式最终结果都经过该方法，有成功工具证据也不会绕过业务策略。默认仍执行严格证据规则。定制策略应保留实际工具记录和执行 ID；执行异常仍走服务的失败分支，不能由正常回答策略伪装成成功。流式 delta 的无证据过滤独立执行，策略在最终汇总时运行；需要逐片段审核的业务不能仅依赖这个最终策略，客户端应以 complete 替换过程内容。

失败与超时会通过 `Observation.error(...)` 标记标准错误状态，Micrometer 的 `error` 标签不再为 `none`，追踪处理器也能识别失败。提交给观测后端的是只含原异常类型名的脱敏异常，不保留原始消息、cause 或堆栈；原始类型仍在 `error.type` 中，正常拦截和取消不标记为异常。

工具接入直接复用 Spring AI：

```java
@Tool(name = LocalToolCatalog.CUSTOMER_QUERY, description = "查询本地客户摘要，只返回演示字段")
public CustomerSummary queryCustomer(@ToolParam(description = "客户编号") String customerId) {
    // 通过业务服务执行，并由业务服务校验授权、数据范围等规则
}

@Bean
ToolCallbackProvider customerTools(LocalCustomerTool tool) {
    return ToolCallbackProvider.from(ToolCallbacks.from(tool));
}
```

`AgentChatService.answer(message, context)` 和 `answerStream(message, context)` 接受原生工具上下文 Map，传给 ChatClient 的 `.toolContext(context)`。应用从可信认证主体构造上下文，本例传空 Map；不要直接接受请求体或模型自报的身份。工具可声明 `ToolContext` 参数由 Spring AI 注入，平台不规定字段，也不覆盖上游内容。不要把同一业务能力额外注册成不带证据的默认工具回调来绕过当前证据链路。

需要按问题选择工具时，实现 `AgentToolResolver` 并声明为 Spring Bean。它接收 `AgentToolRequest`（问题和可信上下文），返回本次允许交给模型的 `ToolCallback` 列表；返回空列表表示本次不提供工具。resolver 可以在业务侧同时完成领域选择和权限过滤。平台仍会为返回的每个回调创建 `EvidenceToolCallback`，不会因为动态选择而绕过执行证据，并会在调用模型前拒绝 null、空工具名和重复工具名。业务服务和下游系统仍必须执行最终授权。

工具较多但领域规则仍简单时，使用 `AgentToolGroupRegistry` 和 `AgentToolGroupResolver` 管理组映射；工具较少时无需引入它们。框架只提供组目录和选择组合，不内置客户、订单等业务领域，也不把组选择结果当作授权结果。


```java
@Bean
AgentToolResolver agentToolResolver(List<ToolCallbackProvider> providers) {
    Map<String, ToolCallback> tools = providers.stream()
        .flatMap(provider -> Arrays.stream(provider.getToolCallbacks()))
        .collect(Collectors.toUnmodifiableMap(callback -> callback.getToolDefinition().name(), callback -> callback));
    return request -> request.message().contains("订单")
        ? List.of(tools.get("oms.order.query"))
        : List.of(tools.get("crm.customer.query"));
}
```

示例中的问题判断只用于演示；生产应用应使用明确的场景路由、可信主体和权限结果，避免把模型自报身份或未经校验的请求字段当作授权依据。

`EvidenceToolCallback` 原样委托定义、metadata、参数、上下文和返回字符串，保持 `returnDirect` 等原生行为。JSON 解析仅为证据展示，不替代原生绑定或增加第二套 Schema 校验。`DefaultToolExecutionExceptionProcessor(true)` 让工具异常终止问答，避免默认将异常转成模型输入后继续生成。

现有系统不必引入 Spring AI：本例 HTTP 适配器运行在 Agent 端，原业务系统只提供普通接口。sample 是接入示例，demo 是启动并展示这些接入的应用，它们都不属于通用平台核心。
