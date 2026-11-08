# OpenAI 流式 usage 参数修复（2026-11-08）

## 修复范围

本次只处理准备结果中显式设置的 `OpenAiChatOptions.streamOptions` 被 Spring AI 1.1.8 后续复制改写的问题。OpenAI 仍是可选适配，demo 默认模型仍为 Ollama；测试调用本地 HTTP 替身，不需要 OpenAI 服务或密钥。

`OpenAiChatOptions.copy()` 经由 `fromOptions()` 调用 `getStreamUsage()`；该 getter 只判断 `streamOptions != null`，因此 `new StreamOptions(false)` 会被重建成 `true`。准备快照中的一次恢复无法阻止 ChatClient、工具治理及其他 Advisor 再次复制。

在准备参数装配时保存不可变的 `StreamOptions`，添加请求独立的流式 Advisor，以 `Integer.MAX_VALUE - 1` 排在原生模型 Advisor 之前。它复制当前参数，仅恢复保存的 stream 配置，并直接构造请求，避免 `request.mutate()` 隐式复制再次破坏值。其他 Advisor 对模型名、温度和工具等字段的修改继续保留。

未设置 stream 配置时不添加兼容 Advisor，继续使用模型默认值；同步调用仍由 Spring AI 正常移除 `stream_options`。这是平台准备请求链路的兼容修复，没有修改第三方 jar；直接在平台外调用原生 `OpenAiChatOptions.copy()` 的上游行为不变。后续升级 Spring AI 时应保留本次真实请求测试。

## 行为验证

`OpenAiStreamUsageIntegrationTest` 使用真实 `ChatClient`、`OpenAiChatModel` 和平台入口，通过回环 HTTP 服务检查最终 JSON。16 组参数覆盖：

- 流式与同步调用，显式 `false`、`true` 及未设置配置，模型默认 usage 的启用与关闭。
- 同一请求两次调用，或同一 Flux 两次订阅。
- 后置 Advisor 主动执行 `request.copy()` 并改变温度，确认 usage 保真且温度修改保留。
- 真实工具调用及其第二次模型请求，确认每次 HTTP 请求的配置一致。

修复前先运行基础 12 组测试：显式 false 的两组流式用例失败，实际请求为 `"include_usage":true`，其余 10 组通过。日志：`target/openai-usage-red.log`。补充工具轮次并修正替身的流结束空文本处理、工具注册后，16 组全部通过，日志：`target/openai-usage-green.log`。

完整验证使用 JDK 22、Maven offline：`mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify`，共 **328 项测试**（demo 313、web 15），零失败、错误和跳过，格式校验通过。日志：`target/openai-usage-verify.log`。

## 操作记录

1. 复核 `ub-mode`、编码约定及最近会话报告，读取实际依赖字节码，确认多次复制与模型参数合并路径。
2. 新增 HTTP 请求回归并确认 false 到 true 的失败证据，避免仅检查准备快照或 mock 模型。
3. 在可选 OpenAI 适配中集中恢复配置，提取 options 装配方法，维持各函数复杂度阈值。
4. 加入默认值、重复订阅、后置复制与工具循环验证，仅格式化本次两个生产文件和新增测试文件。
5. 全量构建及覆盖率报告通过，实际运行 `crapper`、`dryer`，对本次新分支和顺序运算执行定向 `mutator`。
6. 核对变异执行记录与测试失败摘要，完成全局编码检查和差异检查；将工具指标归入本轮 target 目录，保留既有未提交工作，未创建提交或推送。

工具与交付结果：

- `crapper --use-existing-coverage --threshold 9.99` 通过，全仓最大 CRAP 为 9.0025；本次新增 `applyOptions`、`preserveStreamOptions`、`adviseStream` 分别为 3、2、1，覆盖率均为 100%。日志：`target/openai-usage-crapper.log`。
- `dryer --threshold 0.8` 仍为原有 22 对候选，无本次新增候选。日志：`target/openai-usage-dryer.log`。
- `mutator --no-coverage --mutate-all --lines 38,65,107` 定向执行本次新增分支与顺序运算的 4 个位点，4 个均因真实测试失败被检出，零存活、零无效编译。`--no-coverage` 仅表示显式执行所选位点；覆盖率由独立 JaCoCo 报告提供。隔离 runner 复用上一轮 javac/JUnit 执行器，并纳入本次 HTTP 回归测试；基线通过。日志：`target/openai-usage-mutator.log`，独立执行记录：`target/openai-review/mutation-runs/`。
- 对本次两个生产文件、新增测试及本文运行 `encoding_guard.py --check-question-runs`，4 个文件通过；`git diff --check` 通过。工具指标保存于 `target/openai-review/metrics/`。

## 原有评审候选

此前的 3 个等价存活变异、15 个无法编译的变异及保留的独立 setter/路由候选，本次不修改。等价变异经审查不改变现行业务行为；无法编译的变异不构成可执行业务逻辑，也不计入有效测试检出；setter 和路由分别承载不同字段、类型或入口职责，结构相似本身不是功能缺陷。具体依据仍见[续评报告](2026-11-08-framework-review-followup.md)。
