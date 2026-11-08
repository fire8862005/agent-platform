# 场景支持复查与修复（2026-11-08）

> 后续框架原则复评及追加 deadline 修复见 [框架能力原则评估](2026-11-08-framework-capability-assessment.md)；该记录补充本报告之后的变更和验证。

> 最近一次完整验证和当前剩余边界以框架原则评估文档为准。

## 结果

在 c8a2b68、a54140d 的基础上，按用户“还有需要做的吗，如果有就继续”的授权复查，修复两项可复现问题：并行调度受首项慢任务阻塞，以及子执行丢失父观测。没有增加公共 API、持久化任务或调度服务。

## 操作记录与原因

1. 沿用 ub-mode 与 cn-repo-guardrails，读取最新场景记录和本轮 Git 状态。CodeGraph CLI 查询可用，但标记执行器、上下文源码较索引更新，按提示定向读取当前文件；没有启动重新索引或修改现有未跟踪文件。
2. 审查批次调度发现 flatMapSequential 为保证输出顺序，会让已完成的后项占住名额。新增门闩测试：首项等待第三项启动，第二项完成后应立即启动第三项。原实现不能满足，slot-red.log 保留失败证据。
3. 改用 flatMap 限制活动调用，在全部完成后按 index 汇总排序。相同的输入顺序、并发上限和失败模式保持生效；slot-green.log 验证排队项及时启动、顺序与取消回归。
4. 新增真实 ObservationRegistry/ObservationHandler 测试，验证业务入口、根执行和子执行的观测父子关系。并行执行原先 parentObservation=null，observation-red.log 记录红灯。
5. 首次尝试仅在当前观测为空时使用父执行观测；联合 Spring 自动上下文传播测试后发现，非空 NOOP 也会覆盖关联。原先假设“非空观测就是有效父级”不成立，观察到 Reactor context、当前线程、调用方三个来源都可能携带空观测。
6. 移除子执行对这些隐式来源的父级选择，直接以可信父执行的 Observation 建立关联；根执行保留业务入口的原有观测选择。上下文增加仅内部可读的观测引用，保留既有构造器。参数化测试覆盖直接与并行子调用，observation-fixed.log 及最终全量构建验证。
7. 更新场景指南，说明名额及时释放和显式父执行观测。只格式化本轮 Java 文件；运行全量构建、覆盖率、crapper、dryer、变异和编码检查，并记录本地提交。未创建 worktree；没有 remote，不能推送。

## 验证

- `mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 使用 JDK 22，通过 **389 项测试**（demo 374、web 15），无失败、错误或跳过，格式检查通过。本轮新增 3 项：名额接续 1、直接/并行子观测 2。证据：target/scenario-followup/final-verify.log。
- `crapper --use-existing-coverage --threshold 9.99` 通过：全仓最高约 9.0，修改后的 governed=7、并行 call=2，均为 100% 指令覆盖。`dryer --threshold 0.8` 检查未产生需要抽取的新重复逻辑。报告：crapper.log、dryer.log。
- 定向 mutator 检查父级选择条件，另以隔离源码回放四项回归变异：恢复有序调度、取消结果排序、丢弃上下文观测绑定、丢弃父观测。共 **5 项均由实际 JUnit 失败检出**，无无效编译、基础设施错误或超时。所有变异独立 javac 编译并校验 CodeSource；审计 mutation-audit.json，完整记录在 mutation-runs。本轮范围是定向检查，不代表全仓变异覆盖。
- 通过全局 `encoding_guard.py --check-question-runs` 检查本轮 6 个文件，并检查 UTF-8 解码和行尾空白。清单：changed-files.txt；结果：encoding.log。工具产物集中在 target/scenario-followup，未纳入提交。

## 剩余边界

此次复查未发现其他必须立即改动的缺口。真实 MCP 地址、部署认证/TLS、服务端恢复与模型表现仍应在实际接入环境验证；当前没有提供这些环境信息。框架仍不承诺远端副作用回滚、全局递归并发上限或持久化恢复，完整边界见 [场景指南](../agent-scenarios.md)。
