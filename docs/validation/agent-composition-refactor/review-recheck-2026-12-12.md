# Agent 组合重构修复后独立复核（2026-12-12）

依据：[spec](../../session/2026-12-11-agent-composition-spec.md)、[整体审核及实施者修复记录](review-batch-2026-12-12.md)。本轮将 F5/F6 的修复、有效组合、关联执行路径与全仓回归一起复核，完成后统一交付结论。

**结论：本轮整体验收复核通过，未发现需要新增或重开的缺陷。F5/F6 可保持 RESOLVED，F1–F4 原复现继续通过，当前 G0–G7 的 PASS 结论无需撤回。** 已独立完成下方源码、探针、全仓、场景和站点验证；历史红灯与变异缓存的证据边界单独列明。不把回归通过解释成任意组合无缺陷的证明。

## 1. 按根因和契约统一复核

| 范围 | 核查与独立证据 | 判断 |
| --- | --- | --- |
| F5 统一入口 | [AdvisorCompositionValidator.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AdvisorCompositionValidator.java) 第 71–112 行集中校验已知 RAG/Memory 与装配、预算、工具及受管循环的关系；Factory.build 与 PreparedRequestAssembly 共用校验 | 无各入口分散补丁，无静默重排，无反射读取 Spring AI 私有配置 |
| F5 非法顺序 | 原独立 24 组探针重跑，覆盖 defaultAdvisors、平台 advisors、configure、prepare × 同步/流式 × 预算后/同序/默认 0 | 静态 8 组在 build 拒绝；动态 8 组在进入 Advisor 链前拒绝；有效顺序但输入超限的 8 组由预算拒绝；全部 calls=0，默认 0 对照估算输入为 2361 |
| F5 有效组合 | [AdvisorOrderingGovernanceTest.java](../../../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/AdvisorOrderingGovernanceTest.java) 的大文档拒绝、小文档成功对照、独立预算、Memory 默认及违规顺序、工具后续轮次完整输入和裁剪重计数 | 正式 69 用例已在本轮全仓 verify 执行通过，不依赖“拒绝所有组合”过关 |
| 单次与每轮增强决策 | spec 6.2 仅要求“需要每轮参与”时位于工具循环之后。核对本地 Spring AI 2.0.2 sources.jar：Memory 默认 MIN+200，ToolCalling 默认 MIN+300；工具链 copy(this) 重入下游，fullTurnHistory 保留工具循环前输入 | 接受保留默认单次 Memory、允许显式单次 RAG 的决策；默认 RAG order=0 每轮参与，不需为此修改 spec |
| 可选 RAG 依赖 | 独立 JVM 从 classpath 移除 spring-ai-rag，先确认 RetrievalAugmentationAdvisor 不可加载，再经公开 Factory.context 创建 Client 并 answer | absent=true、answer=ok、Outcome.SUCCEEDED；可选类识别不使无 RAG 应用启动/执行失败 |
| F6 文档契约 | 对照 AnswerExecutionPipeline 的 finalizePhase、ManagedExecutionPipeline.finishLifecycle，审阅三篇现役页面 | 已说明 Delta 可先发、正常终结后才交付文本 Complete、历史提交后回调失败需 find 对账、TaskRunStreamSupport 保留外层任务提交；不混同原生响应片段 |
| F1–F4 关联治理 | 原 run_probe.py 与 run_failure_probe.py 重跑 | 阻塞 onStart 及时交付超时；取消投影不开始 append；原生完成阶段超时失败；阻塞 onError/close 不阻塞错误交付；普通业务失败清理超期仍仅 FAILED，7 条观察满足预期 |
| 其他能力/旧入口 | 本轮全仓回归覆盖原 C01–C15 测试；活跃源码与站点退役符号重新检索 | 未发现旧 AgentDefinition、AgentContextSupport、TaskAgentSupport.configure、ConversationSupport.answer 或 AgentClientFactory.create 残留；上轮全能力源码核查范围见整体审核历史 |

本地实际依赖证据位于 D:/m2/org/springframework/ai/spring-ai-client-chat/2.0.2/spring-ai-client-chat-2.0.2-sources.jar，涉及 ToolCallingAdvisor、Advisor、MessageChatMemoryAdvisor。核查脚本 target/agent-composition-review/recheck_api.py 输出默认顺序、链复制和 fullTurnHistory 的对应源码行。在线检索未获得可用版本结果，本轮 API/行为判断以实际运行版本源码和编译执行为准。

## 2. 独立执行证据

| 检查 | 实际命令 / 报告 | 结果 |
| --- | --- | --- |
| 全仓回归 | 加载 scripts/use-jdk25.ps1 后 mvn -B -ntp verify；target/agent-composition-review/recheck-maven-verify.log、recheck-summary.json | exit 0，19 模块 BUILD SUCCESS；2670 tests、0 failures、0 errors、21 skipped；格式校验通过；AdvisorOrderingGovernanceTest 69/69 |
| 九类场景 | python -X utf8 scripts/verify-scenarios.py；target/agent-composition-review/recheck-scenarios.log；target/scenario-validation/20261212-010114-9d1a86cf/result.json | exit 0，9 场景全部 passed、unique_tests=786，0 失败/错误/跳过，含两组 Node；场景 01–09 分别为 59/69/37/30/97/260/97/53/104，存在重叠不相加 |
| 原顺序探针 | python -X utf8 target/agent-composition-review/run_batch_order_probe.py；batch-order-probe-output.txt | exit 0，24 组观察均满足修复后预期，无超限模型绕过；不是 24 组问答成功 |
| 原终态探针 | python -X utf8 target/agent-composition-review/run_probe.py 与 run_failure_probe.py | 均 exit 0，7 条观察通过 |
| 无 RAG 运行 | python -X utf8 target/agent-composition-review/run_optional_rag.py；optional-rag-output.txt | exit 0，RAG 类不存在，受管问答成功 |
| CRAP | crapper --use-existing-coverage --threshold 10，目标 AdvisorCompositionValidator.java | exit 0，最高 5.0；使用现有 JaCoCo 报告，不宣称本轮重新采集覆盖率 |
| DRY | dryer --threshold 0.80，目标 AdvisorCompositionValidator.java | exit 0，No duplicate candidates found |
| 变异 | mutator --scan 后执行 mutator --use-existing-coverage --max-workers 4，目标 AdvisorCompositionValidator.java；target/agent-composition-review/recheck-mutator.log | exit 0，30 KILLED、0 SURVIVED、0 UNCOVERED；默认 since-last-run 复用未变方法的已杀死记录，本轮未加 --mutate-all 强制重新执行 30 个变异，不宣称全新变异实验 |
| 图示一致性 | python scripts/render_architecture.py --check | exit 0，24 SVG + 11 diagram pages 一致 |
| Hugo | hugo --source site --gc --minify --baseURL https://fire8862005.github.io/agent-platform/ | exit 0，146 pages |
| 站点产物 | python scripts/check_site.py | exit 0，71 html、60 content pages、285 image references，无失效链接/锚点 |
| 文档 | python scripts/check_docs.py | 新增本记录后最终重跑，结果见下方交付检查 |
| 工作区空白 | git diff --check | exit 0；未跟踪文档另做逐文件检查 |

21 项条件跳过仍是外部 PostgreSQL 15 项、MySQL 1 项、RuoYi 3 项、本地 DOCX 1 项、planner fixture 导出开关 1 项；这些不计为执行成功。本轮不使用真实业务凭据启动外部环境，不声称已完成真实数据库、模型和服务联调。

## 3. 行动记录与交付边界

1. 按 ub-mode 延续上轮整体验收，使用 CodeGraph 先读当前修改及调用链，对照 spec 和最新修复记录；检查静态/动态入口及有效/无效组合，一次性收敛结论。
2. 独立运行全仓 verify、原 24 组及 7 条探针，新增仅位于 target 的无 RAG 依赖运行观察，核对 Spring AI 2.0.2 本地源码；随后串行执行九类场景。
3. 重跑相关结构工具和站点构建检查，核对变异工具的实际结果与复验范围，不以单一测试数或指标替代行为证据。
4. 使用 cn-repo-guardrails 更新本复核记录和验收入口；只改审核文档，不修改业务源码、测试、spec 或站点正文，不提交/推送，不处理已有未提交改动。
5. 此前红灯执行属于实施者记录，本轮确认现有测试断言与修复后行为，不追溯冒称亲自运行了实施者修复前代码。CRAP 使用已有覆盖；mutator 使用已杀死方法缓存，未新跑真实外部集成或完整变异实验。

本轮维护三份审核文档：本记录、验收 README 的独立复核入口、整体报告的独立复核入口。最终 check_docs.py 退出码 0（129 Markdown、60 site_pages、10 modules，无失效链接/锚点/问题）；全局 encoding_guard.py --check-question-runs 对三份文档退出码 0（inspected=3、missing=0）；补充逐文件 UTF-8/空白/控制字符/冲突标记检查全部 PASS，git diff --check 退出码 0。对本次修复的两份 Java 文件和三份站点正文亦补做编码检查，全部通过。
