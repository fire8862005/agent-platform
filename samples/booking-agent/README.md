# 复杂任务样例：订票状态与恢复

先阅读 [Agent 接入路线](../../docs/agent-capabilities.md)。本例让最近消息随窗口淘汰，同时把日期、地点、人民币总预算、方案、确认和业务操作键保存到独立任务表。只用本地 H2 航空模拟器，不连接真实航空公司或支付系统。

## 执行边界

```text
已认证 owner -> TaskKey(tenant, subject, taskId)
create -> DRAFT -> select(服务端报价) -> QUOTED
confirm(服务端人工确认入口，expectedVersion) -> CONFIRMED
模型调用 -> TaskStateAdvisor 刷新状态投影与本次 TaskStateSlot
零参数工具 -> 再读数据库、核对模型所见版本/预算/日期/路线/有效期
CAS 保存 SUBMITTING + operationKey -> 下游 purchase
  成功回执 -> BOOKED；拒绝 -> REJECTED；异常/未确定 -> UNCERTAIN
重启 -> reconcile(operationKey) 查询回执 -> 恢复状态，不重新下单
```

`BookingService.amend` 用严格版本入口演示 `TaskStatePatchExecutor`：陈旧版本需要重新读取和确认；用模型观察快照的入口演示 `TaskStatePatchCoordinator`：只有应用判断补丁字段未冲突时才显式重基。它们是两种并发策略，接入时按业务语义选用，不必串接。协调器还演示歧义拒绝和逐字段冲突。补丁中 null 表示保留字段，空补丁拒绝；任何约束更新都清空方案及确认。开始提交后禁止修改/换方案。自然语言中日期或地点不明确时，接入应用应先澄清，不能直接构造补丁。报价以服务端 Gateway 为准，`BigDecimal` 表示订单总价，禁止模型传入票价冒充事实。报价变化或过期需要重新选择和确认。

本例直接复用 task-state 模块的 `TaskAgentSupport`（Runtime 上下文和 Advisor 接线）与 `TaskOperationExecutor`（人工确认、版本/期限绑定、CAS 占位、操作键及回执恢复）。`BookingService` 只保留航线、日期、报价有效期、预算等订票规则，并用 `TaskOperationAdapter.of`、`OperationGateway.of` 接上自己的 DTO 和航空客户端。相同函数式接线可用于点餐、退款、法律材料提交等领域，不需要引入订票代码或复制确认与不确定回执状态机。

`BookingTool` 只接受严格的空 JSON 对象 `{}`。不挂载确认、身份选择或任意状态写入工具；不是靠提示词要求模型自觉遵守。TaskKey 从已认证服务端入口构造，当前样例没有 Web 登录系统。`BookingAgent` 为一个已绑定任务创建 Runtime，可跨 conversationId 继续任务；演示窗口在进程内，进程重启保留任务状态，不保留聊天记录。

原生 ToolCallingAdvisor 使用外层 ToolContext，因此 `TaskStateSlot` 在请求进入工具循环前创建，后置状态 Advisor 每轮刷新同一个引用；不能用单例保存这个引用。工具读取其中的模型所见版本，业务服务再检查最新数据库版本。只有先 CAS 成功的提交者能调用下游。

## 运行

在仓库根目录使用 JDK 21+：

```powershell
mvn -pl samples/booking-agent -am test
mvn -pl samples/booking-agent -am install -DskipTests
mvn -f samples/booking-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.booking.BookingDemo'
```

BookingDemo 使用确定性 ChatModel 展示真实 Spring AI 工具循环，程序明确模拟用户确认。当前工作目录下 `target/booking-demo/` 生成 tasks、airline 两个独立文件库，末行 JSON 给出服务端状态。再次运行显示同一订单，不重复提交；演示订单固定 taskId。真实模型通过 `BookingAgent(Dependencies, ChatModel)` 接入，需单独评估抽取、歧义澄清和工具选择。

测试覆盖 100 轮窗口淘汰、跨会话、同步/流式状态刷新、日期单改、预算/路线/日期/过期校验、旧确认、并发提交、身份隔离、恶意参数、结果投影，以及“下游成功响应丢失”“下游成功本地写入失败”后的重建恢复。Maven 验收报告在本模块 `target/surefire-reports/`，红绿与质量记录见 [实施日志](../../docs/session/2026-11-12-task-state-implementation.md)。

## 恢复契约

AirlineGateway 必须提供持久化幂等与回执查询：同 key 同 payload 返回原结果，同 key 异 payload 拒绝。模拟器使用独立数据库与唯一键；下游事务不与任务表共享。没有这些下游能力时，客户端无法凭自己的状态表保证不重复下单。

SUBMITTING/UNCERTAIN 只允许查询核实；ABSENT 可能代表尚未可见，不能推断“从未下单”。本例有意不自动重送；长期无回执交给人工或经业务验证的恢复流程。查询失败原样报错并保留原状态。并发 reconcile 的 CAS 冲突需要重读，不应重放 purchase。此方案不声称跨系统 exactly-once，也不提供通用持久化工作流。

`AgentClient.Answer` 是模型摘要与调用证据，不是订单回执。展示订单是否成功必须读取 BookingService.reconcile 或 TaskStateStore 的状态；模型可能答错。生产适配还需处理真实库存/价格竞态、退款补偿、服务鉴权、数据库迁移、超时与人工核查界面。
