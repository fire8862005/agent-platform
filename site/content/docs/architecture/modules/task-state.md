---
title: "任务状态与审批"
description: "持久化任务状态、人工交互与事件，并用 CAS、幂等键和回执约束外部操作。"
weight: 50
---

![任务状态与审批架构](/images/architecture/task-state.svg)
{.architecture-light}

![任务状态与审批架构](/images/architecture/task-state-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

本模块包含两种相关但独立的状态流程：TaskRunStore 管等待、输入/审批和事件；TaskOperationExecutor 管已确认外部操作。事件回放不会自动续跑模型，也不会重放外部副作用。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  subgraph RUN[TaskRun：等待与继续]
    R[应用创建或读取运行快照] --> D{本轮是否等待输入或审批？}
    D -->|是| W[CAS 提交 WAITING 与待处理交互]
    W --> U[可信入口提交输入 / 审批]
    U --> N[应用显式构造下一次 AgentRequest]
    N --> R
    D -->|否| T[提交状态与运行事件]
    T --> E[按游标回放事件]
  end
  subgraph OP[外部操作：确认与回执]
    P[保存 PROPOSED 提案] --> C[可信服务端确认并校验版本]
    C --> S[先 CAS 持久化 SUBMITTING 与 operationKey]
    S --> V{认领成功？}
    V -->|否| X[不调用外部操作]
    V -->|是| G[网关只执行本次外部操作]
    G -->|明确回执| F[保存成功或拒绝]
    G -->|结果未知| Q[保存 UNCERTAIN；失败则保留已持久化的 SUBMITTING]
    Q --> A[返回调用方；等待应用后续决定]
    A -. 应用显式调用 reconcile .-> L[按原 operationKey 查询回执]
    L --> F
  end
~~~

### 调用时序：组件怎样交接

下图聚焦 TaskOperationExecutor。只有 SUBMITTING 与 operationKey 已成功持久化、且外部调用已可能发生时，应用才可后续显式调用 reconcile 查询原键；框架不会自动重试 execute 或自动 reconcile。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 已认证业务入口
  participant E as OperationExecutor
  participant S as TaskStateStore
  participant G as OperationGateway
  A->>E: confirm(key, version)
  E->>S: CAS 保存 CONFIRMED 与审批有效期
  A->>E: execute(key, confirmedVersion)
  E->>E: 再验证版本、有效期与领域规则
  E->>S: CAS 保存 SUBMITTING + operationKey
  alt 认领/持久化失败
    S-->>E: 冲突或失败
    E-->>A: 返回失败；不调用 gateway
  else 认领持久化成功
    S-->>E: 认领成功
    E->>G: execute(operationKey, proposal) 一次
    alt 收到明确回执
      G-->>E: SUCCEEDED / REJECTED
      E->>S: CAS 保存终态
    else 超时或结果未知
      E->>S: 尝试保存 UNCERTAIN（失败时已存 SUBMITTING 与原键）
      E-->>A: 返回/报告待核对状态，不重放操作
      opt 应用后续显式请求 reconcile
        A->>E: reconcile(key)
        E->>S: 读取 SUBMITTING / UNCERTAIN 与原 operationKey
        S-->>E: 原操作键
        E->>G: lookup(原 operationKey)
        G-->>E: 当前回执或仍未知
        E->>S: 按回执更新状态
      end
    end
  end
~~~

人工确认只能从可信服务端入口调用。TaskRunStore 的状态与事件在其事务边界内提交；它不与 TaskStateStore 或外部系统组成一个跨存储事务。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **建立运行快照**：记录状态、版本和待处理交互，入口为 `TaskRunStore`。
2. **驱动本轮生命周期**：按版本提交状态和运行事件，入口为 `TaskRunLifecycle`。
3. **统一流式收尾**：排空工具、提交业务决定后再发完成和交互，入口为 `TaskRunStreamSupport`；事件回放由 `TaskRunStore.eventsAfter` 读取。

## 应用需要提供

- 业务状态、字段规则、审批权限和任务归属。
- 持久化 DataSource、幂等操作与回执恢复逻辑。

## 能力边界

存储与事件回放不自动续跑模型。流式运行租约由框架认领、续租并校验写回所有权；进程中断后，应用通过可信入口选择停放、失败或取消，框架再次校验租约到期与版本后提交。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-agent-task-state`。

| 依赖 | 类型 |
| --- | --- |
| [quick-start-boot-spring-ai](/docs/architecture/modules/spring-ai/) | 平台模块 |
| `spring-jdbc` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [TaskRunStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/TaskRunStore.java) | 建立运行快照 |
| [TaskRunLifecycle](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/TaskRunLifecycle.java) | 驱动本轮生命周期 |
| [TaskRunStreamSupport](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/TaskRunStreamSupport.java) | 认领、工具排空、流式收尾与自动续租 |
| [TaskStatePatchExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/TaskStatePatchExecutor.java) | 状态补丁 |
| [TaskOperationExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/operation/TaskOperationExecutor.java) | 操作与审批 |
| [TaskOperationAdapter](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/operation/TaskOperationAdapter.java) | 业务操作接口 |

## 接入与配置

状态独立于聊天窗口，不默认装配。应用定义自己的不可变 DTO，身份从已认证服务端上下文构造 `TaskKey(tenant, subject, taskId)`。taskId 与 conversationId 分开；当前参考适配按所有者隔离，不实现共享任务 ACL。

`TaskStateStore<S>` 提供幂等 create、load、带 expectedVersion 的 save。适配器的 `save` 契约是：仅在存储版本匹配时写入；成功返回的版本必须恰好是 `expectedVersion + 1`；键不存在或版本冲突时抛出 `OptimisticLockingFailureException`。`JdbcTaskStateStore` 通过一条 UPDATE CAS 原子替换 JSON 和 revision。不存在和无权访问在应用边界应映射为一致响应。存储适配不运行模型，也不自动重试业务操作。

需要跨进程等待用户输入或审批时，可选用 `TaskRunStore<S>`。它把任务生命周期、待处理交互和可重放事件放在同一事务边界内；`JdbcTaskRunStore` 使用 `AGENT_TASK_RUN` 与 `AGENT_TASK_RUN_EVENT` 表保存状态和游标。`WAITING_FOR_INPUT`、`WAITING_FOR_APPROVAL` 只表示任务已经安全停放，应用收到可信输入或审批后显式提交下一次 `transition`，再按保存的状态构造新的 `AgentRequest`。重复 `eventId` 且内容相同会幂等返回，旧版本或非法状态跳转会拒绝；框架不会尝试恢复崩溃时正在运行的模型/工具调用，也不会自动重放外部副作用。

`TaskRunLifecycle<S>` 是 `TaskRunStore` 上的轻量接线助手，统一创建、读取、基于观察版本转换和待处理交互校验；它不定义业务阶段、不判定输入/审批内容，也不调度或重新调用 Agent。订票和法律样例分别保留自己的状态 DTO、授权与转换规则，并共享这层存储原语。应用可在一次迁移中附带多个 `TaskRunEventData`，例如先记录任务状态变化、再记录等待输入；框架让两条记录共享同一状态版本并原子提交。

```java
var runs = new JdbcTaskRunStore<>(jdbc, objectMapper, BookingTask.class);
var created = runs.create(key, initialTask, "request-1");
var waiting = runs.transition(key, new TaskRunCommand<>(created.version(),
        TaskRunStatus.WAITING_FOR_INPUT, created.state(),
        TaskRunInteraction.input("destination", "请提供目的地"),
        List.of(new TaskRunEventData("question-1", "INPUT_REQUESTED", "请提供目的地")), null));
// 应用把 waiting.pendingInteraction() 返回给客户端；下一次请求从认证主体重载 runs.load(key)。
var resumed = runs.transition(key, new TaskRunCommand<>(waiting.version(), TaskRunStatus.RUNNING,
        taskWithDestination, null,
        List.of(new TaskRunEventData("answer-1", "USER_INPUT_RECEIVED", "Osaka")), null));
var replay = runs.eventsAfter(key, lastCursor, 100);
```

该协议负责持久化任务交互和事件续传，并提供流式运行租约；队列调度、超时唤醒、人工审批策略、向外部消息系统发布事件和业务副作用幂等由应用或工作流系统提供。

### 统一流式收尾与运行租约

`TaskRunStreamSupport` 把通用顺序放在框架里：订阅时 CAS 认领，认领成功才创建 Agent 执行；校验 `Start → Delta → Complete` 的顺序与 executionId；暂存候选 `Complete`，待上游正常结束、同步工具排空后提交业务决定，最后交付 `Complete` 和持久化快照对应的 `InteractionRequested`。持久化失败不会交付这两个终态事件，已经发出的 Delta 不会回滚。一个返回流只允许订阅一次。

流式调用统一使用 `stream` 或 `resumeInput`，把 `AgentStreamExecution` 交给 `ManagedExecution.from(execution)`。框架在错误和取消时也等待工具退出，再调用业务的 `TerminationPolicy`；返回 `Update` 表示停放/失败等决定，返回 null 表示保留现状。旧认领版本已经变化时不调用旧策略；处置提交仍经过 CAS。取消后不会再向断开的订阅发事件，清理失败会记录日志；原执行错误保留，清理错误附加为 suppressed。两个入口统一要求执行事件和独立的工具排空信号。

业务回调只计算状态与事件，不调用外部写接口，也不自行提交运行迁移。例如 Booking 的纯 `parkForInput` 决定是否追加 `TASK_STATE_UPDATED`，再追加 `INPUT_REQUESTED`，框架一次原子迁移提交整个批次。Legal 选择分析中断后保留 `RUNNING`，而成功分析后等待复核；框架不把所有中断都猜成 `FAILED`。

装配流式执行时配置运行租约：

```java
var store = new JdbcTaskRunStore<>(jdbc, objectMapper, RunState.class);
var streams = new TaskRunStreamSupport<>(store, instanceId, Duration.ofSeconds(30));
```

同一构造入口开启初次认领、输入恢复的租约与自动续租，不需要业务给每条流接定时器。租约包含 owner、随机 token 和到期时间；续租不递增业务版本、不追加事件。正常结束清除租约，续租失败取消 Agent，旧 token 或已到期 token 不能再提交新状态。token 只留在可信服务端，不投影给模型，不放进客户端事件。流式执行必须配置实例 ID 与租约时长。显式生命周期迁移独立使用，不启动 Agent 或续租定时器。

可信入口可调用 `TaskRunStore.expiredRuns(tenant, subject, limit)` 发现某主体下过期运行，再调用 `streams.recoverExpired(key, observed -> update)` 提供处置决定；底层 `recover` 再次检查旧版本、token 与到期条件，多个恢复者只有一个能提交。恢复只允许等待输入、等待审批、失败或取消，不启动模型、不重复外部调用。Booking 本地 Web 装配已开启 30 秒租约；初始化不再无条件重开已有 `RUNNING`，核对后显式调用 `recoverInterrupted`。

数据库直接使用 `task-state-schema.sql` 初始化当前表结构，包含租约三列和到期索引。框架面向全新接入，不提供旧表升级脚本或历史摘要兼容分支。租约使用注入的 Clock，部署实例需保持时钟同步；各存储调用仍应配置数据库超时。

租约只阻止旧执行者向 TaskRun 写入新结果，不能撤销已经发出的远端调用，也不能阻止与 TaskRun 分离的 TaskStateStore 或外部系统自行写入。外部副作用继续通过 `TaskOperationExecutor` 的 operationKey、下游幂等与回执核对处理；这不构成分布式事务或 exactly-once 承诺。

```java
var states = new JdbcTaskStateStore<>(jdbc, objectMapper, BookingTask.class);
var tasks = TaskAgentSupport.of(states, snapshot -> renderPermittedTaskFields(snapshot.state()));
var agent = factory.builder("booking", clientBuilder)
    .context(contextBudgetAdvisor, tasks.stateSource())
    .build();
var request = tasks.request(owner, conversationId, message);
```

每次模型调用加载最新状态并替换上一版投影，保留基础 SystemMessage、历史和工具协议。低层 `TaskStateAdvisor` 必须位于原生 ToolCallingAdvisor 之后、ContextBudgetAdvisor 之前；请求使用 `ToolCallingChatOptions`，并提前绑定下述请求独立的状态槽；Spring AI 2 已移除内部工具执行开关，低层手工装配仍须保证每轮经过此 Advisor。手工接线不能在预算检查之后修改输入。业务 Agent 建议优先使用下文的 `TaskAgentSupport` 请求级 API；本节手工接线仅作为需自定义 Advisor 生命周期时的低层逃生口。状态加载器、投影器必须线程安全，外部存储应设置自身超时；流式加载在 boundedElastic 调度。

`TaskStateAdvisor.STATE_CONTEXT_KEY` 必须提前绑定请求独立的 `TaskStateSlot`。Advisor 每次模型调用更新其快照，工具用 `((TaskStateSlot) context.getContext().get(STATE_CONTEXT_KEY)).snapshot()` 读取本轮模型所见版本。原生 ToolCallingAdvisor 执行工具时使用外层请求，不能依赖后置 Advisor 替换 options 的 Map 来传播上下文；共享引用解决浅复制边界，不能跨请求复用。模型只看到投影文本，凭据不能进入投影。工具执行前仍应核对数据库中的最新状态及版本；发往 MCP 的上下文继续采用显式白名单。

`task-state-schema.sql` 是 H2 已验证的参考 DDL，由应用迁移工具显式执行。生产数据库类型、JSON schema 版本迁移、加密、清理、索引、连接池及备份由接入应用配置和验证。存储复用不可变的 Jackson 3 ObjectMapper，定制模块通过 mapper builder 配置；写入前检验可反序列化，应用 DTO 构造器负责业务校验，历史数据升级需迁移。

该模块不提供业务状态机、自动槽位抽取、长期偏好记忆、分布式任务调度或跨系统事务。状态恢复不等于工具副作用恢复，具体接入见订票样例。

### 任务对话的两种接法

- 轻量上下文：`TaskAgentSupport.withMemory(store, projection, namespace, memory)` 配合 `.apply(tasks.memory())` 和 `tasks.request(owner, chat, text)`。记忆按应用命名空间、租户、主体、任务和聊天隔离，原生记忆可能留下半轮消息。
- 仅提交审核后的完整问答：以 `TaskAgentSupport.of(store, projection)` 创建支持对象，用 `TaskAgentSupport.historyId(owner, chat)` 作为 `ConversationHistoryStore.Key` 的会话字段，租户和主体仍单独传入。安装 `.apply(ConversationSupport.scoped(history, namespace, recentTurns).history(...))` 后用 `tasks.persistentRequest(owner, chat, turnId, text)` 发起请求。两种模式互斥，详见[设备报修](/docs/samples/repair-assistant/)。

### 有副作用任务操作协议

下游提交不需要模型提供参数时，用 `TaskOperationTool.create(name, description, tasks, service::submit, this::publicView, maxOutputChars)`。模型只能传 `{}`，框架从可信工具上下文取 `TaskKey` 和模型所见版本。业务服务仍须复核权限、确认与版本；投影函数只返回允许模型看到的字段。人工确认不注册为工具。

`TaskAgentSupport` 本身不绑定 owner，可与共享 Agent 配置一起复用；请求显式传入已认证的 `TaskKey`，每次调用/订阅都创建独立 `TaskStateSlot`，且默认记忆 ID 已纳入 owner 命名空间。构建 `AgentClient` 时，通过 `factory.builder(id, clientBuilder).context(budget, tasks.stateSource(), extraSources...)` 将任务状态来源与其他业务来源统一交给受管工具循环与预算 Advisor，避免重复安装。`support.request(owner, message)` 或 `support.request(owner, conversationId, message)` 生成请求，工具从可信 `ToolContext` 通过 `support.owner(toolContext)`、`support.observedSnapshot(toolContext, State.class)` 和 `support.observedUserMessage(toolContext)` 读取本轮数据。它不会替应用做身份认证、记忆配置或工具授权。

`context(...)` 可同时组合 `tasks.stateSource()` 与应用自定义的 `ContextSectionSource`，用于逐模型回合装配用户画像、任务外的可信业务事实等内容：

```java
var agent = factory.builder("order", clientBuilder)
    .context(contextBudget, tasks.stateSource(),
        ContextSectionSource.fromContext("user-profile", context ->
            java.util.Optional.ofNullable((String) context.get("app.user-profile"))))
    .build();
var additionalContext = Map.of("app.user-profile", profileService.loadSummary(owner));
var request = tasks.request(owner, message, additionalContext);
```

`of` 用于必需内容，`optional` 表示来源本轮可能返回 `Optional.empty()`；它有内容时仍然是必需上下文。`fromContext` 可读取可信 `toolContext`。只有内容即使已加载、在预算不足时仍允许丢弃，才追加 `omittableUnderBudget(priority)`；两者语义独立，可按示例组合。每轮工具调用后来源都会重新加载，上一轮由同一来源注入的段会先移除；预算 Advisor 随后检查包含这些内容的完整 prompt。来源 ID 在一次装配中必须唯一，返回的文本不能为 null 或空白。来源的数据访问、授权、字段投影与超时由应用负责；只返回模型确实需要的字段，不放入凭据。共享 Agent 的来源闭包不要捕获某个请求的 owner；owner 相关内容应从本轮请求的 `additionalContext` 读取。该扩展不自动抽取对话事实，也不替代独立任务状态存储或 RAG 检索。

上下文段默认必需。只有明确可丢弃的附加提示才调用 `source.omittableUnderBudget(priority)`；数字越小越先省略。最终预算检查会逐段重新估算，删除记录通过 `ContextBudgetAdvisor` 的 `ContextBudgetDecision` observer 提供，仅含估算值、段 ID 和是否通过，不含文本。若必需内容仍超限，请精简检索结果或状态投影并重新发起请求；框架不会自动摘要或截断它们。

`TaskOperation<P>` 是可嵌入业务 DTO 的有副作用操作状态；`TaskOperationExecutor` 提供 `confirm / execute / reconcile`。确认绑定 proposal、确认后的任务 revision 和有效期；执行时重新运行应用校验，先 CAS 写入 SUBMITTING 与随机 operationKey，再调用 `OperationGateway`。异常、PENDING、ABSENT 不会自动重试，恢复只查询下游回执。Adapter 负责读写 operation 和业务 validate；不变量须在业务状态 DTO 自身保证。

```java
var tasks = TaskAgentSupport.of(store, this::allowedProjection);
var agent = factory.builder("order", clientBuilder)
    .context(contextBudgetAdvisor, tasks.stateSource())
    .build();
var request = tasks.request(owner, message);
long observedVersion = tasks.observedVersion(toolContext);

var adapter = TaskOperationAdapter.of(OrderTask::operation, OrderTask::withOperation, this::validateOrder);
var gateway = OperationGateway.of(this::executeOrder, this::lookupOrderReceipt);
var executor = new TaskOperationExecutor<>(new TaskOperationExecutor.Dependencies<>(
        store, adapter, gateway, clock, approvalLifetime));
executor.execute(owner, observedVersion);
```

`TaskAgentSupport`、`TaskOperationAdapter` 和 `OperationGateway` 均为领域无关的通用 API；静态 `of` 工厂用方法引用/短 Lambda 完成常见接线。应用仍拥有状态 DTO、业务校验和外部系统客户端，不需要实现 booking 专用接口。只读问答 Agent 无需引入 `TaskOperationExecutor`。具体失败语义见 `state/operation/` API 与 `samples/booking-agent`。跨数据库 exactly-once 不可由本框架保证；必须由下游实现同键幂等和回执查询。

### 类型化任务状态补丁

`TaskStatePatch<P>` 把应用解析好的变更与模型所见 `expectedVersion` 绑定。按并发语义选择一种写入入口：不允许基于新状态合并、陈旧版本就要求重新读取/确认时，使用 `TaskStatePatchExecutor<S, P>`；需要比较模型观察态和最新状态、给出字段级冲突或由应用批准安全重基时，使用 `TaskStatePatchCoordinator<S, P>`。同一个更新路径不需要先后包两者。

```java
record OrderChange(String destination, Integer budget) {}

var patches = new TaskStatePatchExecutor<Order, OrderChange>(store, (current, change) -> {
    if (change.destination() == null && change.budget() == null)
        throw new IllegalArgumentException("clarification required");
    return new Order(change.destination() == null ? current.destination() : change.destination(),
            change.budget() == null ? current.budget() : change.budget(), current.orderId());
});
TaskSnapshot<Order> updated = patches.apply(owner, new TaskStatePatch<>(observedVersion, parsedChange));
```

`TaskStatePatchCoordinator` 额外接收工具调用对应的观察快照，reviewer 同时拿到观察态、最新态和类型化变更：

```java
var patches = new TaskStatePatchCoordinator<Order, OrderChange>(store, (observed, current, change) -> {
    if (change.destination() == null)
        return new TaskStatePatchResolution.ClarificationRequired<>(List.of("请提供目的地"));
    if (observed.version() == current.version())
        return new TaskStatePatchResolution.Apply<>(
                new Order(change.destination(), current.state().budget()));
    if (observed.state().destination().equals(current.state().destination()))
        return new TaskStatePatchResolution.Rebase<>(
                new Order(change.destination(), current.state().budget()), "目的地未被其他请求修改");
    return new TaskStatePatchResolution.Conflict<>(List.of("destination"), "目的地已被其他请求修改");
});
var tasks = TaskAgentSupport.of(store, this::projectOrderState);
// 在模型工具回调中，从可信 ToolContext 读取这个请求所见状态，不要在此重新读取最新状态冒充观察态。
TaskSnapshot<Order> observedSnapshot = tasks.observedSnapshot(toolContext, Order.class);
TaskStatePatchResult<Order> result = patches.apply(owner, observedSnapshot,
        new TaskStatePatch<>(observedSnapshot.version(), parsedChange));
```

reviewer 必须是确定性的应用纯函数：它定义字段省略语义、冲突检测、重基合并和领域约束。只有显式 `Rebase` 允许将旧提议合并到更新后的状态；无冲突重基仍会在结果中保留原因。结果通过 `Applied`、`ClarificationRequired`、`Conflict`、`Rejected` 明确表达，由应用转换为用户提示或工具结果。CAS 窗口内再次并发写入会返回带最新快照的 `Conflict`，不自动重审或重试。自然语言解析由模型和业务适配器负责：业务适配器应校验结构化提议的字段、原文证据、类型和值，再转换为领域补丁。`FieldDefinition` 可注册纯字段归一化器，将已验证的字符串值转换为领域规范值；无法归一化时返回澄清，框架不会为任何业务维护关键词词典。task-state 不包含订票语义。reviewer 不得执行外部副作用；下单、提交等动作使用 `TaskOperationExecutor`。


## 继续阅读

- [任务、审批与恢复](/docs/scenarios/07-task-state-approval-recovery/)
- [执行钩子](/docs/concepts/execution-hooks/)
