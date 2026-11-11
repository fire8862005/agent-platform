# 上下文、会话与 RAG 可行性实现

## 目标与边界

按 ub-mode 将前轮梳理落为可运行、可验证的能力。已有执行器、父子调用、期限和来源机制继续复用；上下文预算提供显式启用的机制，存储和检索采用独立样例，不默认启用记忆或外部服务，不建设第二套工作流引擎。

## 操作记录

1. 读取 ub-mode、cn-repo-guardrails、现行扩展契约及最近能力评估，确认默认行为与业务策略边界。工作区最初只有未跟踪的 `.codegraph/` 和 `target-platform-install.log`，不纳入本次提交。
2. 核对 Maven 实际使用 JDK 17，构建进程切换到已有 JDK 22；启动全量基线验证，日志 `target/context-baseline.log`。仓库仅一个工作树、没有 remote，最终可以本地提交但无法 push。
3. 优先验证上下文预算能覆盖原生记忆、RAG 注入和每次工具循环，而不是只校验用户输入；先查当前 Spring AI 1.1.8 的实际调用边界，再写行为红灯测试。

## 阶段验收

- 上下文：最终模型请求与后续工具轮均受预算约束；必要消息和工具协议不被静默破坏；同步、流式和超限行为一致。
- 会话：展示持久化重载、会话串行化、失败不提交及租户/主体归属，明确示例与业务权限边界。
- RAG：真实索引与检索，验证版本/范围过滤、最终来源及可重复的检索评估；模型生成正确性不以替身测试冒充。
- 编排：使用已有子调用与结构化状态展示最小交接，不复制全部父上下文，不增加通用任务数据库。

后续实现、红绿测试、工具检查和交付限制继续记录于本文。

4. 全量原始基线 verify 通过。预算行为红灯为 8 用例中 6 个预期失败（未拒绝超限），日志 `target/context-budget-red.log`。
5. 实现显式预算 Advisor 和可替换的文本估算器；用原生 ToolCallAdvisor 覆盖第二轮模型请求，不改默认装配。13 个预算及估算用例通过，日志 `target/context-budget-green.log`。流式原生 RAG 会包装错误，测试按异常链核对根因。
6. 会话样例先验证持久化重载和跨实例并发冲突：红灯 3 用例中 2 个行为失败；修正原生建表脚本非幂等以及 ID 长度不适合复合身份的问题，使用样例专用 schema。模型在事务外，成功后 revision CAS 与 memory.saveAll 同事务提交；3 用例绿灯，日志 `target/conversation-green.log`。
7. 上下文组件与使用说明已提交 `10a8c83`。添加独立 `samples/context-rag` 模块，避免业务持久化与索引策略进入 starter 默认配置。
8. RAG 先以空实现运行，4 个行为用例全部红灯；加入 TokenTextSplitter、SimpleVectorStore、范围/版本 FilterExpression、原生 RetrievalAugmentationAdvisor 与实际来源列表后全部通过。另补重复 source/version 的红灯，避免 chunk ID 覆盖；在 embedding 前拒绝重复来源。
9. 交接测试首次因 AgentProperties 构造方式错误而未编译，修正后补验空实现的行为红灯（1 失败、1 错误），恢复实现后通过。复用 Runtime 和 callAgent，限制 Brief 大小，校验 Findings 结构和来源白名单；不传父会话。
10. 补充数据库写入后失败回滚、历史完整对保留、空/截断响应不提交，以及 CLI 四种模式的接线验证。独立模块 17 用例绿灯，随后增加重复来源用例。真实模型与 embedding 尚未验证，不将确定性替身的 Recall/MRR 当成业务质量结论。
11. 完成 JDK 22 下全量 verify 与 JaCoCo：539 测试，0 失败，0 错误，3 个真实外部服务用例跳过；独立样例 18 用例通过。打包 jar 的 help 命令启动并正常退出。localhost:11434 不可用，未运行真实 Ollama 生成和 embedding。
12. dryer 在本次新增生产代码中未发现相似度 ≥0.8 的重复候选。crapper 使用覆盖率报告后，新增方法最高 CRAP 为 9。Spring AI 模块的 report 在 demo 测试前生成，首次报告显示 0 覆盖；完成下游测试后重新生成 report，确认覆盖率数据和复杂度门禁通过。正在针对输入/输出预算比较分支运行 mutator。
13. mutator 首轮选择 7 个预算比较变异，4 个杀死、3 个存活，暴露出测试未断言 maxTokens=1 和估算为 0 应允许。补充同步/流式两个行为用例，不修改生产逻辑；重跑并加入 inputLimit 运算与会话 revision 提交检查，所选 11 个变异全部杀死、0 存活。这是关键分支的定向变异验证，不代表所有变异点均已执行；日志 `target/context-mutator-final.log`。
14. 原始代码收尾定向 verify 通过：预算 15 用例、独立样例 18 用例，共 33 个新增用例通过，同时检查格式和重新打包，日志 `target/context-final-verify.log`。前述全量 539 是补充最后两个测试前的全量结果，不将定向运行冒充再次全量运行。23 个本次变更文件的全局 encoding_guard 与 git diff --check 通过，日志 `target/context-delivery-check.log`。
15. 样例已提交 `8e5a83c`。质量工具生成的 `.metrics/` 移至 `target/context-quality/` 保留审阅；变异工具已自动回收 worker checkout，无新增 Git worktree。原有 `.codegraph/` 与 `target-platform-install.log` 保留且不提交。仓库仍无 remote，无法 push；只完成有序本地提交。

## 交付入口

- [上下文预算使用说明](../context-budget.md)
- [可运行样例、命令与适用边界](../../samples/context-rag/README.md)
- 质量报告：`target/context-quality/crap.edn`、`dry.edn`、`mutate/*.edn`。
- 可执行产物：`samples/context-rag/target/quick-start-boot-context-rag-sample-0.1.0-SNAPSHOT.jar`。

## 术语

上下文预算限制一次模型请求的估算输入；输出预留为生成留窗口；revision CAS 是“版本未变才提交”的乐观并发控制；RAG 的 retrievedSources 记录实际检索来源；Brief/Findings 是子 Agent 的显式输入/输出状态，不是可靠任务引擎或事实证明。
