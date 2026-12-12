---
title: 订票助手：确认之后怎样可靠提交
description: 沿着收集条件、选择报价、人工确认与回执恢复，理解一个会产生订单的 Agent。
weight: 50
linkTitle: 订票助手
---

> 用户：我想去上海，预算两千元。日期稍后确定。

这个请求无法在一轮完成。接下来用户会补日期、比较方案、改目的地，最后确认一份报价。助手需要记住的不只是聊天内容，还有会影响下单的业务条件。

本样例把这些条件保存到任务表，使用 PostgreSQL 中的本地航空模拟器演示下单与回执。它不连接真实航空公司或支付；先按[数据库指南](/docs/reference/database/)准备公共 PG 和私有连接，就可以观察完整过程。

## 对话可以淘汰，出行条件要留下

用户几十轮之前说过的预算，可能已经离开模型窗口。`BookingTask` 独立保存日期、地点、人民币总预算、方案、确认和操作键，模型每轮接收当前状态投影。历史用来理解追问，任务状态决定能做什么。

模型调用 `amend_booking_constraints` 时，先为每个字段提出带 `status/value/evidence` 的结构化提议。业务工具处理缺失和歧义，只有明确合法的值才转成 `ConstraintPatch`，再由 `BookingService` 检查金额、地点、未来日期与版本。

日期尤其容易被误解。当前 `BookingAgent` 不接收用于相对日期换算的当前日期与时区；`BookingService` 默认接受 ISO 日期，遇到“下周五”会要求补充 `YYYY-MM-DD`，不直接写入。需要支持相对日期时，再通过业务 normalizer 和明确的 `Clock` 扩展。

## 报价和确认，必须属于同一个版本

> 用户：就选这个方案，确认购买。

“这个方案”必须对应服务端取得的报价及其有效期。总价用 `BigDecimal` 表示，由 Gateway 提供，不能由模型传入一个价格充当事实。确认也要绑定当前方案和预期版本。

用户一旦修改日期、预算或路线，原方案和确认都会清空。报价变更或过期，要重新选择并确认；开始提交之后，则禁止继续改条件或换方案。这样，之前的一句同意才不会被用来授权一个已经变化的订单。

~~~mermaid
flowchart TD
  D[收集并校验条件] --> Q[选择服务端报价]
  Q --> C[人工确认当前版本]
  C --> S[CAS 保存提交状态与操作键]
  S --> P[调用下游 purchase]
  P --> B[成功或明确拒绝]
  P --> U[结果不确定]
  U --> R[按同一操作键查询回执]
~~~

提交工具只接受严格空对象 `{}`。身份、确认、价格和任意状态写入都不作为模型可随意传入的参数；工具从可信上下文取 owner 和模型所见版本，Service 再读最新数据库状态后核对。只有 CAS 占位成功的请求才能调用下游。

## 先跑基础演示 {#运行}

在仓库根目录使用 JDK 25，安装依赖后运行基础 CLI：

~~~powershell
mvn -pl samples/booking-agent -am test
mvn -pl samples/booking-agent -am install -DskipTests
./scripts/run-pg-sample.ps1 -Sample booking
~~~

[BookingDemo](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingDemo.java) 使用预设模型触发真实 Spring AI 工具循环，并模拟用户确认。看输出时，重点观察任务何时进入已报价、已确认和提交状态，而不只看模型的摘要。

Web 接入样例位于 demo-app，使用 `/api/booking/stream`、任务快照和 `Last-Event-ID` 更新只读摘要。它绑定固定本地 owner，页面不提供字段编辑；生产要替换为认证主体、租户隔离和自己的迁移配置。Web、基础 CLI 和跨阶段 CLI 使用独立 schema，避免演示任务键互相覆盖。

## 提交后断开，先查回执 {#恢复契约}

假设下游已经买票成功，网络却在回执返回前断开。此时把请求再发一遍，可能买出第二张票。样例先保存 `SUBMITTING + operationKey`，结果不能确认时保留 `UNCERTAIN`，重启后通过 `reconcile(operationKey)` 查询回执。

**页面上的“已购买”应来自业务状态和回执。** `AgentClient.Answer` 只是模型摘要及调用证据，不能当订单回执；`SUBMITTING/UNCERTAIN` 阶段只允许查询核实，不自动重送 purchase。

> [!DETAILS] 替换航空接口前：下游必须提供的恢复契约
> `AirlineGateway` 需要持久化幂等与回执查询：同 key 同 payload 返回原结果，同 key 异 payload 拒绝。模拟器使用独立 schema 和唯一键，下游事务不与任务表共享；客户端状态表本身不能保证下游不重复下单。
>
> `ABSENT` 可能表示回执尚不可见，不能据此认定从未下单。查询失败保留原状态；长期无回执交给人工或经业务验证的恢复流程。并发 reconcile 的 CAS 冲突需要重读，不重放 purchase。
>
> 该方案不保证跨系统 exactly-once，也不是通用工作流。生产还需处理库存与价格竞态、退款补偿、鉴权、迁移、超时及人工核查。

## 需要跨进程等用户时

基础任务保存了订单条件；`BookingRunFlow` 再保存“等待补充信息”和“等待审批”这些流程阶段。运行下面三个命令，每个阶段是一次独立 JVM 启动：

~~~powershell
./scripts/run-pg-sample.ps1 -Sample booking-run -Command start
./scripts/run-pg-sample.ps1 -Sample booking-run -Command answer
./scripts/run-pg-sample.ps1 -Sample booking-run -Command approve
~~~

状态和事件保存在同一公共 PG 的场景 schema 中。任务已完成时再次运行会恢复原结果，不重复下单；旧的文件 workspace 参数已退役。Demo 用模拟答复和审批，不提供 HTTP 登录。

答复先由应用校验并写入业务状态，再解除等待。事件只保存交互 ID 或任务 ID，不保存输入正文；应用决定何时调用下一轮 Agent。等待快照可跨进程保存，内存聊天窗口不会因此保留。Web 使用 `TaskRunStreamSupport.resumeInput` 统一认领、排空工具与收尾；`BookingRunFlow.parkForInput` 只计算业务决定，任务状态变化与等待输入两条事件随一次状态迁移原子提交。

本地 Web 装配开启 30 秒运行租约与自动续租。初始化仅创建新任务的输入提示，不重开已有 `RUNNING`；中断后由可信应用核对并显式调用 `BookingAssistantService.recoverInterrupted`，框架拒绝活跃租约和旧版本。命令行审批演示仍使用原有显式生命周期调用，未默认开启自动续租。租约不能代替外部订票的 operationKey 幂等与回执核对。

## 扩展前再读这几处实现

先沿着 [BookingDemo](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingDemo.java) 的一次调用进入 [BookingService](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingService.java)，再看 [BookingAgent](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingAgent.java) 如何挂状态与工具。需要等待和恢复时，继续读 [BookingRunFlow](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingRunFlow.java)。通用接线见[快速开始的任务接入](/docs/start/quickstart/#4-有业务状态时再接任务模块)。

> [!DETAILS] 字段补丁、接线与并发策略
> `BookingService.amend` 的严格版本入口使用 `TaskStatePatchExecutor`；基于模型观察快照的入口使用 `TaskStatePatchCoordinator`，仅在业务确认字段不冲突时显式重基。两种策略按语义选择，不必串接。补丁 null 保留字段，空补丁拒绝。
>
> 字段通过 `TaskStatePatchProposalValidator.FieldDefinition` 和字段 map 显式注册，并提供 patchFactory；不使用全局 ServiceLoader 或 Spring 自动发现。normalizer map 可同时覆盖 date、destination 等已注册字段，未知字段名会拒绝。解析规则属于业务，默认 Clock 使用 UTC，生产应传业务时区。
>
> `BookingAgent` 用 `TaskAgentSupport.withMemory(dependencies.store(), BookingAgent::project, AGENT_ID, memory)` 绑定轻量记忆。构建助手时 `.apply(taskAgent.memory())` 安装记忆，`.context(budget, taskAgent.stateSource())` 接入预算和任务状态。`BookingAgentFactory` 共享助手定义，每轮由 `taskAgent.request(owner, conversationId, message)` 绑定任务归属。
>
> `TaskOperationExecutor` 负责确认、版本期限、CAS、操作键和恢复；业务通过 `TaskOperationAdapter.of`、`OperationGateway.of` 接入 DTO 和客户端。
>
> `TaskStateSlot` 在进入工具循环前按请求创建，各轮刷新同一个引用，不能保存在单例中。`BookingSseEventMapper` 把提议失败映射成公开 notice，内部 EvidenceRecord 保留在服务端。
>
> 测试覆盖窗口淘汰、字段修改、版本与报价校验、隔离、并发提交、不确定回执及跨阶段恢复。报告位于模块 target/surefire-reports/；断连边界见[执行与恢复](/docs/architecture/request-lifecycle/#5-正常结束断连与恢复)。

这套过程同样能用于退款或申请提交。可复用的是确认、版本和恢复机制；资格、金额、下游回执等规则仍要在自己的业务服务中定义。
