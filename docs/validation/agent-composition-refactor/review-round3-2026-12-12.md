# Agent 组合重构三次实施审核（2026-12-12）

> 本文保留当时的窄范围复验记录。后续修复经过见[整体验收审核](review-batch-2026-12-12.md)；当前结论与执行边界以[独立复核](review-recheck-2026-12-12.md)为准，无待执行的 Gemini 修复任务。

依据：[spec](../../session/2026-12-11-agent-composition-spec.md) 6.1–6.2、12 节；前次记录：[二次审核](review-round2-2026-12-11.md)；当前状态：[验收总表](README.md)。

历史记录：本轮曾发现 F5，随后与 F6 一并修复，当前均 RESOLVED。下文保留修复前审核记录，完整证据由上述入口追溯。

## F5：已知 RAG 可以排在最终预算之后并绕过检查（P1 / RESOLVED）

源码位置：[AdvisorCompositionValidator.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AdvisorCompositionValidator.java) 第 51–68 行；调用位置：[AgentClientFactory.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClientFactory.java) 的 build 与 [PreparedRequestAssembly.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/PreparedRequestAssembly.java) 的 addAdvisors。

validateOrdering 校验工具循环、上下文装配、预算之间的顺序，仅对 MemoryAdvisor 补充“先于预算”的检查，没有校验已知 RetrievalAugmentationAdvisor 的顺序。因此默认 Advisor、平台 advisors、请求 configure/prepare 引入的已知 RAG 都可能落在最终预算之后。原生 API 的 order 是实际执行顺序，调用链书写先后不能修正这个问题。

spec 6.1 要求 build 的公开默认槽及请求组装阶段拦截已知顺序违规；6.2 明确 RAG 在需要每轮参与时位于工具循环之后、ContextAssemblyAdvisor 之前，最终预算检查完整业务输入。未知自定义 Advisor 的责任边界不能用于豁免已知 Spring AI RAG。

### 独立复现与对照

使用本机 Spring AI 2.0.2 实际 RetrievalAugmentationAdvisor.builder().order(Integer) API；javap 已核对该方法存在。通过公开 factory.builder(...).context(budget) 安装上下文和预算：

- ContextBudget(200, 10, 0)，inputLimit=190；自定义估算器以 Prompt.getContents().length() 计数，记录被检查的实际输入。
- 当前问题为 q，RAG 检索一份重复文本的 Document；模型桩记录实际收到的 Prompt 长度。
- 将 RAG order 设置为 ContextBudgetAdvisor.DEFAULT_ORDER + 1，分别由平台 Builder.advisors 安装，以及请求 configure 动态追加。两种情况均通过校验并调用模型。
- 对照保持同一问题、文档、估算器和模型，仅将 RAG order 恢复为默认 0；预算拒绝，模型调用数为 0。

结果：

    PROBE ragOrder: dynamic=false, order=2147483548, result=SUCCESS, inputLimit=190, estimatedLengths=[1], modelInputLengths=[2361], modelCalls=1
    PROBE ragOrder: dynamic=true, order=2147483548, result=SUCCESS, inputLimit=190, estimatedLengths=[1], modelInputLengths=[2361], modelCalls=1
    PROBE ragOrder: dynamic=false, order=0, result=AgentExecutionException, estimatedLengths=[2361], modelCalls=0

这说明预算实际只检查了 RAG 扩充前的短问题，超过同一估算器输入上限的 Prompt 已送达模型。长度是本探针所选估算器的单位，不将字符数冒称供应商 token 数。

### 修复要求与关闭标准

在唯一的已知 Advisor 顺序校验处补齐 RAG 关系，供 build 与请求组装复用，不反射侵入原生内部，不默默更改第三方 order。若与 spec 中工具循环/上下文装配区间有不同判断，须用实际每轮行为证据说明并明确决策，不能只检查是否早于预算而忽略已约定的每轮增强关系。同时复核已知 MemoryAdvisor 与该区间的关系；本轮不将未运行的记忆场景作为已复现缺陷。

先新增正式红灯测试，再修实现，至少包括：

1. RAG 位于预算之后或与预算同序时，原生默认 Advisor 和平台 Builder.advisors 在 build 阶段拒绝，模型调用数为 0。
2. configure 和 prepare 动态追加违规 RAG 时，在进入 Advisor 链前拒绝，模型调用数为 0；动态有效组合仍能执行。
3. context 组合的已知 RAG 顺序遵守工具循环、装配、预算的目标关系；同序不依赖安装先后。
4. 有效 RAG 在同步和流式路径的扩充输入均被预算看到；超限时不调用模型，工具后续轮次仍执行所约定的增强和完整预算检查。

不扩大为推断任意自定义 Advisor 的内部行为，不通过放宽预算或文档契约关闭问题。

## 本轮独立验证与行动记录

1. 读取 Gemini 对 F2/F4 的修复记录，以 CodeGraph 定向核查 ManagedExecutionPipeline、AgentLifecycleScope、AgentRequestExecutor、AnswerExecutionPipeline；确认普通异常收尾已纳入期限，超时失败回调异步处理。
2. 独立执行 12 反应堆模块定向回归：

    . ./scripts/use-jdk25.ps1
    mvn -B -ntp -pl agent-platform-spring-ai,agent-platform-conversation,samples/customer-support-agent,agent-platform-app -am test "-Dtest=FailureTerminationGovernanceTest,ExecutionGovernanceTimeoutTest,ExecutionResourceContractTest,AgentAnswerHistoryTest,ConversationSupportTest,AgentLifecycleTest,ManagedAgentLifecycleTest,PreparationGovernanceTest,AgentTimeoutPolicyTest,AgentObservabilityTest,ExecutionContextEventsTest,StreamLifecycleTest,PersistentSupportConversationTest,AgentAutoConfigurationTest" "-Dsurefire.failIfNoSpecifiedTests=false"

结果：BUILD SUCCESS，14 个目标测试类共 156 用例，0 失败、0 错误、0 跳过。原始日志位于 target/agent-composition-review/round3-maven.log。

3. 重跑原独立探针 run_probe.py 与 run_failure_probe.py（均使用 python -X utf8）：原阻塞 onStart 及时收到错误；投影期间取消不再开始 append；原生完成回调超时报错；阻塞失败 onError/close 仍可及时交付错误；普通业务异常清理阻塞时已交付 FAILED，释放后仍仅 FAILED。七条观察满足此前要求，不将原缺陷继续列为 OPEN。
4. 对照 spec 6.1–6.2 与 AdvisorCompositionValidator，新增仅位于 target 的 AdvisorOrderProbe.java / run_order_probe.py，使用公开 API 复现 F5。命令：python -X utf8 target/agent-composition-review/run_order_probe.py。退出码 0，输出见 target/agent-composition-review/order-probe-output.txt。本探针为主程序观察，不是失败的 JUnit；退出码 0 仅表示探针完成。首次观察程序因 RAG 执行器后台线程仍存活而达到外层进程等待上限，随后在所有观察打印后显式退出探针 JVM；不将该次等待作为框架缺陷。
5. 更新本审核和验收总表；只记录已复现的 F5，不修改 spec 或业务源码，不提交或推送。本文与总表按 cn-repo-guardrails 执行文档、编码及空白检查，结果见本轮交付回复。

未独立重跑全仓 verify、九场景、CRAP/DRY/变异工具；实施者全量与质量工具结果仍作为既有执行记录保留，不代表新增 F5 已验证。target 可清理，因此本文保留可重建探针的关键条件和数值观察。
