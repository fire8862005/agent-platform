# 可选任务状态模块

状态独立于聊天窗口，不默认装配。应用定义自己的不可变 DTO，身份从已认证服务端上下文构造 `TaskKey(tenant, subject, taskId)`。taskId 与 conversationId 分开；当前参考适配按所有者隔离，不实现共享任务 ACL。

`TaskStateStore<S>` 提供幂等 create、load、带 expectedVersion 的 save。`JdbcTaskStateStore` 通过一条 UPDATE CAS 原子替换 JSON 和 revision，冲突抛出 OptimisticLockingFailureException。不存在和无权访问在应用边界应映射为一致响应。存储适配不运行模型，也不自动重试业务操作。

```java
var states = new JdbcTaskStateStore<>(jdbc, objectMapper, BookingTask.class);
var snapshot = states.create(key, initialState);
var updated = states.save(key, new StateUpdate<>(snapshot.version(), nextState));
var advisor = new TaskStateAdvisor<>(() -> states.load(key),
    current -> renderPermittedTaskFields(current));
// 每次调用/流式订阅创建独立引用；不能把它注册成单例。
var request = AgentRequest.builder(message)
    .toolContextFactory(() -> Map.of(TaskStateAdvisor.STATE_CONTEXT_KEY,
        new TaskStateSlot<BookingTask>()))
    .build();
```

每次模型调用加载最新状态并替换上一版投影，保留基础 SystemMessage、历史和工具协议。TaskStateAdvisor 必须位于原生 ToolCallAdvisor 之后、ContextBudgetAdvisor 之前；只有显式关闭模型内部工具执行的请求才被接受。推荐显式挂载上述三个 Advisor，且不在预算检查之后修改输入。状态加载器、投影器必须线程安全，外部存储应设置自身超时；流式加载在 boundedElastic 调度。

`TaskStateAdvisor.STATE_CONTEXT_KEY` 必须提前绑定请求独立的 `TaskStateSlot<S>`。Advisor 每次模型调用更新其快照，工具用 `((TaskStateSlot<?>) context.getContext().get(STATE_CONTEXT_KEY)).snapshot()` 读取本轮模型所见版本。原生 ToolCallAdvisor 执行工具时使用外层请求，不能依赖后置 Advisor 替换 options 的 Map 来传播上下文；共享引用解决浅复制边界，不能跨请求复用。模型只看到投影文本，凭据不能进入投影。工具执行前仍应核对数据库中的最新状态及版本；发往 MCP 的上下文继续采用显式白名单。

`task-state-schema.sql` 是 H2 已验证的参考 DDL，由应用迁移工具显式执行。生产数据库类型、JSON schema 版本迁移、加密、清理、索引、连接池及备份由接入应用配置和验证。ObjectMapper 在构造时复制，不在共享实例上动态注册模块；写入前检验可反序列化，应用 DTO 构造器负责业务校验，历史数据升级需迁移。

该模块不提供业务状态机、自动槽位抽取、长期偏好记忆、分布式任务调度或跨系统事务。状态恢复不等于工具副作用恢复，具体接入见订票样例。
