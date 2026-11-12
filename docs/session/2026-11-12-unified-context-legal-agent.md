# 统一上下文接线与法律 Agent 验证

## 目标

落实跨领域 Agent 接入建议：普通 Agent 可复用上下文装配，任务状态更新隐藏 owner 与版本接线，RAG 来源进入现有证据轨迹，并以法律问答验证任务状态和知识证据可以组合而不强制引入外部操作状态机。

## 操作日志

1. 阅读 `ub-mode` 与 `cn-repo-guardrails`，读取最近任务状态、框架抽取和上下文/RAG 会话记录；通过 CodeGraph 查看 `TaskAgentSupport`、`ContextAssemblyAdvisor`、`ContextBudgetAdvisor`、`AgentRequestContext`、RAG demo 及其调用关系。
2. 新增 Spring AI 模块独立的 `AgentContextSupport.configure`，由单一入口按既定顺序安装工具循环、上下文装配和最终预算检查。`TaskAgentSupport.configure` 保留任务状态来源，改为委托给通用入口。先运行新用例，缺失通用入口时测试编译失败；实现后普通 ChatClient 行为测试通过。
3. 新增 `TaskStatePatchAccess` 与 `TaskAgentSupport.statePatches`。使用方提供 DTO 类型和业务 reviewer；接入对象固定使用已绑定的 TaskStateStore，从可信 ToolContext 读取本轮快照、自动绑定版本并返回结构化处理结果。非订票 Transfer 测试确认预算未被补丁覆盖、CAS 版本递增。
4. 在 spring-ai 模块增加可选 `spring-ai-rag` 依赖和 `RetrievalEvidenceQueryAugmenter`。调用原生增强器成功后，将增强器实际收到的 Document 映射到本次 Agent 的 `RetrievalSource`；业务继续控制 ACL、metadata 白名单与来源映射。同步改造 demo 配置。RAG 适配测试先因测试依赖未引入而编译失败，加入 optional 依赖后通过。
5. 增加独立 `samples/legal-agent`：案件摘要经 TaskAgentSupport 装配，法规材料经 Spring AI RetrievalAugmentationAdvisor 注入，证据由适配器记录。样例没有外部副作用，因此不使用 `TaskOperationExecutor`。首轮断言发现来源标题只属于证据 metadata、不会自动拼入模型上下文；测试调整为分别验证正文上下文和来源证据，之后集成测试通过。
6. 更新接入路线、Spring AI 扩展、根 README、法律样例说明。对目标模块执行 Spring Java Format。
7. 使用 Corretto 22 执行 `mvn verify`；全 reactor 成功，98 个测试 suite，共 1222 项，0 失败、0 错误、6 项按既有环境条件跳过。完整日志保留于 `target/unified-context-full-verify.log`。随后把补丁测试改成显式类型化目标变量以改善调用可读性，并执行 `mvn -pl agent-platform-task-state -am verify`；task-state 35 项通过，日志保留于 `target/unified-context-task-state-verify.log`。
8. Crapper 对本轮相关 Java 源码执行 `--no-coverage`，圈复杂度最高 CC=4（因未生成本次 JaCoCo 报告，CRAP 指标显示 N/A）；Dryer 在 0.8 阈值未发现重复候选。Mutator 首次测试继承默认 JDK 17，被项目 JDK 21+ 门禁拒绝；显式设置 Corretto 22 后，对 TaskAgentSupport 接线的 3 个选定变异全部 KILLED。质量数据收存于 `target/unified-context-quality/metrics/`。
9. 对本轮 19 个 Java/Markdown/XML 文件运行全局 `encoding_guard --check-question-runs`，全部通过；`git diff --check` 通过。未提交，原有未跟踪 `.codegraph/`、`agent-platform-spring-ai/.metrics/`、`target-platform-install.log` 及 `TaskStatePatchCoordinatorTest.java` 保持不动。
10. 继续核实跨领域样例时，全量目标 `verify` 首次发现法律测试检索桩只匹配“租赁物”，但真实提问是“租赁期限届满”；将匹配改成同主题“租赁”，独立法律样例测试与后续全量目标验证通过。该问题在测试替身，不在框架检索接线。
11. 通过全国人大法律法规数据库实时详情接口核对民法典记录 ID `ff808081729d1efe01729d50b5c500bf`、制定机关“全国人民代表大会”、公布日期 `2020-05-28`、施行日期 `2021-01-01`；固定条文原句来自该记录并保留来源链接。先前对数据库全文检索原句的核对结果也保留在样例说明中。
12. `dryer` 发现订票与法律样例重复实现相同的补丁响应映射和输入边界检查。新增通用 `TaskStatePatchToolSupport`，两种领域样例改为复用它；补测试覆盖 applied、clarification、conflict、rejected、空/null 输入和缺失任务上下文。去重后 0.8 阈值无候选；Mutator 对授权边界 3 个变异全部 KILLED，最初发现的 null 输入漏测已补齐。
13. 在临时 Docker 容器 `agent-platform-law-pg-20261112` 的 `legal_test` 数据库实查 `pgvector 0.8.1` 与 `legal_evidence`：条文、来源 URL、记录标题和元数据可查询，`vector(3)` 测试向量可执行距离排序。该检索验证使用确定性 `[1,0,0]` 向量，仅证明存储/算子，不代表真实 embedding、语义召回或样例已集成 PostgreSQL。
14. 使用 Corretto 22 再次执行 `mvn -pl samples/legal-agent,samples/booking-agent -am verify`；覆盖 core、spring-ai、task-state、booking-agent、legal-agent 的目标 reactor 成功，16 个测试类、75 项测试均通过（0 失败、0 错误、0 跳过），日志在 `target/unified-context-verify-final.log`。Spring Java Format、`encoding_guard --check-question-runs`（本轮 7 个文件）、`git diff --check` 均通过。清理本轮专用临时容器及其匿名卷；未提交。

## 边界与后续

- 上下文统一入口不会自动启用记忆、状态库、RAG 或认证。
- RAG 来源记录代表增强器收到的文档，不证明模型引用了该材料或结论正确；mapper 失败时不会部分写入来源轨迹。
- 任务补丁入口简化可信状态版本传递，不代替语言理解、澄清、领域验证和 reviewer 冲突策略。
- 法律样例以一条可追溯的官方公开条文验证组合接线；测试检索器和模型均为确定性替身，不提供生产法律语料、ACL、真实模型质量评测或法律意见。
- 本次不提交。保留既有 `.codegraph/`、质量工具 `.metrics/`、`target-platform-install.log` 和原有未跟踪 `TaskStatePatchCoordinatorTest.java`，不纳入本次功能变更。

## 后续修正：空测试、AgentRegistry 与 POM

15. 复核用户指出的空 `src/main` 测试副本：该路径已清除，完整的 `TaskStatePatchCoordinatorTest` 仍在 `src/test`。将 `AgentRegistry` 明确为查询端口，新增 `MutableAgentRegistry` 承载运行时 `register / replace / remove`；默认自动配置通过该接口暴露内存实现，用户提供自定义 `AgentRegistry` Bean 时默认实现退让。测试覆盖动态增删替换、重复注册、替换不存在的 ID，以及自定义注册表覆盖默认实现。同步更新根 README、Spring AI README 和 Runtime 文档，说明自定义目录需自行管理定义发现与更新。
16. 对 14 个仓库 POM 做格式化并逐个解析验证，根 POM 的 13 个 `<module>` 项各自换行。Corretto 22 下首次全量 `mvn verify` 仅因新增测试格式失败；使用 Spring Java Format 修正后再次执行，全 14 个模块成功，89 个测试套件、617 项测试，0 失败、0 错误、3 项跳过。对本轮 9 个 Java/Markdown 文件运行 `encoding_guard --check-question-runs`，并通过 `git diff --check`。清理本轮新生成的单个 Mutator 报告文件；未提交。
