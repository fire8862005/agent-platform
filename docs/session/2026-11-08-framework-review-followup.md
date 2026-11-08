# 框架全范围续评（2026-11-08）

## 范围与变更边界

继续执行用户明确调用的 `ub-mode`，实际运行 `crapper`、`dryer`、`mutator`，对发现的问题完成本地修复与验证。首轮已复现并修复 URL 媒体快照拒绝原生 String 数据、准备结果改变 OpenAI `includeUsage=false` 两个缺陷，证据见 [首轮报告](2026-11-08-framework-review.md)。

全仓 Java/Python 源码参与 CRAP 与重复检查；变异执行覆盖 core、spring-ai、web、local sample、remote sample 的 Java 主源码。demo 中的委派工具另外补充行为测试。工具不支持的构造器、方法调用删除、switch 分支等算子不能据此声称已覆盖。没有调用真实模型服务。

本轮继续以已有未提交 preparation 实现为基线，保存字节快照到 `target/ub-review/baseline`，按实际差异选择编辑、格式化和编码检查范围。保留用户其他未提交改动与暂存区。没有新建 worktree；仓库无 remote，且改动依赖用户原有未提交功能，因此不混合提交或推送。

## 改进与行为证据

| 问题 | 处理与原因 | 验证 |
| --- | --- | --- |
| 六个函数 CRAP 达到或超过 10 | 拆分请求装配、保留槽渲染、Advisor 合并、执行源、生命周期与终态观测；准备资源的迟到处理和失败终止各自集中 | 原有准备、取消、超时、父子调用测试及新增边界测试；保持 Reactor 操作顺序与锁边界 |
| metadata 标量判断过多 | 用明确支持的类型集合表达数据形状，继续拒绝未知可变对象，递归复制集合与字节数组 | 14 类标量/null 与嵌套集合的双向快照隔离测试 |
| 成功证据判断、清理异常附加重复 | 成功证据按 Kind 共用判断；`ExecutionFailures.suppress` 统一保留主错误并防止 self suppression | 工具/检索证据、多个清理失败及生命周期回调失败测试 |
| 会话 ID 校验分散 | 三个入口共用 Spring `Assert.hasText`，保持原异常类型、消息及合法值原文 | null、空串、空白、Unicode 空白与合法值测试 |
| 两处配置重复复制及未使用方法 | 字节码确认原生 `copy()` 已复制标准 stop 序列和 OpenAI headers，删除重复复制；删除无调用方的包级 `defaultToolResolver()` | 保留源/返回值隔离断言、全量构建和调用方检索 |
| 测试遗漏精确边界与终态幂等 | 补充最大输入长度、回答拦截标志、重复完成/失败/取消、迟到资源登记与通知、清理失败后不可重复 close、耗时及脱敏日志 | 先验证现行正常行为，再用变异确认断言能够检出相应错误 |
| 模板保留槽、自定义请求实现与远程输入边界未充分断言 | 补充只替换一个槽时的渲染、准备文本花括号保真、拒绝自定义实现中的不支持槽，以及空/错客户响应 | 使用真实 ChatClient、本地 HTTP mock 与公开调用入口 |

CRAP 基线与复测（使用实际覆盖率报告）：

| 函数 | 基线 | 处理后 |
| --- | ---: | ---: |
| `CustomerAgentDelegationTool.call` | 30.0 | 5.0 |
| `PreparationSnapshots.options` | 20.8 | 6.0 |
| `PreparationSnapshots.value` | 20.2 | 6.0 |
| `PreparedRequestAssembly.apply` | 18.9 | 9.0 |
| `AgentRequestExecutor.governed` | 14.0 | 4.0 |
| `AgentPreparationContext.add` | 12.7 | 9.0 |

## Dryer 逐组处置

初始共 24 对相似度至少 0.8 的候选。已合并两组真实重复判断，三个会话 ID 入口共用标准校验。其余候选保留独立的类型与职责，不能把结构相似直接等同于同一个领域决策：

| 候选组 | 处置理由 |
| --- | --- |
| `EvidenceTrace` 两个成功判断 | 合并为 `hasSuccessful(Kind)` |
| lifecycle / preparation 的 suppressed 错误处理 | 合并为 `ExecutionFailures.suppress`，准备清理循环也复用 |
| 三处会话/记忆 ID 校验 | 共用 `Assert.hasText`；剩余方法只分别赋值与保留各自错误消息 |
| `ApiExceptionHandler` 两个 handler | 不同异常对应不同 HTTP status、detail；独立路由必须保持 |
| `DemoAnswerLifecycle` 三个终止回调（3 对） | 接口要求独立阶段，分别记录 complete/cancel/close，不引入只隐藏事件名的包装方法 |
| `ToolDemoController.local/remote` | 两个公开路由已复用 `execute`；路由声明保留各自工具 ID |
| `AgentDefinition.Builder` 两个 setter | 不同类型和字段的扩展点，保留编译期类型约束 |
| preparation system/user/options 与 request preparer setter（6 对） | 不同类型、字段及职责；共同的非空决策已使用 `Objects.requireNonNull` |
| request agentId/subjectId/tenantId/workDir setter（6 对） | 只有字段赋值，保持清晰的具名 API |
| local/remote provider bean | 两个独立可选模块，不为几行装配代码增加样例之间的依赖 |

最终候选清单保存于 `target/ub-dryer-final.log`。保留上述候选是设计判断，不声明重复率为零。

## 变异执行与计数口径

原生 mutator 的 Java worker 为 symlink 覆盖目录，若直接跑 Maven，会复用兄弟模块 target，可能加载旧 class。为确保实际执行变异，临时 runner 对唯一私有源码执行独立 javac 编译，变异 class 放在 classpath 首位；JUnit launcher 先核对 CodeSource，再运行对应真实测试。每个 worker 有独立输出目录，不并发改写主源码与主 classes。

首轮全范围扫描共 239 位点，工具原始统计 167 KILLED、65 SURVIVED、7 UNCOVERED。其 KILLED 包含编译不成立的 String `+ -> -`、破坏 Java pattern variable 作用域的变异和缺少完整执行记录的运行，不能直接作为有效检出数。后续 runner 分别保存测试失败、通过、无效编译、超时与基础设施失败；编译失败不计测试检出，缺少记录的项重新执行。

曾因测试集合选择过窄，执行上下文的变异未运行准备治理测试；扩大测试选择并补齐行为边界后复测。等价变异按语义分析记录，不编造依赖内部实现的断言。

最终原始统计 230 位点：227 KILLED、3 SURVIVED、0 UNCOVERED。其中 15 个无效编译（12 个字符串减法、3 个 pattern variable 作用域失效）从有效检出中排除，得到 **212 个有效检出、3 个等价存活、15 个无效变异**。未使用工具显示的 98.7% 作为测试检出率。位点从 239 减至 230 来自删除冗余复制、统一校验及代码重构；没有修改工具或测试来掩盖存活项。

三个等价存活的依据：

| 变异 | 不改变行为的依据 |
| --- | --- |
| `AgentClient` 空输出长度 `0 -> 1` | 配置要求最大输出长度为正数，0 与 1 均通过该校验，实际 text 不变 |
| `AgentPreparationContext.prepareCompletion` 的 `ended || resourcesClosed` 变为 `&&` | 多出的扫描只访问已经移出或完成的资源；终止后登记由 `ended` 立即处理，`Entry.done` 仍保证最多执行一次 |
| `prepareCompletion` 调用 `finish(pending, false)` 的 `false -> true` | pending 已过滤为非 notification 条目，`!entry.notification || failed` 对这些资源恒为 true |

最后一次全范围增量确认显式使用 `--no-coverage --since-last-run` 运行剩余/未覆盖位点；这表示显式选择执行，并不把它当作覆盖率测量。独立的 JaCoCo 报告仍由全量测试生成。日志分别为 `target/ub-mutator.log`、`target/ub-mutator-retest.log`、`target/ub-mutator-final.log`，每次实际运行的 JSON、测试输出和变异差异位于 `target/ub-review/mutation-runs/`。

## 操作日志

1. 复核技能、当前任务与首轮报告，保存本轮基线；不遍历无关历史。
2. 实际执行三个工具，补齐各模块 JaCoCo 数据后重新确定 CRAP 基线，避免把缺报告误判为零覆盖。
3. 先补 metadata、标准 options、委派工具的行为测试，再分块提取高复杂度逻辑；相关测试 92 项通过。
4. 运行全仓测试与报告，重构阶段 255 项通过，所有函数 CRAP 低于 10。
5. 建立隔离的变异执行器，核验真实变异 class 被加载，并抽查失败输出；完成五个模块的全范围首轮执行。
6. 根据存活项补边界、终态、迟到资源、模板、自定义实现、远程响应和工具结果测试；区分等价逻辑与实际缺口。
7. 通过依赖字节码确认重复复制，删除冗余代码；归并重复校验和 suppressed 处理。
8. 仅格式化本轮 Java 文件，扩大后的全量测试 306 项通过，再补清理失败后最多关闭一次的断言并定向通过。
9. 对存活、新覆盖与改写函数执行复测，完成最终验证、编码检查与工作区差异核对；具体结果见下。

## 最终验证

- JDK 22：`mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 通过，**312 项测试**（demo 297、web 15），零失败、错误、跳过；所有模块格式校验通过。日志：`target/ub-review/final-verify.log`。
- 重新生成所有模块 JaCoCo 报告（demo exec 覆盖共享模块，web 使用自身 exec），`crapper --use-existing-coverage --threshold 9.99` 通过。全仓没有 CRAP 达到 10 的函数，最大值为 `selectTools=9.0025`。日志：`target/ub-crapper-final.log`。
- `dryer` 最终仍报告 22 对候选，逐组判断见前表；相同校验决策已共用标准函数，具名 setter/路由保持独立。日志：`target/ub-dryer-final.log`。
- mutator 有效执行、无效编译及三个等价存活的计数与解释见前节；未宣称框架不存在其他缺陷或所有算子均受支持。
- 额外重跑 local sample 的两个位点，1 个实际断言失败、1 个无效编译，补齐首轮缺少完整输出的记录。日志：`target/ub-review/local-mutation-audit.log`。所有记录为 `failed_tests` 的实际运行均核对 JUnit 失败摘要；校正后的快照统计见 `target/ub-review/audit.json`。
- 全局 `encoding_guard.py --check-question-runs` 检查本轮实际修改的 22 个文件（20 个 Java、2 个会话文档）通过。`git diff --check` 和新增/修改文件行尾空白检查通过，暂存区为空。
- 根目录工具产物 `.metrics/` 归入 `target/ub-review/metrics/`，保留日志与基线供复核；无仍在运行的变异 worker，无额外 worktree 可清理。
- 构建统一使用进程内 `JAVA_HOME=C:\Users\roggie\.jdks\corretto-22.0.2` 与 Maven offline，不修改机器环境。
