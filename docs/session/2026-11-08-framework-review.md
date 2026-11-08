# 框架评审与修复（2026-11-08）

本文记录首轮定向修复。用户要求继续后，已扩大评审与三个工具的实际执行范围；最新结果与剩余限制见 [框架全范围续评](2026-11-08-framework-review-followup.md)。

## 范围与基线

按 `ub-mode` 评审当前工作区，包含调用入口、请求准备、工具治理、执行期限、生命周期与资源清理、执行证据和 SSE 交付。使用 CodeGraph 定位调用链，再核对现行扩展契约与测试；不把历史 CODE_REVIEW.md 当作当前待办。

开始时存在一批未提交的 preparation 功能改动。本轮保留这些改动，仅修改 `PreparationSnapshots.java`、`OpenAiPreparationOptions.java`，新增 `PreparationSnapshotRegressionTest.java` 与本文。没有改动现有测试或其他业务功能。

基线使用 JDK 22 执行 `mvn -o -B -ntp verify` 通过，共 226 项测试（demo 211、web 15）。日志：`target/review-baseline.log`。系统默认 Java 为 17，因此构建命令显式设置本次进程的 JAVA_HOME，不修改机器配置。

## 已复现并修复

| 问题 | 根因与影响 | 修复和行为验证 |
| --- | --- | --- |
| URL 媒体无法进入准备结果 | Spring AI 1.1.8 的 `Media.Builder.data(URI)` 把 URI 保存成 String；准备快照只接受 byte[] 与 URI，常规 URL 图片在构造结果时抛出 `unsupported prepared media data: java.lang.String` | 接受原生 String 媒体数据，继续保留字节数组复制。回归通过真实 ChatClient 的同步、流式入口检查最终 Prompt 中 URL、ID、名称和 MIME 类型 |
| 准备结果擅自改变 OpenAI 流用量选项 | 原生 `OpenAiChatOptions.copy()` 根据 StreamOptions 是否非空重建开关，导致显式 `includeUsage=false` 在准备结果中变为 true | 快照显式保留不可变 StreamOptions record；检查 true/false 均保持、修改源对象或返回副本不影响内部快照 |

先增加四个参数化回归案例再修改实现。红灯为 URL 案例两次错误、false 案例一次断言失败；日志：`target/review-red.log`。修复后与准备契约、资源治理测试一起运行，24 项通过；日志：`target/review-green.log`。

OpenAI 修复保证准备结果及 `onPrepared` 可读取的配置值；Spring AI 后续 ChatClient/Model 仍会使用其自身的原生 copy，不能据此声称已修复供应商库中所有复制路径或验证远端 usage 行为。本轮未升级或替换 Spring AI，也未进行真实模型服务联调。

## 操作记录与原因

1. 读取 ub-mode、编码约定、CodeGraph 说明和最新相关会话记录，确认接口契约及已有改动边界。
2. 执行全量基线构建，区分已有功能与新发现的缺口。
3. 审查准备装配、同步/流式执行与子调用、资源终止、工具包装、观测及 SSE 源码，结合现有取消、期限和隔离测试核对行为。
4. 使用 javap 核对当前依赖版本的 Media 与 OpenAI options 实现，避免按接口签名猜测内部表示。
5. 写失败回归、确认预期失败、完成两处修复；将响应格式复制提取为局部函数，降低 options 复制函数的复杂度。
6. 执行 crapper、dryer 和 mutator。dry 的 0.8 以上命中主要是 Builder setter、字段校验和短小异常附加方法；保留清晰局部代码，未为结构相似的独立职责引入通用抽象。
7. mutator 定向运行媒体类型分支、ID 和名称保留的三个变异，全部 KILLED，无存活变异。完整扫描另有未选择的位点，不宣称全框架变异覆盖。日志：`target/review-mutator.log`、`target/review-mutator-scan.log`。
8. 仅格式化本轮三个 Java 文件，执行最终全量构建、覆盖率检查、编码检查与 diff 检查，结果见下。

仅有当前主工作区，没有本轮创建且可清理的额外 worktree。仓库未配置 Git remote；本轮修复依赖用户尚未提交的 preparation 文件，因此保留工作区供整体审阅，不把这些既有改动一并提交，也无法推送主线。

## 最终验证

- JDK 22：`mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 通过，231 项测试（demo 216、web 15），无失败、错误或跳过，含所有模块的 Java 格式校验。日志：`target/review-final.log`。
- 新增第五个案例验证 OpenAI 响应格式中的嵌套 Schema、集合与映射快照隔离；格式化后已随最终全量构建通过。
- 从 demo 的 JaCoCo 执行数据生成 spring-ai 覆盖率报告，再运行 `crapper --use-existing-coverage`。本轮修改方法的 CRAP：`media=6.2`、`copy=9.0`、提取的 `copyResponseFormat=2.0`。未改动的 `options=20.8`、`value=20.2` 仍是复杂度/覆盖率债务，不宣称全仓库均低于 10。日志：`target/review-crapper-final.log`。
- `mutator --no-coverage --lines 43,49,52 --max-workers 1 --test-command ... PreparationSnapshots.java` 实际运行三个位点，3 KILLED、0 SURVIVED。`--no-coverage` 表示显式选择这些位点，不代表测得全量覆盖率。变异产物移入 `target/review-metrics/final`，未保留仓库根目录生成物。
- 全局 `encoding_guard.py --check-question-runs` 检查本轮四个文件：两个实现、一个新增测试和本文，全部通过。
- 对照 `git status -sb`、`git diff --name-only`、`git diff --cached --name-only`，确认暂存区未变；`git diff --check` 通过。新文件另外检查 UTF-8 与行尾空白。
