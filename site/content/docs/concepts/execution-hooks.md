---
title: "执行扩展：什么时候检查、保存和记录"
linkTitle: "执行钩子"
description: "用客服回答和订票确认，解释结果检查、状态提交、旁路记录和断线收尾。"
weight: 40
---

一次 Agent 调用除了生成回答，还可能要加载资料、检查工具权限、保存结果和记录耗时。**执行钩子就是框架在这些时机留出的接入位置，应用把自己的处理放进去。** 选哪个位置，先看这件事是否必须成功，用户才能继续。

## 保存失败，还能告诉用户“完成”吗

客服回答如果承诺能在历史里查到，就要先保存，再交付成功完成事件。订票如果还没保存待确认报价，也不能让用户以为确认步骤已经准备好。

这类数据属于主流程，失败要影响结果。相反，一条耗时统计写入失败，通常不应改变已经完成的查询；它适合放到旁路记录。

| 你要做的事 | 放在哪里 | 失败怎样影响结果 |
| --- | --- | --- |
| 加载本次资料、创建独占连接 | 请求准备 `prepare` | 准备失败则本次执行失败 |
| 每次模型调用前加入资料或检查输入容量 | Advisor，即模型调用链上的处理步骤 | 可以阻止继续调用模型 |
| 检查单个工具的权限、参数和公开字段 | `GuardedToolCallback` | 可以阻止工具或拒绝结果 |
| 检查最终回答、执行短事务 | `AgentExecutionLifecycle` | 回调异常会影响本次执行 |
| 保证历史或任务提交后才发成功终态 | `ConversationSupport.scoped(...).history()` / `TaskRunStreamSupport` | 历史或任务提交失败不交付成功终态 |
| 记录过程、用量和工具耗时 | `ExecutionEventSink` | 通知异常不改变主结果 |

## 普通回答怎样加检查

`AgentExecutionLifecycle` 可以收到开始、准备完成、结果、完成、错误和取消等回调。每次执行通过工厂创建独立实例，同一次执行内回调串行进行，避免多个用户共享一份临时状态。

~~~java
var answer = agent.answer(request, DemoAnswerLifecycle::new);
var stream = agent.answerStream(request, DemoAnswerLifecycle::new);
~~~

同步回答的 `onResult` 在结果交付前执行。`answerStream` 的 `onResult` 只针对最终聚合回答触发一次，不会对每个文字片段触发。需要原生逐片结果时，使用 `chatResponseStream` 的生命周期入口。

在受管文本流（`answerStream`）中，增量 `Delta` 可以先交付给调用方且无法撤回，但最终 `Complete` 会由 Executor 暂存，直到正常终结阶段依次完成受管工具排空、准备资源释放（`prepareCompletion`）、可选自动历史提交、`onComplete` / `close`、终止通知收尾与成功观测后才交付。普通自动历史推荐先通过 `var support = ConversationSupport.scoped(store, namespace, recentTurns)` 在构建期挂载 `support.history()`；多调用或非文本高级编排继续使用 `ConversationSupport.execute` / `request`。因为自动历史先于 `onComplete` / `close` 提交，若历史提交成功后 `onComplete` 或 `close` 抛出异常，调用方不会收到成功 `Complete`，但本轮历史可能已保存，需按轮次标识（`find`）对账。流式任务运行状态与事件批次仍由外层 `TaskRunStreamSupport` 提交；原生响应流（`chatResponseStream`）继续逐片交付，不按文本 `Complete` 暂存整条流。

## 长任务怎样在断线后正确收尾

以订票为例，用户关闭页面时，一个同步工具可能还在处理报价或业务请求。收到取消信号不意味着工具已经退出；此时直接把任务改成“可以再次提交”，可能造成重复操作。

`TaskRunStreamSupport` 因此同时接收事件流和 `toolsDrained` 信号，后者表示在途同步工具已经退出。它会先暂存完成事件，等工具退出、业务状态和事件批次提交后，再交付成功终态。错误和取消也要等工具退出后应用业务终止策略。

流式任务必须先取得运行租约，并自动续租。租约可以理解为当前实例暂时持有的任务处理权；写回时仍要核对，过期实例不能继续覆盖状态。应用决定中断后等待输入、失败还是取消。

Booking 会计算新的等待输入状态；Legal 中断时保留 `RUNNING`，由可信入口核对。这是各自的业务决定，不是所有任务通用的自动恢复策略。模型不会在进程重启后自行续跑。

租约约束任务写回，不能撤销已经发到远端的操作。涉及外部动作还需要操作键、下游幂等和回执核对，见[任务、审批与恢复](/docs/scenarios/07-task-state-approval-recovery/)。

## 日志和指标可以后台做吗

可以，但要明确由谁负责排队。`ExecutionEventSink` 在事件发布线程同步收到通知，框架会捕获通知异常，**不会自动把它变成后台任务**。慢监听仍会拖慢当前执行。

需要后台记录时，监听器快速投递到应用管理的有界队列，再由后台消费。应用定义队列满、重试和丢失策略。它适合过程观测，不适合强一致状态落库，也不提供恰好一次通知。

同一执行按序通知，不同执行可能并发。事件中的 `Completed` 也不应被当作独立业务数据库已经提交的凭证。

## 连接和事务怎么管理

请求准备时创建的独占资源可以交给 `context.register(...)`，由框架释放；异常、超时或取消时需要中止在途 I/O，可以注册 `context.onTermination(...)`。资源释放失败会转为错误，不能当作正常完成。

模型调用不要放进数据库长事务。先读状态、结束事务、调用模型，再开短事务核对版本和写回。生命周期回调也计入执行期限，不应塞进无界慢操作。框架会把生命周期回调调度到弹性线程池；任务首次认领仍在订阅线程，纯非阻塞 WebFlux 接入要另行调度阻塞存储调用。

Controller 直接把流交给 Spring 管理订阅和断线取消，不要在里面手工 `subscribe()` 或 `blockLast()`。完整准备、用量采集、事件监听和任务接线代码见[执行扩展 API 与接线](/docs/reference/execution-hook-api/)。
