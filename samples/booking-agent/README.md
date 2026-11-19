# 复杂任务样例：订票状态与恢复

先阅读[快速开始的任务接入](../../docs/api-quickstart.md#4-有业务状态时再接任务模块)。本例让最近消息随窗口淘汰，同时把日期、地点、人民币总预算、方案、确认和业务操作键保存到独立任务表。只用本地 H2 航空模拟器，不连接真实航空公司或支付系统。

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

模型只负责从原话提取日期字段和值，不推断“下周五”等表达对应的具体日期；`BookingAgent` 不接收当前日期/时区作为自然语言换算上下文。`BookingService` 默认只接受 ISO-8601，其他表达会得到 `YYYY-MM-DD` 澄清且不写入任务。确有业务需求时，应用通过同一个字段名到 normalizer 的 map 覆盖 `date` 的归一化函数；预算、地点等字段也使用相同入口，不再为每个字段创建专用 Resolver。模型调用 `amend_booking_constraints` 时提交字段级 `TaskStatePatchProposal`：每个字段包含 `status`、`value` 和 `evidence`；缺失或歧义由业务工具生成澄清，明确且合法的值才转换为 `ConstraintPatch`。`BookingService` 负责最终日期、金额、地点、未来日期和版本冲突校验。默认构造器使用 UTC，生产接入应传入业务所用时区的 `Clock`。日期、预算和地点的解释均属于业务配置，task-state 只提供通用的字段归一化扩展点，不包含订票语义。

业务可用一个 map 同时覆盖多个已注册字段，例如 `new BookingService(store, airline, businessClock, Map.of("date", input -> parseDateByBusinessRule(input.value(), LocalDate.now(businessClock)).map(LocalDate::toString), "destination", input -> resolveAirportCode(input.value())))`。这里的解析和地点查询函数由业务应用自己实现；未知字段名会在服务创建时被拒绝。

字段扩展使用 task-state 的显式注册 API，不使用全局 `ServiceLoader` 或 Spring 自动发现：业务为每个允许的字段创建 `TaskStatePatchProposalValidator.FieldDefinition`（字段描述、缺失/歧义问题和可选 normalizer），再把字段 map 与自己的 patchFactory 交给 `TaskStatePatchProposalValidator`。这样字段释义、字段集合和领域补丁始终属于业务；框架统一执行 schema、evidence、状态、归一化、澄清和边界校验。订票 demo 的 `BookingService` 在此 API 上提供默认字段，并允许用 normalizer map 覆盖已注册字段。

订票 HTTP 入口使用框架已有的 `AgentSseEventMapper` 扩展点做业务错误映射：`BookingSseEventMapper` 将模型结构化提议失败转换成用户可理解的提示，原始 `EvidenceRecord` 仍保留在服务端执行结果和日志中，页面只渲染 `notice`，不会把内部异常或原始模型参数作为对话内容展示。

本例直接复用 task-state 模块的 `TaskAgentSupport`（Runtime 上下文和 Advisor 接线）与 `TaskOperationExecutor`（人工确认、版本/期限绑定、CAS 占位、操作键及回执恢复）。`BookingService` 只保留航线、日期、报价有效期、预算等订票规则，并用 `TaskOperationAdapter.of`、`OperationGateway.of` 接上自己的 DTO 和航空客户端。相同函数式接线可用于点餐、退款、法律材料提交等领域，不需要引入订票代码或复制确认与不确定回执状态机。

`BookingTool` 只接受严格的空 JSON 对象 `{}`。不挂载确认、身份选择或任意状态写入工具；不是靠提示词要求模型自觉遵守。TaskKey 从已认证服务端入口构造，当前样例没有 Web 登录系统；HTTP 应用接入现有认证主体和 ACL 的方式见[请求、身份和信任边界](../../docs/architecture.md#2-请求身份和信任边界)。`BookingAgentFactory` 复用应用注入的执行器和 Client Factory，仅创建一次共享 Agent 定义；每次请求通过 `TaskAgentSupport.request(owner, ...)` 显式绑定 owner，工具从可信 `ToolContext` 读取身份；演示窗口在进程内，进程重启保留任务状态，不保留聊天记录。

`BookingRunFlow` 将 `TaskRunStore` 和 `TaskRunLifecycle` 接入订票流程，记录等待补充出行信息、等待审批、明确恢复与终态事件。本例的交互步骤由 `BookingRunFlow` 组织；Web 流由 `BookingAssistantService` 处理收尾与回放，不使用 `TaskRunStreamSupport`。生命周期存储和 CAS 是框架能力；订票阶段、约束和订单操作仍由 `BookingRunFlow`、`TaskStateStore`、`BookingService` 管理。交互答复先经过应用校验并保存到业务状态，再解除输入等待。事件负载只包含交互 ID 或业务任务 ID，不保存输入正文。服务端必须用认证身份构造 `TaskKey`，并由应用决定何时启动后续 Agent 调用。

demo-app 另提供一个自然语言 UI 作为接入样例：它将本地演示主体绑定到 `BookingAgent`，从 `/api/booking/stream` 接收回复，并通过任务快照和 `Last-Event-ID` 事件回放更新只读摘要。页面不提供字段编辑。演示以固定单一 owner 和 H2 文件库运行；生产应用应替换成认证主体、租户隔离和自己的迁移/存储配置。此订票对话仍是单一状态机，不需要 LiteFlow；完整的定时调度、跨服务重试或补偿出现后，再评估 Temporal 或 BPMN 引擎。

原生 ToolCallingAdvisor 使用外层 ToolContext，因此 `TaskStateSlot` 在请求进入工具循环前创建，后置状态 Advisor 每轮刷新同一个引用；不能用单例保存这个引用。工具读取其中的模型所见版本，业务服务再检查最新数据库版本。只有先 CAS 成功的提交者能调用下游。

## 运行

在仓库根目录使用 JDK 21+：

```powershell
mvn -pl samples/booking-agent -am test
mvn -pl samples/booking-agent -am install -DskipTests
mvn -f samples/booking-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.booking.BookingDemo'
mvn -f samples/booking-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.booking.BookingRunDemo' '-Dexec.args=start target/booking-run-manual'
mvn -f samples/booking-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.booking.BookingRunDemo' '-Dexec.args=answer target/booking-run-manual'
mvn -f samples/booking-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.booking.BookingRunDemo' '-Dexec.args=approve target/booking-run-manual'
```

BookingDemo 使用确定性 ChatModel 展示真实 Spring AI 工具循环，程序明确模拟用户确认。当前工作目录下 `target/booking-demo/` 生成 tasks、airline 两个独立文件库，末行 JSON 给出服务端状态。再次运行显示同一订单，不重复提交；演示订单固定 taskId。BookingRunDemo 的 `start`、`answer`、`approve` 分三次启动，分别停在输入等待、审批等待和完成状态；它使用固定的模拟答复/审批，不提供 HTTP 身份认证或用户界面。三次调用必须使用相同工作目录参数，示例使用 `target/booking-run-manual/`；完成后如需重演，改用新的目录。它验证进程重建后的状态恢复和事件分页；不带参数的 `all` 在一次运行中顺序演示三个阶段。真实模型可通过 `BookingAgentFactory` 接入，仍需单独评估抽取、歧义澄清和工具选择。

测试覆盖 100 轮窗口淘汰、跨会话、同步/流式状态刷新、日期单改、预算/路线/日期/过期校验、旧确认、并发提交、身份隔离、恶意参数、结果投影、下游不确定结果恢复，以及输入/审批等待重建、用户决定校验、事件游标续传和 BookingRunDemo 跨阶段重启。Maven 验收报告在本模块 `target/surefire-reports/`；框架与样例的恢复边界见[架构文档](../../docs/architecture.md#5-正常结束断连与恢复)。

## 恢复契约

AirlineGateway 必须提供持久化幂等与回执查询：同 key 同 payload 返回原结果，同 key 异 payload 拒绝。模拟器使用独立数据库与唯一键；下游事务不与任务表共享。没有这些下游能力时，客户端无法凭自己的状态表保证不重复下单。

SUBMITTING/UNCERTAIN 只允许查询核实；ABSENT 可能代表尚未可见，不能推断“从未下单”。本例有意不自动重送；长期无回执交给人工或经业务验证的恢复流程。查询失败原样报错并保留原状态。并发 reconcile 的 CAS 冲突需要重读，不应重放 purchase。此方案不声称跨系统 exactly-once，也不提供通用持久化工作流。

`AgentClient.Answer` 是模型摘要与调用证据，不是订单回执。展示订单是否成功必须读取 BookingService.reconcile 或 TaskStateStore 的状态；模型可能答错。生产适配还需处理真实库存/价格竞态、退款补偿、服务鉴权、数据库迁移、超时与人工核查界面。
