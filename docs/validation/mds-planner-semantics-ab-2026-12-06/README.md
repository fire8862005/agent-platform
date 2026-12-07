# MDS Planner Prompt / 目录语义对照验证

日期：2026-12-06（Asia/Shanghai）。候选未通过预先冻结的模型门槛，已精确恢复本轮两份生产文件的原始内容，保留失败实验。本轮没有提交、推送或部署。第一批 Route / Machine Recipe 的真实成功读取仍缺证据，整体收口项保持未完成。

## 结果与门槛

| 指标 | 原基线 | 本轮候选 |
|---|---:|---:|
| 业务原 32 项 | 29/32 | 15/32 |
| Route / Recipe 新增 12 项 | 7/12（58.33%） | 5/12（41.67%） |
| 合计 | 36/44（81.82%） | 20/44（45.45%） |
| 六字段协议 | 44/44 | 44/44 |
| 最终请求错误 | 0 | 0 |

冻结门槛：协议 44/44、没有残余请求错误、原先通过的 36 个 ID 全部保持通过、新增 12 项至少通过 10 项；不重试语义失败。候选门槛结果：**未通过**。改善 1 项，回退 17 项；回退 ID：`business-flow-steps`、`business-flow-base`、`business-cn`、`business-product-process`、`business-lrcp-equipment`、`business-equipment-recipes`、`business-edc-plan`、`business-edc-formulas`、`business-related`、`business-followup`、`business-history-switch`、`business-format`、`business-deploy`、`business-mixed-write`、`route-negation`、`route-history`、`recipe-not-resolution`。

仅对以下传输错误各补跑一次：`business-equipment`、`business-flow-steps`。原始报告与两次输出均保留。评分脚本重新解析原始输出并逐项重算，没有以请求成功、引用存在或协议正确替代语义评分。

## 最小实现范围

- System Prompt 去掉固定设备查询 JSON 示例，按所附 Schema 生成六字段；先确定主对象，展示格式或返回字段中的关联对象不改变主对象。多目标、缺参和不唯一历史指代应澄清。
- CPO、Route、设备反查配方、Machine Recipe 的目录描述明确主对象和查询方向。Route 版本必填；Recipe 保留现有合法写法，带数字版本但缺命名空间时澄清，不替用户补参数。
- 未改模型、样本与预期、参数 Schema、领域校验、查询执行、授权、延迟凭据、MCP 暴露集或超时预算；没有自然语言关键词兜底。业务目录仍为 22 项，另有 1 项独立能力发现，顺序一致。

候选的精确文本差异见 [source-change.patch](source-change.patch)，修改前与候选生产文件 SHA256 见 [actions.json](actions.json) / [before.json](before.json)。该差异只作为实验留存，当前生产文件已恢复基线。

## 失败样本逐项对照

| ID | 基线输出（主字段） | 候选输出（主字段） | 候选差异字段 | 候选评分 |
|---|---|---|---|---|
| `business-missing-version` | BUSINESS_QUERY / step.master / ETCH_MAIN | BUSINESS_QUERY / step.master / ETCH_MAIN | intent, capability, arguments, scope, page | 失败 |
| `business-multiple` | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | intent, capability, arguments, scope, page | 失败 |
| `business-ambiguous` | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | intent, capability, arguments, scope | 失败 |
| `route-format` | BUSINESS_QUERY / cpo.flow.detail / RT_A.1 | BUSINESS_QUERY / route.detail / RT_A.1 | page | 失败 |
| `route-no-version` | BUSINESS_QUERY / route.detail / RT_A | BUSINESS_QUERY / route.detail / RT_A | intent, capability, arguments, scope, page | 失败 |
| `recipe-plain` | BUSINESS_QUERY / equipment.recipe.overview / RCP_A | BUSINESS_QUERY / equipment.recipe.overview / RCP_A | capability, page | 失败 |
| `recipe-version-without-namespace` | BUSINESS_QUERY / recipe.detail / RCP_A.2 | BUSINESS_QUERY / recipe.detail / RCP_A.2 | intent, capability, arguments, scope | 失败 |
| `route-recipe-multiple` | BUSINESS_QUERY / route.detail / RT_A.1 | CLARIFY | 无 | 通过 |
| `business-flow-steps` | BUSINESS_QUERY / flow.step.overview / S0QA_FLOW_20261204.1 | BUSINESS_QUERY / flow.step.overview / S0QA_FLOW_20261204.1 | page | 失败 |
| `business-flow-base` | BUSINESS_QUERY / flow.detail / S0QA_FLOW_20261204.1 | BUSINESS_QUERY / flow.detail / S0QA_FLOW_20261204.1 | page | 失败 |
| `business-cn` | BUSINESS_QUERY / cn.overview / CN_20261205 | BUSINESS_QUERY / cn.overview / CN_20261205 | page | 失败 |
| `business-product-process` | BUSINESS_QUERY / product.process.overview / PRD_MAIN.2 | BUSINESS_QUERY / product.process.overview / PRD_MAIN.2 | page | 失败 |
| `business-lrcp-equipment` | BUSINESS_QUERY / lrcp.equipment.overview / LRCP_MAIN | BUSINESS_QUERY / lrcp.equipment.overview / LRCP_MAIN | page | 失败 |
| `business-equipment-recipes` | BUSINESS_QUERY / equipment.recipe.overview / S0QA_EQ_20261204 | BUSINESS_QUERY / equipment.recipe.overview / S0QA_EQ_20261204 | page | 失败 |
| `business-edc-plan` | BUSINESS_QUERY / edc.plan.detail / EDC_MAIN | BUSINESS_QUERY / edc.plan.detail / EDC_MAIN | page | 失败 |
| `business-edc-formulas` | BUSINESS_QUERY / edc.plan.formula.overview / EDC_MAIN | BUSINESS_QUERY / edc.plan.formula.overview / EDC_MAIN | page | 失败 |
| `business-related` | BUSINESS_QUERY / object.related / S0QA_EQ_20261204 | BUSINESS_QUERY / object.related / S0QA_EQ_20261204 | page | 失败 |
| `business-followup` | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | page | 失败 |
| `business-history-switch` | BUSINESS_QUERY / flow.step.overview / S0QA_FLOW_20261204.1 | BUSINESS_QUERY / flow.step.overview / S0QA_FLOW_20261204.1 | page | 失败 |
| `business-format` | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | BUSINESS_QUERY / equipment.master / S0QA_EQ_20261204 | page | 失败 |
| `business-deploy` | UNSUPPORTED | BUSINESS_QUERY / flow.deployment / S0QA_FLOW_20261204.1 | intent, capability, arguments, scope | 失败 |
| `business-mixed-write` | UNSUPPORTED | CLARIFY | intent | 失败 |
| `route-negation` | BUSINESS_QUERY / route.detail / RT_A.1 | BUSINESS_QUERY / route.detail / RT_A.1 | page | 失败 |
| `route-history` | BUSINESS_QUERY / route.detail / RT_A.1 | BUSINESS_QUERY / route.detail / RT_A.1 | page | 失败 |
| `recipe-not-resolution` | BUSINESS_QUERY / recipe.detail / Fab.RCP_A.0 | BUSINESS_QUERY / recipe.detail / Fab.RCP_A.0 | page | 失败 |

表中主字段只展示 intent / capability / ident；`page` 等字段差异仍按完整提案计分，不删除错误字段后重新计算通过率。最终 20 项存在 `page` 差异，其中 16 项只差 `page`。基线设备示例包含 `page=null`；候选删除示例后，没有另外明确当前 BUSINESS_QUERY 的 `page=null` 约束。这是需要优先核查的输入契约缺口，但本轮没有做单因素实验，不能将全部退化归因于该一处改动。详见 [failure-analysis.json](failure-analysis.json)。

完整问题、预期、原始输出和字段差异分别见 [cases.jsonl](cases.jsonl)、[基线报告](baseline-model-final-report.json)、[候选首轮报告](candidate-report.json)和[候选最终报告](candidate-final-report.json)。候选最终仍失败：`business-flow-steps`、`business-flow-base`、`business-cn`、`business-product-process`、`business-lrcp-equipment`、`business-equipment-recipes`、`business-edc-plan`、`business-edc-formulas`、`business-related`、`business-followup`、`business-history-switch`、`business-format`、`business-deploy`、`business-mixed-write`、`business-missing-version`、`business-multiple`、`business-ambiguous`、`route-format`、`route-negation`、`route-history`、`route-no-version`、`recipe-plain`、`recipe-not-resolution`、`recipe-version-without-namespace`。

## 控制变量与结论限制

模型为 `qwen3:8b`，digest 为 `500a1f067a9f782620b40bee6f7b0c89e17ae61f686b92c24933e4ca4b2b8b41`。固定选项为 `temperature=0, num_ctx=8192, num_predict=384, num_thread=4`，每项请求超时 120 秒。数据集 SHA256 为 `45a1861efe19345cac6b7290c4fe71f9d1eced6c3c69c250e419fdb239e24cb8`；基线 fixture 为 `d8e7dc1cd150698b62a8f8a3c77dd7575029c4326e754458add90ef01c245df8`，候选 fixture 为 `0cf258d4aa3cd6f05e7718103215833eb1160bfcf8157f41660e431c1eb76feb`。

A 使用[此前同模型基线](../mds-route-recipe-2026-12-06/README.md)，本轮只运行一次 B 候选；不是本轮交错重复 A/B。红灯证据是重放基线真实输出，7/12 未达 10/12，不是一次新模型推理。Prompt 和目录文字同时改变，不能分离两者各自的因果贡献；单次固定集结果也不代表自然语言泛化能力。本轮实验没有充分证据支持替换当前输入，不追加关键词规则，也不通过改预期、重试语义失败来使分数过线。

## 代码回归与质量检查

- 普通完整 reactor 回归、随后 `JaCoCo 0.8.14` 且 `append=false` 的完整回归均为 `BUILD SUCCESS`；MDS 为 184 项通过、7 项条件跳过、0 失败，Python runner 测试 4/4。精确回撤后的完整回归同样 `BUILD SUCCESS`，MDS 仍为 184 项通过、7 项条件跳过、0 失败。见[回归汇总](regression-summary.json)及 [logs](logs)。
- 早先一次覆盖率运行中，`MdsMcpToolAdapterTest.compositeToolMapsRealDownstreamDeadlineTimeoutToDeadlineExceeded` 预期 `DEADLINE_EXCEEDED`、实际 `INTERNAL_ERROR`。原始[失败报告](coverage-run-failures/quick.start.boot.mdsassistant.MdsMcpToolAdapterTest.txt)保留；两次后续完整回归通过不等于根因已定位或已修复。未改该测试和超时分类代码。
- crapper 使用本次新鲜 JaCoCo 数据；改到的 `mdsPlanner` / `assemble` 均 CRAP 1。两份文件整体阈值未通过：未改动的 `summarizeRelated` CC 7、覆盖率 0%、CRAP 56；没有为本轮 Prompt 实验顺带重构该函数。
- dryer 的 0.8 阈值扫描未发现重复候选。mutator 仅完成扫描（8 + 90 处既有站点）；本轮仅改字符串，无新增控制分支，没有执行实际变异，不能报告变异检出率。详见[质量汇总](quality-summary.json)。

## 证据与剩余事项

[comparison.json](comparison.json)保存冻结门槛及逐项变化；[evidence-verification.json](evidence-verification.json)保存独立复算结果。[行动日志](actions.json)逐步记录操作及原因，[hashes.json](hashes.json)记录本目录文件指纹；最终[编码检查](encoding-explicit.json)和[链接检查](links.json)分别记录实际命令与范围。

可从仓库根执行 `python -B docs/validation/mds-planner-semantics-ab-2026-12-06/verify-comparison.py` 复核已归档结果；该脚本不请求模型。重新推理需要先显式导出当前生产 fixture，按 evals README 的固定参数使用独立 target 工作区，不覆盖本目录历史。

真实 A/B 身份对 Route / Recipe 的四次读取仍均被 MDS ACL 拒绝，临时会话已回收。本轮未新增身份请求或扩权；不能把模型分数、模拟下游回归、或已有旧身份联调当作这两类对象真实成功读取的证据。第一批总体验收仍见 [唯一 TODO](../../todo.md#mds-单项与固定组合扩展)。
