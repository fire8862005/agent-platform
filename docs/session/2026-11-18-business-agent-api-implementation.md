# 业务 Agent API 方案实施记录

## 目标

依据 `docs/business-agent-api-assessment.md` 落地 API，不保留旧签名兼容层。普通 Agent 维持轻量依赖；任务 Agent 使用共享静态定义和请求级 owner；持久化流只抽象正常完成路径。

## 本轮行动记录

1. 核对方案文档、当日任务记录、请求级 `TaskAgentSupport`、Booking/Legal 样例及任务运行存储契约；确认 demo 模块可在 JDK 22、离线 Maven 下完整编译。
2. 保留并复核已迁移的请求级身份/记忆隔离 API、direct/proposal 补丁工具助手及 Booking/Legal 共享 Agent 重构。
3. 新增 `TaskRunStreamSupport`：订阅时 CAS 启动 run，正常收到 `Complete` 后调用业务决策，再通过单一 `TaskRunStore.transition` 原子保存状态和 event；CAS 或存储失败原样成为流错误，持久化成功后才发送 `InteractionRequested`。拒绝同一 publisher 重复订阅和同一 RUNNING run 的并发启动；不对异常/取消自动回停。
4. 新增流助手测试，验证正常完成交互、Agent 异常不写完成状态、重复启动、完成 CAS 冲突、完成存储失败时不发送交互事件。
5. 将 Legal 样例的真实 `LegalCaseAgent.answerStream` 与流助手组合，验证 RUNNING→WAITING_FOR_APPROVAL 的持久状态变更、交互事件和 event cursor 分页回放。
6. 更新 API Quickstart、能力边界、Booking README 与本实施基准，标记已完成项并明确取消/异常恢复仍归应用所有。
7. 使用 Maven `spring-javaformat:apply` 格式化本次触及的 Java 模块。
8. 收尾复核 `BookingAgent.validateRequest`：`conversationId == null` 表示使用 owner-scoped 默认会话，空白字符串仍拒绝；保留该判断并由同步/流式行为测试覆盖。修复 Legal 隔离测试中的非法 Java 转义后，重新运行定向测试与全量验证。

9. 尝试运行 crapper、dryer 与 mutator --scan；工具均因无法从 GitHub 获取 Tree-sitter Java grammar manifest（连接被拒）而失败，未产生有效指标。

## 验收

- JDK：`C:\Users\roggie\.jdks\corretto-22.0.2`
- 离线 Maven 全量目标测试：`mvn -o -B -ntp -pl agent-platform-demo-app,samples/legal-agent -am -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp test`，11 个 reactor 模块均 `BUILD SUCCESS`；Booking 50 项、Legal 6 项、task-state 63 项及其它依赖模块测试均通过。
- `mvn -o -B -ntp -pl agent-platform-demo-app,samples/legal-agent -am -Dspring-boot.repackage.skip=true -DskipTests verify`：11 个 reactor 模块全部成功，包含 Java 编译与 `spring-javaformat:validate`。
- 格式化后再次运行 task-state 和 Legal 定向测试：TaskAgentSupport、补丁助手、流助手、Legal Agent/Flow 共 6 个 Legal 测试通过，task-state 相关用例通过。
- 全量样例测试命令中，11 个 reactor 模块均 `BUILD SUCCESS`；Booking 50 项、Legal 6 项测试通过，task-state 共 63 项测试通过，demo-app 及其它模块无失败。
- 对本次涉及的 27 个 Java/Markdown 文件运行 `encoding_guard.py --check-question-runs`，全部通过；`git diff --check` 通过。未暂存或提交。

## 未纳入

不把 Booking 的 `doOnError`/`doFinally` 回退迁入通用助手；不宣称取消会停止在途工具；不自动恢复进程崩溃时的 RUNNING；不实现跨 TaskStateStore/TaskRunStore 的审批事务。

## 续做：可直接接入的持久流

1. 对照方案走查公开入口，确认普通 Agent 不需要 `task-state`；有跨轮状态时只需额外接入 `TaskAgentSupport`；还需要持久等待和续传时才增加 run store 与流助手。Booking 的 `null` 会话采用 owner 默认记忆，空白会话仍被拒绝，本轮未修改校验。
2. 先补行为断言再运行 `TaskRunStreamSupportTest`：旧代码在收到 `Complete` 时仍可观察到 `RUNNING`，数据库失败与 CAS 冲突也会提前发布 `Complete`。修复为增量即时转发，暂存 `Complete`，上游正常结束并提交状态和事件后，才对外发送 `Complete` 与可选的 `InteractionRequested`。九个定向测试通过。
3. Legal 把原先测试内的接线移到 `LegalCaseTaskFlow.analyzeMaterials(...)`：入口只接收任务、待处理交互、已保存的材料引用、提交事件 ID 和 Agent 调用。不匹配的交互不会启动 Agent；通过时框架负责两次 CAS 和事件交付，案件阶段及审阅提示由应用决定。集成测试用真实 `answerStream`，覆盖审阅等待持久化和按游标分页回放。
4. 同步方案、能力边界、Quickstart 及 Legal README，说明接入层级与完成事件的持久化约定。未增加兼容层，也未改变异常/取消和重启恢复边界。
5. 针对本轮 Java 变更尝试 `crapper --use-existing-coverage --threshold 10`、`dryer --threshold 0.8` 和 `mutator --scan`，均因 Tree-sitter Java grammar manifest 下载连接被拒而无有效结果。
6. 用 Corretto 22 运行 `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify`，14 个 reactor 模块通过测试与格式验证；Legal 6 项、Booking 47 项，无失败。跳过 Spring Boot 可执行包重打包。
