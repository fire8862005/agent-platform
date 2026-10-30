# 框架定位与扩展边界

agent-platform 提供可复用的 Agent 执行机制。接入项目用于验证机制和扩展点是否足够；框架 API、默认行为和依赖不能绑定某个项目的实体、返回协议或存储结构。

## 依赖方向

业务应用依赖框架，并实现框架定义的扩展接口。框架的 core、spring-ai、web 模块不依赖业务工程，不检查业务实现类、不解析业务私有字段，不根据应用名称选择分支。demo/sample 仅演示接入，不进入框架默认装配。

| 变化点 | 框架提供 | 应用实现 |
| --- | --- | --- |
| Agent 定义来源 | AgentRegistry 查询 SPI | 数据库、缓存、版本、模型变体与访问校验 |
| 请求内容 | 原生 ChatClientRequestSpec configure 钩子、Spring AI Advisor | Prompt、RAG、记忆、领域上下文 |
| 工具可见性 | AgentToolResolver 策略 | 类别筛选、租户范围、角色能力、允许委派的目标 |
| 工具副作用授权 | 原生 ToolCallback、工具调用管理器的接入能力 | 业务鉴权、参数校验、沙盒、审批、执行前拒绝 |
| 工具返回含义 | ToolResultPolicy SPI | 自有错误码、结果标签与业务失败约定 |
| 回答与来源约束 | EvidencePolicy、显式来源记录 | 领域事实判断和交付规则 |
| 观察与提交 | ExecutionEventSink、AgentExecutionLifecycle | 追踪/审计存储、消息事务、业务清理与失败处理 |
| 连续执行 | BoundedExecutionLoop.Continuation 策略 | 完成度判断、下一轮输入、进度存储 |
| 交付协议 | 原生响应、通用事件和可选 web 适配 | 既有 SSE 标签、卡片、业务结果收据 |

执行上下文、父子关联、预算、deadline 和取消传播属于通用机制。业务可配置其参数，普通扩展钩子不能绕过执行限制。业务会话、任务实体和恢复决策由应用持有。

## 工具结果 SPI

`ToolResultPolicy.status(tool, rawResult)` 只在原生回调正常返回后调用，允许按工具和原始返回值判定 SUCCEEDED/FAILED。默认策略表示回调正常返回，不解释任何业务文本、JSON 字段或错误码。抛出的工具异常始终记为 FAILED，不交给该 SPI 改判。

应用声明一个 ToolResultPolicy Bean，默认执行器自动使用；手工构造执行器时通过构造器传入。实现须线程安全且返回非空状态，原始工具返回值仍原样交给模型或调用者。策略影响工具证据及 ToolCompleted 事件，不自动改变整个 Agent 的终态，允许模型根据业务失败结果继续处理。

策略抛错或返回 null 时，本次执行失败，工具记为 FAILED；已发生的工具副作用不会回滚，平台不重试。调用前授权应由工具或调用管理器处理，不能通过事后的结果判定补做授权。

## 托管执行生命周期

聊天入口统一接收 AgentRequest。文本 answer/answerStream 的第二参为 `Supplier<AgentExecutionLifecycle<Answer>>`；`AgentRuntime.chatResponse/chatResponseStream`、`AgentChatService.chatResponse/chatResponseStream` 和 `AgentRequestContext.callAgent` 的第二参为 `Supplier<AgentExecutionLifecycle<ChatClientResponse>>`。这些入口复用执行器已有的生命周期机制；未传入时保持原有行为。

工厂只创建对象，资源申请放在 `onStart`。执行通过注册表查询、子调用授权和预算检查后才启动钩子；启动失败仍调用 `onError` 和 `close`。同步调用在 `onResult`、`onComplete` 及清理成功后交付响应，任一阶段失败会使执行失败。流式 `onResult` 处理每个原生响应片段，已交付片段不会因后续失败撤回，`onComplete` 可用于最终提交。

钩子串行执行，清理最多一次；取消走 `onCancel` 和 `close`，清理可能晚于取消通知。业务应在清理中核对资源所有权，只释放自己申请成功的资源。模型执行的超时计时不覆盖 `onStart` 和终态清理等待；阻塞式存储/资源调用应由应用设置自身超时，不能把取消视为远端事务回滚。

框架不规定业务资源类型，也不存储钩子的业务状态。应用可用同一机制管理会话、追踪关联、结果入库或事务，观察通知继续使用 `ExecutionEventSink`。

## 扩展原则

新增能力先确认属于跨应用可复用的机制，还是某个应用的决策。前者进入框架；后者通过现有 SPI/钩子实现。仅在现有扩展点无法表达实际变化时增加小而明确的接口，避免为单个项目增加配置分支或通用插件总线。

通用实现和业务适配分别验证：框架测试使用独立工具与结果约定；应用测试验证自己的 SPI 实现及协议兼容。另一应用应能在不修改框架源码的情况下接入。
