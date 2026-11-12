# 任务型 Agent 通用能力下沉记录

起点 19c2151，目标仓库 agent-platform。使用 ub-mode、UTF-8 编码守卫和现有 CodeGraph；保留 `.codegraph/`、`target-platform-install.log`，无 remote，不推送。

## 本轮目标

1. 把确认、版本校验、CAS 提交占位、操作键、未知回执和恢复提取为框架组件。
2. 提供任务 Agent 接线组件，管理状态 Advisor 顺序、身份绑定和请求独立状态引用。
3. 订票样例改用框架能力；框架用独立领域测试验证复用，不依赖 sample。
4. 红绿测试、全量回归、crapper/dryer/mutator、编码检查和有序本地提交。

## 操作日志

1. 阅读最近实施记录及现行规范，CodeGraph 确认影响为 BookingTask/BookingService/BookingAgent/BookingTool 及样例测试；不修改 Runtime 核心接口。通用执行协议留在可选 task-state 模块，通过类型化 adapter 访问领域状态，领域校验与下游适配由应用提供。
2. 先为跨领域 Operation DTO 写 8 项行为验收和 TaskAgentSupport Runtime 接线验收；空实现运行中 8 项操作行为全失败，完成 confirm/execute/reconcile/CAS 后与并发/崩溃测试转绿。额外 3 项 Runtime 测试验证同步、重复流订阅独立 context 以及 owner 隔离。首版集成测试发现样例仍保留自己的操作状态机；已把 BookingTask 迁移到框架 `TaskOperation<Offer>` 并将 BookingService 委托给框架执行器，领域报价/预算检查继续留在 sample。
3. BookingAgent 改用 `TaskAgentSupport` 配置 Advisor、请求 owner 与每次调用独立的 TaskStateSlot；BookingTool 从 owner 校验后的 context 读取模型所见版本。订票确认、执行声明、操作键生成与核对回执均由 `TaskOperationExecutor` 执行；样例只适配 `TaskOperationAdapter`、`OperationGateway` 和订票报价规则。`mvn -pl agent-platform-task-state,samples/booking-agent -am test` 通过，task-state 22 项、booking-agent 16 项均通过。
4. 本机默认 JDK 17 被项目 JDK 21 下限检查拒绝，切换到已有 Corretto 22 后 `mvn verify` 全仓通过；RuoYi 真实环境联调的 3 项仍按环境条件跳过。完成一处 `BookingService.require` 重复实现删除后，再跑 task-state 和订票模块 `verify`，含 Spring Java Format 检查，全部通过。
5. 使用 JaCoCo 0.8.11 生成两个目标模块的测试覆盖报告；改动相关函数的 CRAP 均低于 10（最高 4）。Mutator 针对 `TaskOperationExecutor` 的 9 个状态门控变异全部 KILLED。Dryer 仅发现框架与领域 DTO 各自的通用断言实现重复；保留这层边界实现，避免框架模块依赖 sample。质量报告和变异记录放在 `target/task-framework-quality/`。
6. `git diff --check` 通过；对本轮 22 个 Java/Markdown 文件运行全局 `encoding_guard --check-question-runs`，全部通过。`.codegraph/` 与 `target-platform-install.log` 保持原样，不纳入交付。
7. 根据领域无关接入要求，增加 `TaskAgentSupport.of`、`TaskOperationAdapter.of`、`OperationGateway.of` 三个通用工厂；框架测试以 Transfer DTO 验证非订票复用，订票样例切换到方法引用接线。订票版本读取改为复用 `TaskStateTransitions`，不再保留领域侧 expectedVersion 重复逻辑。补充法律 Agent 的组合边界：法规检索和 ACL 属业务层，只有需要确认后外部提交时才使用通用任务操作协议。
8. 新 API 的 task-state 与 booking 定向测试、Java Format、JaCoCo 报告均重新运行；最后一次模块 `verify` 通过，质量产物写入 `target/task-framework-quality/`。
9. 在通用 task-state 接线中开放 `ContextSectionSource...`，提供固定供应、可选供应和可信 toolContext 感知供应三种工厂。`ContextAssemblyAdvisor` 每轮工具调用后重载来源、移除上一轮注入段，再由 `ContextBudgetAdvisor` 检查最终 prompt；不自动抽取事实或裁剪超限状态。补充同步/流式行为断言，验证可选段从存在变为空后旧内容会消失，并更新模块接入说明和能力路线。
10. 定向测试首先发现两参数兼容入口传参类型错误，改为空的类型化 source 数组后 task-state 22 项通过。首次 `verify` 还发现 Spring Java Format 问题，格式化后 `mvn -pl agent-platform-task-state,samples/booking-agent -am verify` 通过，booking-agent 16 项通过，所有目标模块格式检查通过。对本轮 24 个 Java/Markdown 文件运行全局 `encoding_guard --check-question-runs` 全部通过，`git diff --check` 通过。
11. 按 ub-mode 对 `ContextAssemblyAdvisor` 拆分输入解析、旧段过滤和来源装配；CRAP 复杂度扫描的最高 CC 从 11 降为 4，Dryer 未发现重复候选。Mutator 首轮发现两处覆盖空缺，分别补充系统提示保留断言并把回归命令纳入 booking-agent；第二轮 15/15 个变异全部 KILLED。清除本轮在仓库根与 `target/task-framework-quality/` 下生成的临时 `.metrics/` 文件，保留此前质量报告。
12. 最终重新执行 `mvn -pl agent-platform-task-state,samples/booking-agent -am verify`，core、spring-ai、task-state 与 booking 模块均通过，测试数分别为 task-state 22、booking-agent 16，Spring Java Format 校验通过。
13. 增加通用类型化补丁协议：`TaskStatePatch` 绑定 `expectedVersion`，应用提供纯函数 applier 合并及校验领域状态，执行器通过版本检查和 CAS 保存且不自动重试；订票 `amend` 复用此框架入口，保留订票领域字段合并与阶段限制。新增 4 项行为测试，覆盖部分更新保留其他状态、过期版本、歧义输入拒绝及并发冲突不重试。定向 `mvn -pl agent-platform-task-state,samples/booking-agent -am verify` 最终通过：task-state 26 项、booking-agent 16 项，Spring Java Format 通过。
14. 质量复核：Crapper 对本轮相关 Java 源码执行 `--no-coverage`，最高圈复杂度 CC=8（CRAP 因未采集覆盖率显示 N/A）；Dryer 仅报框架和订票 DTO 的局部 `require` 断言重复，保留模块独立性。Mutator 对补丁执行器本身未发现可变异点；对其委托的 `TaskStateTransitions` 运行 1 个变异，100% killed。首次 Mutator 基线使用默认 JDK 17 被项目 JDK 21+ 门槛拒绝，切换 Corretto 22 后复跑成功。`git diff --check` 与 UTF-8 编码检查随后执行；本轮根目录 `.metrics/` 临时输出在检查后清理，已有 `target/task-framework-quality/` 报告保留。
15. 继续实现事实更新协议：加入 `TaskStatePatchCoordinator`、应用纯 reviewer、sealed 处理决定与结果（应用/显式重基/澄清/字段冲突/拒绝），以及 `TaskAgentSupport.observedSnapshot` 类型安全读取模型本轮观察态。CAS 期间再次并发写入返回最新快照与 Conflict，不自动重审。订票示例按日期、出发地、目的地、预算字段检测重叠；不重叠时显式重基并保留最新其他字段，歧义/无效输入和已提交状态分别结构化返回。新增通用协议 7 项、TaskAgentSupport 接线 1 项、BookingService 5 项行为测试；后者还验证 4 类字段冲突、QUOTED/CONFIRMED 可修改且会清除旧报价确认、提交后拒绝。定向完整 `mvn -pl agent-platform-task-state,samples/booking-agent -am verify` 最终通过，task-state 34 项、booking-agent 21 项，Spring Java Format 通过。
16. 质量检查：Crapper 对相关源码 `--no-coverage` 最高圈复杂度 CC=7；Dryer 仍仅报告框架/领域 DTO 的局部断言相似，维持独立模块。Mutator 对 TaskStatePatchCoordinator/Resolution/TaskStateSlot 的 8 个可测变异全部 KILLED；对 TaskAgentSupport 的 7 个变异全部 KILLED；对订票 reviewer/字段冲突路径的 20 个变异全部 KILLED。`git diff --check`、UTF-8 编码检查在交付前运行；工具生成的仓库根 `.metrics/` 临时文件清除，已有 `target/task-framework-quality/` 和既有 JaCoCo 文件保留。
17. 甄别上下文治理的必要性后，仅对明确允许丢弃的应用上下文段增加预算内按优先级省略；默认保留所有段，仍不能满足输入预算时拒绝模型调用。为每次判断增加无正文 `ContextBudgetDecision` observer，并通过行为测试覆盖同步/流式、按优先级、必需段保护、预算充足时不删、负估算/优先级及装配边界。没有实现 AI 摘要或对聊天历史、RAG、工具结果的自动截断；这些仍由应用依赖来源与策略显式处理。
18. 将 `ContextBudgetAdvisor` 行为测试放入 `agent-platform-spring-ai`，以便对框架源执行当前 JaCoCo，而不是使用下游模块覆盖数据。首次检查发现本仓未启用 JaCoCo 的 Maven 绑定，旧 `target/site/jacoco/jacoco.xml` 时间早于本轮；改用 `jacoco-maven-plugin:0.8.12:prepare-agent/test/report` 重新生成。Crapper 报告预算主方法 CRAP=9，新治理方法最高 CRAP=6；Dryer 未发现重复候选。Mutator 对 Advisor、Assembly 与 SectionSource 的 30 项变异全部 KILLED。
19. 本次上下文预算改造完成全仓 `mvn verify`，所有 reactor 模块成功；对本次改动范围内 40 个 Java/Markdown/XML 等文本文件运行 `encoding_guard --check-question-runs` 全部通过，`git diff --check` 通过。Crapper、Dryer、Mutator 生成的 `agent-platform-spring-ai/.metrics/` 清理命令被运行环境策略拦截，保留待后续处理；没有提交代码。
20. 按职责边界复核画像生命周期与质量评测：画像身份、同意和删除继续由应用持有，复用 ContextSectionSource 装配已授权摘要；评测集、判分器和真实模型调用由独立应用评测测试承载。现有样例只有合成 embedding 的召回/MRR 接线测试，未把它误称为真实模型质量评测。因当前没有跨应用重复的评测运行机制，不新增运行时或评测模块；在能力文档补充边界与形成可选测试模块的触发条件。
21. 按 review 反馈补齐 TaskStateStore 的 save 契约：匹配版本成功后恰好递增一版，键缺失或 CAS 冲突统一抛出 OptimisticLockingFailureException；JDBC 行为测试明确验证连续成功保存的版本递增和已有的 stale CAS 拒绝。文档区分 ContextSectionSource.optional（加载结果可以为空）与 omittableUnderBudget（加载成功仍允许预算丢弃），并说明严格版本补丁执行器和冲突协调器二选一的适用边界。
22. 使用 Corretto 22.0.2 执行 `mvn -pl agent-platform-task-state,samples/booking-agent -am verify`，core、spring-ai、task-state、booking-agent 和 Java Format 均通过；task-state 34 项、booking-agent 21 项测试通过。对本轮 7 个 Java/Markdown 文件运行 `encoding_guard --check-question-runs` 全部通过，`git diff --check` 通过；未提交。
