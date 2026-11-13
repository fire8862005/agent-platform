# Agent 开发脚手架

与 `lingclaw` 同级的多模块 Agent 开发脚手架，使用 Spring Boot 4.1.2、Spring AI 2.0.2、Java 21+。目标是为新项目提供符合 Spring 范式的默认装配、工具接入、问答交付和可观测性；按需配置或覆盖 Bean，不建设独立运营平台。Maven 坐标统一为 `org.dw:quick-start-boot-*`，Java 包名前缀为 `quick.start.boot.agentplatform`；仓库及模块目录仍使用现有路径。

升级版本、分支/tag 和 Boot 3 接入边界见 [Spring 升级指南](docs/spring-upgrade.md)。

首次接入先看 [API 快速上手](docs/api-quickstart.md)：选择文本或托管入口，用 builder 显式绑定工具与策略，区分执行元数据、工具上下文和会话记忆，并依次运行路由、原生响应流、生命周期及子 Agent 委派示例。

构建前运行 `mvn -version`，确认 Maven 实际使用 JDK 21 或以上；IDEA 的项目 SDK 与 Maven Runner JRE 可能不同。父 POM 在 `validate` 阶段用 Maven Enforcer 检查版本，JDK 17 会直接给出配置提示。Boot 父 POM 已提供 UTF-8 编码与 Java release 配置，无需重复设置 source/target；终端日志乱码也不等于源码编码错误。

模块职责：

Spring AI 原生能力、RAG 来源采集与可选扩展的职责说明见 [Spring AI 扩展指南](docs/spring-ai-extensions.md)。

上下文总输入检查见 [上下文预算](docs/context-budget.md)；持久化会话、真实向量检索及结构化子 Agent 交接的可运行教学代码见 [context-rag 样例](samples/context-rag/README.md)。

任务型 Agent 的“滑动窗口 + 持久化结构化状态”、补丁审查/冲突处理、确认、幂等与回执恢复见 [booking-agent 样例](samples/booking-agent/README.md)；通用组件 `TaskAgentSupport`、`TaskStatePatchCoordinator`、`TaskOperationExecutor` 位于 task-state 模块。按简单、一般、复杂场景选组件见 [Agent 接入路线](docs/agent-capabilities.md)。

法律问答如何组合案件状态、法规 RAG 和统一来源证据，且不引入外部操作状态机，见 [legal-agent 样例](samples/legal-agent/README.md)。

- `agent-platform-core`：纯 Java 的执行上下文、事件、证据与请求内轨迹，不依赖 Spring AI 或业务权限模型。
- `agent-platform-spring-ai`：原生请求执行增强、工具选择和证据装饰，以及可选的文本问答组合。
- `agent-platform-task-state`：可选 JDBC 任务状态、版本 CAS、类型化状态补丁、逐模型回合状态投影与请求独立的状态引用。
- `agent-platform-web`：可选的 SSE 默认交付、业务协议映射、心跳与订阅生命周期适配。
- `agent-platform-mcp-client`：可选的 Agent 侧通用 MCP 接入，统一可信连接配置、每次执行的用户 token、工具范围与回收。
- `agent-platform-mcp-adapter`：可选的独立业务 MCP 服务身份与凭据委托边界，提供本机联调和生产 JWT/凭据服务接入。
- `agent-platform-tool-local-sample`：本地 Java Bean 工具。
- `agent-platform-tool-remote-sample`：既有系统 HTTP 工具。
- `agent-platform-demo-app`：组合模块的 Spring Boot 入口，提供直接工具调用和 Agent 问答接口。

发布坐标（版本均为 `0.2.0-SNAPSHOT`，`groupId` 均为 `org.dw`）：

| 工程目录 | artifactId |
| --- | --- |
| 根目录 | `quick-start-boot-parent` |
| `agent-platform-core` | `quick-start-boot-core` |
| `agent-platform-spring-ai` | `quick-start-boot-spring-ai` |
| `agent-platform-task-state` | `quick-start-boot-task-state` |
| `agent-platform-web` | `quick-start-boot-web` |
| `agent-platform-mcp-adapter` | `quick-start-boot-mcp-adapter` |
| `agent-platform-mcp-client` | `quick-start-boot-mcp-client` |
| `agent-platform-tool-local-sample` | `quick-start-boot-tool-local-sample` |
| `agent-platform-tool-remote-sample` | `quick-start-boot-tool-remote-sample` |
| `agent-platform-demo-app` | `quick-start-boot-demo-app` |
| `samples/ruoyi-mcp-adapter` | `quick-start-boot-ruoyi-mcp-adapter-sample` |
| `samples/context-rag` | `quick-start-boot-context-rag-sample` |
| `samples/booking-agent` | `quick-start-boot-booking-sample` |
| `samples/legal-agent` | `quick-start-boot-legal-agent-sample` |

升级时同步替换依赖坐标和 Java import：`com.example.agentplatform.*` → `quick.start.boot.agentplatform.*`。这是包名与发布坐标的迁移，旧版二进制调用方需重新编译；运行配置前缀和业务接口地址保持兼容。`mvn -pl` 仍可使用上表工程目录，按 artifactId 选择时使用 `-pl :quick-start-boot-core` 等新名称。

统一链路：

```text
POST /api/agent
  -> AgentClient（文本便捷入口）
  -> AgentRequestExecutor（本次独立生命周期、证据和超时）
  -> ChatClient（向模型发送问题与工具描述）
  -> 模型可能返回工具调用请求
  -> EvidenceToolCallback（只记录实际执行，原样透传 ToolContext）
  -> 原生 ToolCallback（Spring AI 参数绑定、方法调用及结果转换）
  -> 本地业务方法 / 远程 HTTP 客户端
  -> 记录 ToolEvidence，把结果回传模型
  -> Spring AI 自动继续模型调用，取得摘要
  -> 回答策略发布正文、来源提示和 evidence 记录
```

模型决定是否调用工具；程序不假设模型一定会调用。框架与 demo 默认保留模型正文，没有成功工具结果或检索来源时标记 `NO_SOURCE`。demo 启用 `strict-evidence` profile 时使用 `StrictEvidencePolicy`，无成功来源时替换正文并返回 `BLOCKED`。有工具结果时返回 `TOOL_RESULT_AVAILABLE`，有检索来源时返回 `RETRIEVAL_SOURCE_AVAILABLE`，两者同时存在时返回 `MULTIPLE_SOURCE_TYPES`；这些状态表示来源存在，**不表示模型的每句话都经过事实校验**。执行失败统一抛出携带执行 ID 和已有来源记录的异常，交付层决定错误协议；已经完成的写操作不会自动回滚。

`evidence` 统一保存工具结果与检索来源，`kind` 区分 `TOOL_RESULT / RETRIEVAL_SOURCE`。工具记录根据实际回调执行生成，不采信模型自称“已查询”；包含工具名、执行渠道、参数、结果、状态、时间和耗时。检索记录由业务显式采集，包含检索器、来源标识、可选的文档/分块/知识库标识、分数和 metadata，不要求存储正文。记录状态为 `SUCCEEDED / FAILED`；回答级 `BLOCKED` 表示回答被拦截，不代表平台做了业务权限判断。`source=TOOL_CALLBACK` 只标明工具记录来自回调，不能证明下游数据来自 MCP、数据库或实时系统。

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

全部框架增强能力的入口、可选 profile 和验证方式见 [demo 能力示例](agent-platform-demo-app/README.md)，可直接使用 [HTTP 请求集合](agent-platform-demo-app/examples.http)。默认接入、原生响应/结构化输出/流、分组与业务分类、工具装饰、会话及请求配置、结果策略、错误/超时/取消和观测均有对应示例。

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

两个 GET 接口展示不经过模型的原生工具执行；POST 问答可经过 Spring AI 工具循环。小模型可能直接回答，默认标记 `NO_SOURCE`；启用 `strict-evidence` 后才返回 `BLOCKED`。提示词不能保证必调工具或一定命中知识来源。

GET 工具样例同样通过 `AgentRequestExecutor` 治理，成功返回业务定义的 `ExecutionResult`（executionId、原生返回字符串 value 和 evidence）；工具失败返回 HTTP 500 ProblemDetail，保留执行 ID 与 `FAILED` 证据。每次直接调用有完整执行生命周期和关联工具日志。

文本入口使用 Spring AI `.stream().content()` 生成明确类型的 `AgentStreamEvent.Start / Delta / Complete`，可选 Web 模块将其映射成 SSE，统一处理错误和心跳。demo 的 Controller 通过一行 `sse.adapt(agent.answerStream(...))` 接入，使用 Spring MVC 异步响应，保留同步接口。自定义事件协议见 [SSE 模块文档](agent-platform-web/README.md)。可使用 PowerShell 的 `curl.exe` 测试，按 `Ctrl+C` 停止接收：

```powershell
curl.exe -N http://127.0.0.1:18180/api/agent/stream -H 'Content-Type: application/json' --data-raw '{"message":"C1001"}'
```

SSE 协议：

| event | data 字段 | 客户端处理 |
| --- | --- | --- |
| `start` | `notice / executionId` | 标记任务开始，保留执行 ID 便于检索日志 |
| `delta` | `text / executionId` | 追加正文；strict-evidence 下仅在已有成功工具结果或检索来源后发送 |
| `complete` | `result / executionId` | 使用最终的 `answer / evidenceStatus / notice / evidence / executionId` 更新展示 |
| `error` | `notice / executionId / evidence` | 执行失败或超时；保留已有证据，结束等待，不视为成功 |

启用 `strict-evidence` 时会丢弃无证据的前置文本；没有成功工具时在 `complete` 返回拦截说明。已有工具记录但后续失败时返回 `error` 和实际工具记录，不生成成功的 complete；此前片段只能作为过程展示。默认策略放行无证据正文；通用执行器不筛选原生流。有任意工具成功仍不证明模型摘要里的每个事实正确，`delta` 也不例外。

浏览器调用该 POST 接口时使用 `fetch` 读取响应流（原生 `EventSource` 不支持 POST），停止按钮用 `AbortController.abort()`。网络断开会取消上游订阅；每 2 秒的 SSE 注释心跳帮助检测等待中的断连。取消无法保证终止模型服务器已经开始的计算或撤销已执行的业务操作，也不会生成成功的 `complete`；当前没有持久化任务记录供断线后恢复。

`agent.stream-idle-timeout` 默认 `60s`，限制模型内容流相邻信号间的等待，包含工具选择、执行和后续生成阶段；不是总运行时长。Runtime 的同步和流式注册表查询在 `boundedElastic` 上执行，单独受 `agent.registry-lookup-timeout`（默认 `60s`）限制，查询成功后才启动执行器。`agent.execution-timeout` 默认 `3m`，限制一次 Agent 执行的总时长，包含模型工具选择、工具执行和后续内容生成，不含此前的注册表查询，持续输出也不会延长它。心跳不影响这两个时钟。`spring.mvc.async.request-timeout=-1` 让容器不以默认超时提前关闭 SSE，生成流仍受上述限制控制；生成结束后的网络交付不受该生成总时长限制。

`agent.max-output-length` 默认 `32000`，按 Java `String.length()` 的 UTF-16 code unit 计数，不是 Token 数。流式计算全部模型正文片段（包括因无证据而丢弃的文本），在追加 StringBuilder 和发送 delta 前检查累计长度。超限会取消上游，保留已有工具记录并返回失败，不能将截断内容当作成功摘要；总时长超限记为 `timed_out`，长度超限记为 `failed`。已发送片段需以最终结果替换。

文本同步调用只在模型返回后检查正文长度，无法预防 SDK 在返回前的分配。同步 Agent 与 executor.call 都在 boundedElastic 执行模型/业务操作，统一受 `agent.execution-timeout`（默认 `3m`）限制，业务事务和认证等 ThreadLocal 不保证跨线程传播。连接/读取超时和模型 Token 上限仍使用原生配置。长度限制只适用于文本便捷入口，不作用于通用执行器的原生响应，也不限制工具结果、证据总大小或已分配内存。取消不保证停止远端计算或不可中断的业务操作。

职责边界：

| 归属 | 负责内容 |
| --- | --- |
| Spring AI | `@Tool`、Schema 生成、参数绑定、原生回调、工具执行循环；MCP 接入使用官方 Client |
| 平台 | 可组合的工具选择、证据、生命周期和超时；文本便捷入口、可选回答策略和 SSE 默认交付适配 |
| 应用入口 | 使用已有 Spring Security / Sa-Token 等认证体系；决定向本次请求暴露哪些能力，以及从可信主体提供什么上下文 |
| 业务系统及其适配器 | 租户与数据权限、字段脱敏、业务参数约束、业务成功语义、高风险操作确认与幂等；下游始终保留最终授权校验 |

平台不定义权限码、角色、租户授权模型、风险等级或统一确认布尔值，也不根据工具要求自动授予权限。执行元数据中的主体和租户 ID 仅用于显式关联，由应用提供可信值。应用可以按既有授权规则提供允许调用的工具，但这不能替代下游的数据权限检查。demo 默认暴露全部样例 provider；`grouped-tools` 与 `custom-routing` 展示按场景选择工具，不演示按用户授权过滤。

输入 Schema 由 Spring AI 根据注解和签名生成，这不等于完整 JSON Schema 输入/输出校验。业务工具需要自行判断字段约束和返回值中的错误标记。回调正常结束只代表 `SUCCEEDED`，不证明业务操作成功或模型摘要真实。当前严格策略只检查本次请求是否有成功回调，不做逐句事实核验或问题与证据的语义匹配。

样例没有接入认证或租户系统，也没有通用脱敏、确认单、证据持久化和结果过期策略。会话记忆仅在 demo 的 `/api/examples/text/configured` 入口显式安装原生记忆 Advisor，使用进程内存储；普通入口不自动启用。会话归属和可信历史由业务管理，详见 [demo 会话示例](agent-platform-demo-app/README.md#请求与错误边界)。工具参数与返回值会进入响应，接入真实系统前应在应用或业务适配器中定义允许公开的字段；通用基座无法替业务系统猜测敏感字段。异常记录只返回通用错误，不公开原始异常细节。

**远程 HTTP 不等于 MCP**。[统一 MCP 接入指南](docs/mcp-integration.md) 提供业务方统一使用的依赖、配置、凭据 resolver、执行准备和工具治理范式。可选客户端模块复用官方 MCP Client 和 Spring AI provider，按每次执行/订阅隔离连接，元数据默认不发送；默认不连接 MCP 服务。`mcp-example` 演示同一范式，受控并行子 Agent 与跨轮共享 scope 见 [场景接入指南](docs/agent-scenarios.md)。MCP 服务端自身仍负责业务授权，外部服务仍需部署联调。

普通业务服务通过独立 MCP 适配层接入的完整样例见 [RuoYi REST 接入](samples/ruoyi-mcp-adapter/README.md)，包含 Docker 运行依赖、原业务认证与平台 evidence 的真实联调。可选的 [通用 MCP 适配模块](agent-platform-mcp-adapter/README.md) 提供本机委托文件和生产 JWT/凭据 broker 两条链路；业务登录、接口与响应映射留在各系统适配代码中。

链路测试使用本地随机端口的 Ollama 协议替身与远程 HTTP 替身，覆盖真实 Spring AI 自动工具循环、成功证据、无工具回答拦截、失败证据和请求隔离；它验证程序行为，不衡量真实模型调用工具的准确率。

流式测试还覆盖 SSE 增量到达（模型结束前收到 delta）、严格证据策略下的无证据文本过滤、默认策略放行正文、失败证据保留、取消传播及等待超时。

默认可观测性：

- demo 引入 `spring-boot-starter-actuator`，复用 Boot 的 ObservationRegistry 与 MeterRegistry。核心模块不强制引入 Actuator；没有注册表时退化为 NOOP 观测，仍保留执行 ID 和应用日志。
- ChatClient、模型和工具使用 Spring AI 原生观测，不通过自定义 Advisor 重复计时。模型耗时指标为 `gen_ai.client.operation`，工具耗时为 `spring.ai.tool`；Token 指标取决于模型是否返回用量。
- `AgentRequestExecutor` 为通用原生操作或文本问答记录一次 `agent.execution` 计时，低基数标签为 `mode=sync/stream`、`outcome=succeeded/blocked/failed/timed_out/cancelled`。执行 ID 只用于日志与高基数观测字段，不作为指标标签。
- `agent.execution` 的低基数标签集合在所有终态保持一致，`error.type=none` 表示没有执行异常；失败时仍通过标准 Observation error 标记失败，具体异常类型保存在 `error.type`。这样接入 Prometheus 时不会因标签键集合变化而丢失某一类指标。
- `executionId` 由脚手架生成。同步 Answer、执行失败的 ProblemDetail、SSE 的 start/delta/complete/error 均携带该 ID。流式每次实际订阅独立生成 ID 和观测状态，未订阅不算开始。输入校验失败发生在执行前，仍返回 400，不生成执行 ID。
- 生命周期日志为 `agent.execution.start/end`，包含模式、终态、耗时、工具次数和检索来源数，并以 `rootExecutionId / parentExecutionId / depth` 还原父子执行链；根执行的 parent 为 null。准备资源和生命周期取消清理失败也携带 `executionId`。执行失败记录异常类型、根因类型和代码位置。工具选择使用 `agent.tools.select.start/end`，成功记录选中数量及名称，空集合也会记录，失败仅记录异常类型。
- 执行、工具和清理失败的 `diagnostics` 仅记录异常类型、cause/suppressed 关系与栈位置，不读取异常消息或 `Throwable.toString()`；最多展开 8 个异常，每个异常最多 6 帧，栈字段最多 128 字符并替换控制字符，截断及循环引用有标记。预算错误使用固定 `reason` 区分本轮或 scope 的工具、子调用、深度与轮次限制，不根据业务异常消息猜测原因。执行前的校验和 scope 准入失败仍没有执行 ID；诊断不是完整堆栈，原始异常及 suppressed 信息继续由异常链和生命周期回调提供。
- 工具执行使用 `agent.tool.start/end`，与本次问答共用 `executionId`；每次实际调用生成独立的 `toolCallId`，用于配对开始和结束，区分同一工具的重复及并发调用。结束记录状态、耗时，失败以 WARN 记录异常类型和根因类型；即使 Spring AI 或业务恢复后继续生成，工具失败日志仍保留。该 ID 只用于平台日志，不等同于模型的 tool-call ID，不注入业务 ToolContext，也不增加证据响应字段。
- 默认日志不打印问题、Prompt、生成内容、工具参数、工具结果、检索正文或原始异常消息；完整来源记录仍在回答响应中，不会自动入日志或数据库。该约定针对脚手架新增日志，第三方框架自己的异常堆栈仍可能包含下游响应，适配真实业务时应在异常产生边界控制敏感正文，不能把它当作全局脱敏。
- `spring.reactor.context-propagation=auto` 配合 Micrometer 上下文传播，让模型、工具观测在流式切换线程后仍关联本次执行；不手工复制 MDC 或依赖 ThreadLocal 传递业务身份。

启动 demo 后可以访问：

```text
GET http://127.0.0.1:18180/actuator/health
GET http://127.0.0.1:18180/actuator/metrics
GET http://127.0.0.1:18180/actuator/metrics/agent.execution
GET http://127.0.0.1:18180/actuator/metrics/gen_ai.client.operation
GET http://127.0.0.1:18180/actuator/metrics/spring.ai.tool
```

指标在实际调用后出现。`succeeded` 表示本次增强操作完成且未标记拦截，不要求一定有工具调用，也不代表业务写操作成功或摘要经过事实核验。失败、超时和取消各有独立终态。观测结束不代表全部 SSE 字节已送达浏览器，也不能保证撤销下游操作。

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

- `AnswerEvidenceStatus`：回答级来源状态枚举，JSON 使用 `TOOL_RESULT_AVAILABLE / RETRIEVAL_SOURCE_AVAILABLE / MULTIPLE_SOURCE_TYPES / NO_SOURCE / BLOCKED`。
- `AgentStreamEvent`：核心文本流的 sealed 类型，明确表达 Start、Delta 和 Complete；错误保留 Reactor onError。
- `web.AgentSseSupport / AgentSseEventMapper`：通用 SSE 交付适配与业务协议扩展接口；`web.defaultprotocol` 集中默认 mapper、payload、事件名和安全文案。默认映射使用 `start / delta / complete / error`，业务可提供自己的 mapper；包结构和导入示例见 [SSE 模块文档](agent-platform-web/README.md)。
- `AgentApiPaths`：demo 的路由公共前缀与流式路径。
- 各工具的 `ToolCatalog`：只保留工具名常量；描述、Schema、参数绑定与返回值转换交给 Spring AI。
- 超时、心跳、长度限制通过配置属性管理，耗时转换使用 `TimeUnit`。

Spring Boot 装配与注册约定：

| 位置 | 职责 |
| --- | --- |
| `AgentPlatformApplication` | 根包默认组件扫描，不逐模块 `@Import` |
| `DemoConfiguration` 及可选 profile 配置 | 示例会话记忆，按 profile 选择工具路由、Client 和回答策略 |
| `AgentAutoConfiguration` | 自动提供通用执行器、默认 ChatClient、放行回答策略和文本便捷服务，同类型 Bean 存在时退让 |
| `AgentSseAutoConfiguration` | 可选 Web 模块装配 SSE 适配器和心跳属性，不注册 Controller |
| `LocalToolConfiguration` | 装配本地业务 Bean，通过 `ToolCallbacks.from(bean)` 暴露原生 `ToolCallbackProvider` |
| `RemoteToolConfiguration` | 通过 Boot 的 `RestClient.Builder` 装配 HTTP 适配器，再暴露原生 provider |

工具注册复用 Spring AI 原生 provider。自动配置的默认 `AgentToolResolver` 返回空集合，不汇总容器里的全部工具。应用用 `AgentDefinition.builder(id, client).tools(provider).build()` 定义每个 Agent 的 Client 和工具，再由 `AgentClientFactory.create(definition)` 创建客户端；不设置工具即无工具。需要场景选择时，改用 `.toolResolver(resolver).evidencePolicy(policy)` 绑定该 Agent 的选择器和策略，也可组合 `AgentToolGroupRegistry` 与 `AgentToolGroupResolver`。factory 默认使用通用策略，不自动继承其他 Agent 的业务策略或 Advisor。

默认文本服务和 factory 创建的 Agent 都复用容器中的 `AgentRequestExecutor`；业务提供的执行器 Bean 对两者均生效。factory 不另外创建执行器，各 Agent 的工具选择器按本次上下文绑定，每次调用或订阅独立创建执行状态与来源轨迹。

选择器只负责工具集合，`AgentRequestContext` 负责本次工具的证据包装，`AgentClient` 组合文本请求；工具自身及下游负责业务校验与最终授权。demo 显式绑定本地和远程样例 provider，直接调用接口用 Spring AI 的 `StaticToolCallbackResolver` 按名定位。新增工具需显式加入目标 Agent 的绑定；同次工具集合中的名称必须唯一。不需要的样例模块从应用依赖中移除。

平台使用 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 注册自动配置，不要求接入应用扫描平台包，也不需要逐模块 `@Import`。demo 和 sample 的配置类仍由演示应用的根包扫描发现；接入方自己的业务配置由自己的应用管理。

需要原生请求、完整响应或结构化输出时，注入 `AgentRequestExecutor`，在业务执行函数中完成 Spring AI 调用，无须先转换成文本问答：

```java
ChatResponse response = executor.call(execution -> client.prompt()
    .messages(messages)
    .tools(execution.wrap(orderTools))
    .toolContext(context)
    .call().chatResponse());

OrderSummary summary = executor.call(execution -> client.prompt()
    .user("生成订单摘要").call().entity(OrderSummary.class));

Flux<ChatResponse> stream = executor.stream(execution -> client.prompt()
    .messages(messages).stream().chatResponse());
```

通用执行器不补写消息或 context、不转换返回值、不筛选原生流，不依赖 ChatClient/ChatModel。工具选择与证据采集可以独立使用：`execution.selectTools(new AgentToolRequest(message, context))` 返回按场景选择并包装的工具；`execution.wrap(callback/provider)` 仅采集原生回调证据，不调用 resolver。`execution.executionId()`、`execution.evidence()` 可组合进业务结果；`markBlocked()` 可标记业务拦截终态。装饰结果只供本次执行使用，不缓存为默认工具。未装饰的动态/默认工具不会自动产生平台证据。

同步执行函数需完成原生终端操作，不返回延迟的 Publisher/RequestSpec/ResponseSpec；响应式调用用 `stream`。文本 `AgentClient` 只是这一增强层的便捷组合。接入示例、覆盖范围、线程和超时说明见 [Spring AI 请求增强](agent-platform-spring-ai/README.md)。

应用需要任务持久化、准入或资源清理时，可通过 `AgentExecutionLifecycle<T>` 接入：原生 `call/stream` 接受生命周期工厂作为第二参，所有聊天方法接受它作为第二参。每次调用或订阅独立创建实例，资源在 `onStart` 获取；平台管理完成、异常、取消及清理，业务不必重复编写 Reactor 终态编排。文本生命周期只收到最终 Answer，保存失败不发布对应的 Complete。该扩展可省略，不要求 Agent 使用数据库或记忆；阻塞资源需自行设置超时，取消和清理不保证回滚已发生的操作。详细语义见模块文档。

默认文本接入：应用引入 `agent-platform-spring-ai`、所选模型的 Spring AI starter，以及提供 Jackson `ObjectMapper` 的配置或依赖，即可注入 `AgentClient`。需要默认 SSE 时改为引入传递依赖 spring-ai 模块的 `agent-platform-web`，并自行选择应用的 Web starter。模型 starter 由应用选择；本项目只有 demo 引入 Ollama starter，平台不绑定模型供应商。默认执行器使用 Boot 4 原生 Jackson 3 `tools.jackson.databind.ObjectMapper`，直接复用其自动配置 Bean。无模型时仍可装配通用执行器，无 ObjectMapper 时不装配默认执行器，无 ChatClient 或执行器时不装配默认问答服务。完整装配条件见 [Spring AI 请求增强](agent-platform-spring-ai/README.md)。

应用需要定制 Agent 的 Client 时，声明 Spring Bean 即可，不需要开启 `spring.main.allow-bean-definition-overriding`：

```java
@Configuration(proxyBeanMethods = false)
public class BusinessAgentConfiguration {

    @Bean
    ChatClient agentChatClient(ChatClient.Builder builder) {
        return builder
            .defaultSystem("你是企业客户服务助手")
            .defaultOptions(ChatOptions.builder().temperature(0.2))
            .build();
    }
}
```

这里的 `ChatClient` 就是 Agent 使用的 Client。没有自定义 Bean 时，平台创建默认 Client，仅在 `agent.system-prompt` 非空时设置 system，默认不强制业务提示；声明自定义 Bean 后，该属性不再自动生效。共享配置使用 Builder 的 `defaultSystem`、`defaultOptions`、`defaultAdvisors`，不需要为每次请求重新构建 Client。

单次配置统一放入 AgentRequest：

```java
var request = AgentRequest.builder(message)
    .conversationId(conversationId)
    .memoryConversationId(conversationId)
    .toolContext(contextFromTrustedPrincipal)
    .configure(prompt -> prompt.messages(history).options(options.mutate()))
    .build();
var answer = agent.answer(request);
var stream = agent.answerStream(request);
```

conversationId 与 metadata 只设置执行关联；memoryConversationId 独立设置原生记忆参数，Client 仍须安装记忆 Advisor。两类设置互不清除，设置顺序不会改变另一类参数。动态预算用 toolContextFactory，每次调用或订阅独立创建。configure 只配置原生 RequestSpec，不自行执行。工具由定义的 resolver 选择；未选中的默认或追加工具不能绕过聊天入口的工具治理。身份及领域字段来自可信主体，按需显式放入工具上下文。

多个 Agent 声明独立 AgentDefinition Bean，自动进入默认 `InMemoryAgentRegistry`；重复 ID 启动失败。默认 Bean 暴露 `MutableAgentRegistry`，可在运行时 `register`、`replace`、`remove`；只查询时依赖 `AgentRegistry`。应用声明自定义 `AgentRegistry` Bean 后，默认实现自动退让，定义发现和更新由自定义目录负责。定义含 ID、Client、工具与策略，factory 只有 create(definition)。无定义且有单一候选 Client 时生成 default 定义；有单一候选定义时提供默认 Service。多个定义可用 Runtime 与带 agentId 的 AgentRequest 路由。

当前支持受限子 Agent 委派、共享预算、deadline 与取消传播。子调用使用 context.callAgent(AgentRequest)，工具、记忆和额外上下文显式提供，不继承父工具或父记忆。完整示例见 [API 快速上手](docs/api-quickstart.md) 与 [Runtime](docs/runtime-context-events.md)。本次已移除旧长参数聊天方法，调用方应统一迁移请求对象。

`EvidencePolicy`、`AgentRequestExecutor`、`AgentClient` 采用缺失时装配；工具异常处理器由 Spring AI 和业务配置。demo 默认使用原生 `spring.ai.tools.throw-exception-on-error=true`，`tool-recovery` profile 展示 false 的恢复行为，接入方自行决定工具异常应终止操作还是返回模型继续处理。

同步与流式复用同一服务、Client、工具和最终结果契约，业务工具不需要识别交付方式；HTTP JSON 与 SSE 保留两个薄入口。平台不自动暴露业务 Controller；应用负责路由、认证和业务输入，可选 Web 模块提供默认 SSE 协议、错误转换及心跳，业务按需替换协议映射，demo 提供默认和自定义示例。

配置按职责分组，使用 `@ConfigurationProperties` 构造绑定，默认值在属性类中定义；非法长度、超时或远程地址会在启动时失败：

声明属性的模块配置可选依赖 `spring-boot-configuration-processor`，版本由 Boot 管理，不传递给接入项目。编译时生成 `META-INF/spring-configuration-metadata.json` 并随模块打包，供 IDEA 等 IDE 在 YAML/properties 中补全属性名、类型和默认值；它不替代运行时绑定或校验。导入 Maven 变更并编译后即可读取元数据，新增属性应修改 Java 属性类，不手工维护生成文件。

| 属性类 | 配置项 | 默认值 |
| --- | --- | --- |
| `AgentProperties` | `agent.max-message-length` | `2000` |
| `AgentProperties` | `agent.stream-idle-timeout` | `60s` |
| `AgentProperties` | `agent.execution-timeout` | `3m` |
| `AgentProperties` | `agent.max-output-length` | `32000` |
| `AgentProperties` | `agent.registry-lookup-timeout` | `60s`，仅 Runtime 定义查询 |
| `AgentProperties` | `agent.system-prompt` | 空，不注入业务提示 |
| `AgentSseProperties` | `agent.sse.heartbeat-interval` | `2s`，`0s` 禁用心跳 |
| `RemoteToolProperties` | `sample.remote-base-url` | `http://127.0.0.1:19090` |
| `RemoteToolProperties` | `sample.connect-timeout` | `3s` |
| `RemoteToolProperties` | `sample.read-timeout` | `10s` |

可以通过 YAML、环境变量或启动参数覆盖这些属性。系统提示在默认 Client 构建时生效；显式启用的严格证据策略独立执行，修改 Prompt 或替换 Client 不会自动关闭无证据回答拦截。

`EvidencePolicy` 由容器注入；`EvidenceTrace`、正文缓冲和 `EvidenceToolCallback` 是请求级执行状态，每次执行创建，不能作为共享单例。`EvidenceTrace` 同时保存 `ToolEvidence` 和 `RetrievalSource`；RAG Advisor 默认不会自动写入来源，业务可显式调用 `record`，或使用可选的 `RetrievalEvidenceQueryAugmenter` 适配 Spring AI 增强器。检索来源不是工具结果，业务策略应按来源类型判断是否允许回答。

应用可声明 `EvidencePolicy` 子类 Bean，覆盖 `evaluate(answer, trace, executionId)` 和 `allowStream(trace)`，分别决定文本入口最终回答和过程片段。默认保留无来源正文并标记 `NO_SOURCE`；需要严格规则时声明 `StrictEvidencePolicy` Bean，demo 的 `strict-evidence` profile 展示此配置。结果策略不作用于通用执行器。执行异常统一抛出携带 ID、cause 和来源快照的 `AgentExecutionException`；交付层自行决定展示方式，不能将失败标为正常完成。最终策略无法撤回已发送的文本。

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

AgentRequest.toolContext 接收可信业务上下文 Map，平台做浅层只读快照；可变对象用 toolContextFactory 每次独立创建。工具可声明原生 ToolContext 参数。平台不生成身份或授权信息，工具及下游系统仍执行最终权限校验。

代表用户执行的 Agent 遵循业务系统对该用户的权限与数据范围；工具筛选只缩小可用能力，不替代业务授权。应用负责认证用户、绑定 MCP/业务凭据及隔离会话记忆，平台提供上下文、resolver、执行预算和证据，核心不实现业务登录或复制角色权限表。[RuoYi MCP 样例](samples/ruoyi-mcp-adapter/README.md) 验证逐请求委托和真实角色/部门范围；[通用适配模块](agent-platform-mcp-adapter/README.md) 提供本机联调与生产 JWT/凭据 broker 实现，企业 IdP、授权关系和秘密管理设施由部署接入。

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

`EvidenceToolCallback` 原样委托定义、metadata、参数、上下文和返回字符串，保持 `returnDirect` 等原生行为。JSON 解析仅为证据展示，不替代原生绑定或增加第二套 Schema 校验。证据中的 `FAILED` 表示回调抛出异常；如果业务选择原生恢复继续生成，整个流程仍可正常完成，工具级与执行级状态相互独立。

现有系统不必引入 Spring AI：本例 HTTP 适配器运行在 Agent 端，原业务系统只提供普通接口。sample 是接入示例，demo 是启动并展示这些接入的应用，它们都不属于通用平台核心。
