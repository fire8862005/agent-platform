# 业务 Agent API 续做：安全 Web、多轮会话与输入消费

1. **公开交付 (`b430244`)。** 真实工具循环先复现默认同步响应公开原始证据，再改为 `AgentPublicAnswer.from(...)`，同时移除默认入口的 `toolGroup` 接线。旧 DTO 只接受一个分组字段，不是任意客户端 Map；专用分组示例继续演示场景选择，不用来授权。应用可通过自己的 advice 继承 `AgentHttpExceptionHandler`，不会因引入依赖自动注册错误处理。内部证据仍用于判断和诊断，应用仍负责工具权限及输入到模型的数据最小化。
2. **普通会话 (`c693290`)。** 用一份 `AgentConversations.Key` 接现有 `AgentClient`，业务不再手工拼记忆键或逐入口添加 Advisor。应用选配 `ChatMemory` 并校验会话访问；框架没有引入历史库、完整轮次事务或保留和删除策略。离线客服样例用 MockMvc、确定性模型和文件型 H2 验证无身份拒绝、同步到流式再回同步的历史、关闭连接并重建后的续聊、不同用户相同会话 ID 隔离，以及默认响应不暴露工具参数及结果。
3. **消费输入 (`4c3e959`)。** 红测复现相同事件重放可让二次调用看似都成功。`TaskRunLifecycle.resumeInput` 加载当前交互，为消费生成独立事件并用 CAS 决出唯一胜者，Booking 和 Legal 都删掉重复校验和调用方事件 ID。JDBC 竞争测试让两次请求都观察到同一输入，验证只落库一条消费事件。Legal 的流式适配在工作区基于既有未提交的 `TaskRunStreamSupport` 改造并通过测试，没有把先前的迁移打包进提交。审批及错误、取消后的恢复仍由业务负责。
4. **验收。** `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify` 验证工作区 14 个模块，720 项 Java 测试通过、无失败，3 项 RuoYi 实机联调测试跳过；不包含 Boot 可执行包重打包。任务改动另导出暂存快照，11 项定向回归通过；前端续传 3 项通过。格式、UTF-8、文档本地路径和差异检查通过；编码工具跳过的 `.http` 文件单独做严格 UTF-8 解码。三项 ub-mode 分析工具因 Tree-sitter 解析器清单下载超时没有产出。Quickstart 和方案追踪保留既有工作区改动，仓库未配置 Git 远端。

在仓库根目录单独运行客服接入样例，不需要登录服务、API key 或在线模型：

```powershell
mvn -o -B -ntp -pl agent-platform-demo-app -am '-Dtest=SupportConversationHttpExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
```

## 续做：多轮工具权限与首版核查

- `13dced5`：客服红测先复现有权限的用户拿不到受限工具；新增 `AgentConversations.request(key, message, trustedToolContext)`，从同一会话键写入执行元数据、隔离记忆并使用应用提供的权限上下文。不新增授权规则或历史存储策略。MockMvc 样例验证同步/SSE 共用请求入口、JDBC 重连、主体隔离及客户端伪造权限无效。
- 同一提交移除了自定义 SSE 示例的客户端 `toolGroup` 接线。分组 profile 回归验证传入 `toolGroup` 仍交付业务终态，但不给模型挂载该分组的工具；专用分组示例及自定义 SSE 协议保留。
- 核查结果见 [交付追踪](../business-agent-api-assessment.md#交付追踪)：P1 与 P2 首版已验收，Booking 全流程没有迁移到流助手。通用错误/取消恢复仍有旧执行写入和重入对账的门槛；审批辅助、自动修复重试和更多媒体不纳入本轮。
- 工作区使用 `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify` 验证 14 个模块：721 项 Java 通过，3 项 RuoYi 实机测试跳过；订票续传前端 3 项通过。格式、`encoding_guard --check-question-runs` 和差异检查通过。`crapper`、`dryer`、`mutator` 的 Java 解析器清单下载被拒，未产出分析报告。Quickstart 和评估方案的本次更新留在原有工作区文档中，未把此前未提交的改动一并提交。

## 续做：服务端选工具组

- `toolGroup` 是应用定义的上下文键，不是框架保留字段或权限凭据。客服样例改用已有组目录和 resolver 复用两套工具。红测确认只传客户端字段时无工具；接入服务端选组后，普通用户在同步和 SSE 请求中自报员工组均只能使用基础工具。默认聊天、自定义 SSE 和专用场景路由的既有行为不变。
- Booking 正常路径在任务状态变更时依次写入 `TASK_STATE_UPDATED`、`INPUT_REQUESTED`，两条都用于回放；现有流助手终态只写一条事件。本轮不删事件、不扩展公共存储接口，也不改变失败/取消后的恢复语义。
- demo-app 及依赖模块的定向 `verify` 通过 11 项回归和 Java 格式检查；本轮变更通过 `encoding_guard --check-question-runs` 和差异检查。三项 ub-mode 分析工具仍因 Java 解析器清单下载被拒未出报告。快速上手与方案追踪只更新工作区，不夹带此前未提交内容。

## 续做：订票断连后的并发写入

- **先复现。** 用真实预算补丁和 H2 阻塞任务写入。在 SSE 适配层取消后，旧实现为下一次提交返回 `start`，而不是 `error` / `INTERACTION_STALE`，说明它在旧工具还可能写入时开放了下一轮。
- **修复。** 每轮两个本地工具共用一个调用门控：结束时拒绝新调用，等已进入的同步回调都退出。正常结束、异常和取消共用一次异步 JDBC 持久化，仍核对活动 run 版本；任务有变更时按顺序保留 `TASK_STATE_UPDATED` 和 `INPUT_REQUESTED`。异常通知不等 JDBC 完成，恢复以任务快照和事件回放为准。不迁移 `TaskRunStreamSupport`，不新增框架 API。
- **验收。** 同一回归验证取消后仍为 `RUNNING`，旧工具退出后保存预算、两条事件各写一次，并能用新交互 ID 发起下一轮。定向 Maven 验收覆盖 Booking Agent、RunFlow、HTTP 控制器和 SSE 服务，合计 33 项 Java 测试；前端续传 3 项通过。`crapper`、`dryer`、`mutator` 因 Java Tree-sitter 解析器清单下载超时或连接被拒，未出报告。
- **边界。** 不回滚已完成写入；工具若不退出，不能自动开放新交互。此修复不覆盖远端异步副作用、跨进程写入隔离、进程重启或持久化失败后的自动对账。

## 续做：由框架跟踪同步工具退出

- **先复现。** 框架红测模拟受管工具阻塞，证明把 SSE 取消直接视为工具退出会提前发出信号；回归再验证取消后拒绝迟到调用、等旧调用返回后发出信号、单次订阅及在 Agent 查找期间取消。
- **接入。** `1dc47f8` 在现有受管工具包装中关闭入口并跟踪在途调用；`AgentClient` 和按 ID 路由的 `AgentRuntime` 同用 `streamExecution(request)`。普通 `answerStream` 接线不变。Booking 删除私有门控、工具包装和信任上下文键，从 `toolsDrained()` 接入原有写回；是否恢复、两条回放事件和 JDBC 调度仍由业务决定。不提供后台/远端异步停止、回滚或自动对账。
- **验收。** 隔离暂存快照通过 36 项 Java 测试及格式检查。工作区 `mvn -o -B -ntp -Djava.io.tmpdir=target/junit-tmp -Dspring-boot.repackage.skip=true verify` 验证 14 个模块，725 项通过、3 项 RuoYi 实机测试跳过；其中 Booking 的断连、回放和新交互续提仍通过。前端回放 3 项通过。格式、`encoding_guard --check-question-runs` 及差异检查通过；`crapper`、`dryer`、`mutator` 因 Java Tree-sitter 解析器清单连接被拒，未出报告。Booking 接线依赖既有未提交的共享 Agent 迁移，接线和工作区文档未混入框架提交；无 Git 远端。
