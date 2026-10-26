# Agent Platform

与 `lingclaw` 同级的多模块 Agent 学习项目，使用 Spring Boot 3.5.16、Spring AI 1.1.8、Java 21+。当前跑通本地 Java Tool 和远程 HTTP Tool 的统一执行与证据返回。

模块职责：

- `agent-platform-core`：工具契约、调用上下文、风险确认、证据记录和统一执行网关，不依赖 Spring AI。
- `agent-platform-spring-ai`：Spring AI ChatClient、ToolCallback 适配层及回答策略。
- `agent-platform-tool-local-sample`：本地 Java Bean 工具。
- `agent-platform-tool-remote-sample`：既有系统 HTTP 工具。
- `agent-platform-demo-app`：组合模块的 Spring Boot 入口，提供直接工具调用和 Agent 问答接口。

统一链路：

```text
POST /api/agent
  -> AgentChatService（本次请求独立的 EvidenceTrace 和工具回调）
  -> ChatClient（向模型发送问题与工具描述）
  -> 模型可能返回工具调用请求
  -> GatewayToolCallback（解析参数，绑定服务端身份）
  -> ToolExecutionGateway（权限、参数基础检查、高风险确认）
  -> 本地业务方法 / 远程 HTTP 客户端
  -> 记录 ToolEvidence，把结果回传模型
  -> Spring AI 自动继续模型调用，取得摘要
  -> 回答策略发布正文、来源提示和 tools 证据
```

模型决定是否调用工具；程序不假设模型一定会调用。没有成功工具证据时，严格策略替换模型正文并返回 `BLOCKED`。有成功记录时返回 `TOOL_RESULT_AVAILABLE`，表示取得了工具结果，**不表示模型的每句话都经过事实校验**。调用失败后立即结束本次问答并保留记录；已经完成的写操作不会自动回滚。

`tools` 由网关根据实际执行生成，不采信模型自称“已查询”。记录包含工具名、来源类型、参数、结果、状态、取数时间和耗时。工具级状态目前实际使用 `SUCCEEDED / FAILED / BLOCKED`；`EXPIRED` 仅为预留枚举。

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

两个 GET 接口用于直接学习网关执行，不经过模型；POST 才经过 Spring AI 工具循环。小模型可能直接回答，此时应看到 `BLOCKED`；提示词不能保证必调工具。

流式接口使用 Spring AI `.stream().content()`，通过 Spring MVC 异步响应发送 SSE，保留同步接口。可使用 PowerShell 的 `curl.exe` 测试，按 `Ctrl+C` 停止接收：

```powershell
curl.exe -N http://127.0.0.1:18180/api/agent/stream -H 'Content-Type: application/json' --data-raw '{"message":"C1001"}'
```

SSE 协议：

| event | data 字段 | 客户端处理 |
| --- | --- | --- |
| `start` | `notice` | 标记任务开始，提示摘要未逐项校验 |
| `delta` | `text` | 追加正文；仅在本次请求已有成功工具证据后发送 |
| `complete` | `result` | 使用最终的 `answer / evidenceStatus / notice / tools` 更新展示 |
| `error` | `notice` | 模型调用在取得工具记录前失败或超时；结束等待，不视为成功 |

未取得工具证据的前置文本会被丢弃，不会先流出再撤回。没有成功工具时，直接在 `complete` 返回拦截说明。已有工具记录但后续失败时，`complete` 返回 `BLOCKED` 和实际工具记录；此前已经发送的摘要片段只能作为过程展示，客户端应使用最终结果替换。有任意工具成功仍不证明模型摘要里的每个事实正确，`delta` 也不例外。

浏览器调用该 POST 接口时使用 `fetch` 读取响应流（原生 `EventSource` 不支持 POST），停止按钮用 `AbortController.abort()`。网络断开会取消上游订阅；每 2 秒的 SSE 注释心跳帮助检测等待中的断连。取消无法保证终止模型服务器已经开始的计算或撤销已执行的业务操作，也不会生成成功的 `complete`；当前没有持久化任务记录供断线后恢复。

`agent.stream-idle-timeout` 默认 `60s`，限制模型内容流相邻信号间的等待，包含工具选择、执行和后续生成阶段；不是总运行时长。心跳不会延长该模型等待超时。`spring.mvc.async.request-timeout=-1` 让容器不以默认超时提前关闭 SSE，业务流仍受上述超时控制。

当前边界：

- 权限集合由服务端传入，网关按工具要求检查。演示接口固定使用 `demo-user / demo-tenant / CUSTOMER_READ`，尚未接企业认证。
- 租户标识已进入执行上下文，但样例没有租户数据库隔离或下游授权，不能当作多租户安全实现。
- 输入 Schema 用于向模型描述参数；目前仅有 JSON 对象解析、非空参数及样例业务检查，**尚无完整 JSON Schema 输入/输出校验**。
- 脱敏策略接口已预留，默认原样返回；生产工具的字段脱敏、证据参数脱敏尚未实现。
- 高风险检查只演示服务端 `confirmed` 拦截。没有确认单、请求绑定、幂等和审计持久化，HTTP 接口也不提供确认入口。
- TTL 与输出 Schema 仅是元数据，未实现结果过期策略；证据只在本次请求内保存，无会话记忆或持久化。
- **远程 HTTP 不等于 MCP**。当前未实现 MCP Client 或动态工具发现；后续接入仍须经过统一网关。

链路测试使用本地随机端口的 Ollama 协议替身与远程 HTTP 替身，覆盖真实 Spring AI 自动工具循环、成功证据、无工具回答拦截、失败证据和请求隔离；它验证程序行为，不衡量真实模型调用工具的准确率。

流式测试还覆盖 SSE 增量到达（模型结束前收到 delta）、无证据文本不泄露、失败证据保留、取消传播及等待超时。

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
- 各工具的 `ToolCatalog`：工具名、权限名、参数键与 TTL。`ToolArgument<T>` 借鉴 framework `AttributeKey<T>` 将键名和类型绑定，用 `CUSTOMER_ID.required(arguments)` 替代散落的字符串读取与强转；缺失或类型错误时记录为 `BLOCKED`。它不等于完整 JSON Schema 校验，也不做全局键注册。
- `DemoIdentity`：演示身份集中定义，避免同步、流式和直接调用接口的授权漂移；正式认证接入必须替换这份演示身份，不能根据工具要求自动授予真实用户权限。
- 超时、心跳、长度限制在所属组件中使用具名常量，纳秒到毫秒转换使用 `TimeUnit`。可配置的模型等待超时仍通过 `agent.stream-idle-timeout` 覆盖。

当前固定身份使用 record，不需要改成属性 Map；也未为键名复用引入 framework 的整体依赖。JSON Schema 的标准词汇、一次性的说明文案及测试中的对外协议断言保留字面量，便于阅读和验证兼容性。
