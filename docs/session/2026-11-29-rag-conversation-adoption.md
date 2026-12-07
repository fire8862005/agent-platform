# 持久多轮、授权 RAG 与 SSE 组合落地记录（2026-11-29）

> 历史落地记录：本文的文件型 H2、依赖和运行命令对应 2026-11-29 的实现，不是现行启动说明。当前持久化统一使用公共 PostgreSQL；接入见[数据库管理](../../site/content/docs/reference/database.md)，迁移与旧库清理见[验收记录](../validation/pg-convergence-2026-12-07/README.md)。

## 结论与范围

本轮按 `ub-mode` 落实上一轮建议：优先跑通常见组合、集中重复决策，并把最小接入与高级组件分开说明。方向合理：复用现有会话、RAG 与 Web 机制，补齐一条能直接运行和测试的路径；框架只新增现有 `CitationVerifier` 的投影入口，没有增加新的 Manager、Factory 或 DSL。

能力收益是可检查的：普通知识问答可以继续使用单路授权检索；需要追问、持久历史或流式展示时，有完整组合样例。接入方不再自行筛选和重排引用证据，也不必先理解混合检索、LLM 改写、RRF 和重排。这里证明的是接线与失败行为，尚未量化真实用户的学习成本，也不声称覆盖所有业务场景或提高真实模型的回答质量。

基线：仓库 `D:\code\ai\agent-platform`，分支 `codex/upgrade-spring-boot-4-spring-ai-2`，HEAD `39f02d39c9181d333b7bd0c98d521b6e833e791e`。本轮开始时，会话模块、RAG 组件及多份说明已经存在于未提交工作区；这些基础能力不能算作本轮新建。当时审查中的仍适用约束已并入 [RAG 运行说明](../../site/content/docs/concepts/rag-operations.md)，旧现象不作为当前仍存在的缺陷。

## 实际改动

| 位置 | 改动与目的 |
| --- | --- |
| [CitationVerifier.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java) | 新增 `project(Answer, mapper)`，统一编号核验、成功来源筛选和公开结果投影，保留原有 `verify(String, int)` API |
| [PersistentSupportConversation.java](../../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java) | 在已有客服样例中组合持久历史、单路授权检索、最终引用校验和公开 SSE |
| [PersistentSupportDemo.java](../../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportDemo.java) | 确定性模型与文件型 H2，无外部服务即可运行，输出同步答复、SSE 帧和持久轮次 |
| 客服原有 `CustomerSupportAgent` / `CustomerSupportDemo` | 只开放同包复用的 client、source 和 factory 接线；保留原有内存会话与工具演示 |
| [CustomerSupportDemoTest.java](../../samples/customer-support-agent/src/test/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportDemoTest.java) | 对两个实际 Demo 入口断言公开输出，验证原有内存与工具入口仍可使用、新入口可重读持久历史 |
| 客服样例 `pom.xml` | 接入 conversation、web、JDBC、运行时 H2；WebFlux 与 reactor-test 仅用于测试 |
| [RAG 指南](../../site/content/docs/scenarios/05-rag-knowledge-qa.md)、[场景矩阵](../../site/content/docs/reference/scenario-matrix.md)、[会话指南](../../site/content/docs/concepts/conversations.md)、[客服 README](../../site/content/docs/samples/customer-support-agent.md)、Spring AI README | 最小接入放前面，复杂治理按需添加；同步事实、运行入口与失败边界 |

### 减少接入决策的具体方式

1. 来源投影只用 `CitationVerifier.project(answer, publicSourceMapper)`；应用保留“哪些字段可以公开”的业务决策，不再复制来源筛选、编号排序、计数和回查代码。
2. 使用实际正整数 `citationIndex`，按回答的实际引用顺序返回来源。失败、未编号、错误类型或非正数编号不能成为有效引用；编号有空洞时不重新编号，重复编号明确报错。
3. 持久问答路径只读取近期持久历史，不再叠加同一份 ChatMemory。原有轻量入口与持久入口由应用选择，不引入隐式历史迁移。
4. SSE 成功 `complete` 只在最终引用校验和历史提交成功后交付，data 为公开 `Reply(answer, retrievedSources)`。
5. 单路本地检索沿用 Agent 执行线程，不另建无人关闭的 Advisor 线程池。远程检索仍需由应用配置网络超时和托管执行资源。

## 行动与验证记录

| 顺序 | 行动及原因 | 结果 / 证据 |
| --- | --- | --- |
| 1 | 读取相关指南、当前改动和 CodeGraph 调用关系，区分原有实现与本轮范围 | 本轮前快照保存在 `target/rag-adoption-before/`；独立差异保存在 `target/rag-adoption-implementation.diff` |
| 2 | 先新增引用投影测试，确认缺 API 的预期编译失败，再最小实现 | `target/rag-adoption-red-citations.log` → `target/rag-adoption-green-citations.log` |
| 3 | 先新增组合行为测试，确认缺样例服务的预期编译失败，再实现接线 | `target/rag-adoption-red-sample.log` → `target/rag-adoption-green-sample.log` |
| 4 | 补空授权召回、错误编号和非检索证据边界回归 | `target/rag-adoption-boundaries.log`；引用测试 8 项、组合测试 7 项通过 |
| 5 | 运行文件 H2 Demo，检查真实输出和进程退出 | 初次发现 `ai-advisor-*` 非守护线程未退出；线程转储在 `target/rag-adoption-demo-threads.log`；改为单路当前线程执行后正常退出 |
| 6 | 改写接入分层并同步场景事实，防止高级组件被误认为必选 | 最小路径、可运行入口、稳定 turnId 与断连查询、公开来源和边界均已记录 |
| 7 | 对本轮 Java 文件定向格式化，避免改写整个工作区 | `target/rag-adoption-format.log`、`target/rag-adoption-format-demo.log`、`target/rag-adoption-format-smoke.log` |
| 8 | 使用 JaCoCo 0.8.14 执行客服样例及上游 reactor verify | 6 个有测试模块合计 258 项，0 失败、0 错误、0 跳过；格式校验通过；`target/rag-adoption-final-verify.log` |
| 9 | 使用真实覆盖报告运行 crapper；全包检查发现原有 Demo 模型缺少入口测试，补两个 Demo 输出回归；dryer 检出重复后去掉新 Demo 中多余的退出包装 | 选定方法 CRAP 最高 7；阈值 0.8 的重复检查无候选；日志见 `target/rag-adoption-crapper.log`、`target/rag-adoption-dryer.log` |
| 10 | 运行有界 mutator 并核对失败原因，防止工具环境失败造成假通过 | 初次原生链接 worker 的 Maven 选模块失败，假杀死结果作废；改用独立实体目录后，10 个变异中 3 个因模式变量作用域变化无法编译，7 个可编译变异均触发测试失败，0 存活；详见 `target/rag-adoption-mutator-materialized.log` 和 `target/rag-adoption-mutation-summary.json` |
| 11 | 核对本轮独立差异、编码、文档链接和最终运行行为 | 全局 `encoding_guard --check-question-runs` 检查本轮 15 个文件，0 缺失；Markdown 本地文件链接无缺失，`git diff --check` 通过。独立差异与 Demo 退出均已核对，输出见 `target/rag-adoption-delivery-check.log` |

### 主要行为覆盖

- 同步首轮 + HTTP SSE 追问：历史进入 prompt，跨租户资料不进入 prompt；新建 JDBC store 可读取两轮历史。
- 相同会话 ID、不同主体：历史隔离。
- HTTP SSE：真实编码包含 `start/delta/complete` 和公开来源，不包含内部 evidence、citationIndex、tenantId 或 subjectId。测试使用内存 HTTP 路由，无外部网络服务。
- 收到成功 Complete 时，该 turnId 已能从存储查询到。
- 非法大编号、无可见授权资料、取消流、并发提交冲突和历史 + 检索总预算超限：不提交该轮，不发成功 Complete；无资料或预算超限时模型调用数为 0。
- 引用来源乱序、编号空洞、失败来源、无编号来源、重复编号和非检索证据：以明确编号而非列表位置判定。

### 可复现命令

~~~powershell
Set-Location 'D:\code\ai\agent-platform'
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl samples/customer-support-agent -am org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent verify org.jacoco:jacoco-maven-plugin:0.8.14:report
mvn -B -ntp -pl samples/customer-support-agent -am install -DskipTests
mvn -B -ntp -f samples/customer-support-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.customersupport.PersistentSupportDemo'
~~~

本轮实际 Demo 验证使用 Surefire 报告中的运行 classpath 直接启动 JDK 25，避免为验证覆盖本机 Maven SNAPSHOT 安装；输出在 `target/rag-adoption-demo-run.log`，包含 `persistedTurns: 2`。上述 `install + exec:java` 是提供给使用者的运行路径。原始日志、覆盖报告和隔离工作目录位于忽略的 `target/`，不假设它们会随 Git 分发；复核者应自行重跑。

## 保留的责任与限制

- 认证授权、Key 的可信构造、会话目录、历史保留与删除、权限变更后的旧回答处理仍由应用负责。
- 引用编号核验只能证明编号对应已记录来源，不能证明语义正确，也不能自动识别模型把来源中的数字说反。
- 最终核验不能撤回已流出的 Delta；若正文必须先审后展示，应用需要缓冲完整结果。
- 断连后先按会话代次和稳定 turnId 查询提交结果；去重提交不等于模型或工具恰好执行一次，不自动重试具有外部副作用的操作。
- 本次验证采用确定性模型与 H2；未验证真实外部模型、生产数据库方言、远程向量检索、pgvector 版本发布或生产负载。
- 业务需求变为审批、任务恢复或持久编排时，仍应选择相应任务模块，不能用普通聊天历史替代。

独立变异副本已在核验绝对路径后清理，原始日志、分类结果和本轮前快照保留于 `target/`；未修改全局工具或机器配置。

## Gemini 复核入口

请先按上述命令重跑，再核实：新增投影是否避免重复编号与空洞错位；完整组合是否只注入一份历史；是否可能在提交前交付成功 Complete；公开 SSE 是否泄露内部证据；失败和取消是否留下不完整轮次。另请单独评价该组合是否足以覆盖目标产品的真实用户任务；自动化接线测试无法代替真实模型评测与用户使用验证。

未执行 Git commit/push：本轮接线依赖原有未提交模块，为避免把原有改动一并纳入提交，保留当前工作区；仓库当前也没有配置 remote。
