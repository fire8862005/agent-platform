# 能力路由独立系统复核 R3（2026-12-05）

复核 Gemini 最新修复，设计保持 v9。当前**整体未通过**：原二十矩阵 5,464/5,464 独立重放全绿；新增六矩阵 1,737 条中 552 通过、1,185 失败；合计 **7,201 条：6,016 通过、1,185 失败**。失败归并为 B-R7（720）与 B-R8（465），两项业务根因仍未关闭。对应[设计 §8.2](../../capability-routing-architecture-design-2026-12-03.md#codex-stage-b-current-20261204)与[R3 审核](../../capability-routing-architecture-review-2026-12-03.md#codex-systematic-routing-r3-review-20261205)。[前轮归档](../capability-routing-systematic-review-r2-2026-12-04/README.md)保持原样。

## 证据口径

- [summary.json](summary.json) 与 [audit-runs.json](audit-runs.json) 对应本轮最终 26 组执行；原二十组 exit 0，六组新增 exit 1。[原始执行表](audit-runs.log)保留最终执行日志。exit 1 表示已发现断言失败；全部驱动编译成功，报告无未处理 ERROR。
- 1,185 是根因在交叉矩阵上的失败断言数，包含模式、对象类和历史维度，不是独立缺陷数，也不是模型准确率。配对对照同样计入总数，已去掉 keywordTargets 中因裸/引用两种目标表达而重复执行的前置类型对照。
- 真实模型、真实 MDS HTTP、真实 broker 调用均为 0。业务提案固定；普通测试使用 mock handler。scopeBoundaryHttp、scopeHttpForms、baseline-scopeHttp 使用真实 MdsQueries 与 MockRestServiceServer 验证过滤及结果投影。不能把 mock handler 次数当成真实 HTTP 次数。
- [source-snapshot.json](source-snapshot.json)记录 HEAD 7f83c43 加既有工作区的 18 生产 + 2 现役测试文件；[source-verification.json](source-verification.json)验证审核前后无漂移。HEAD 单独不能还原被审实现。本轮未改生产实现、现役测试或配置。
- [Maven](maven.log)独立执行 9 模块离线测试及格式校验：471 项运行 / 463 通过 / 8 跳过 / 0 失败 / 0 错误；MdsPlannerRoutingTest 19/19，见[build-summary.json](build-summary.json)。

## 新增结构交叉矩阵

三模式均为显式配置：AUTO（默认预算 1200）、FULL（预算 3000）、LEXICAL（预算 1200）。原二十矩阵保留原 AUTO/FULL 口径；新增六矩阵覆盖三模式。每条记录的 mode 表示配置模式，不声称 AUTO 固定以某一种 effectiveMode 执行。

| 矩阵 | 断言 | 通过 | 失败 | 对照与根因 |
| --- | ---: | ---: | ---: | --- |
| [keywordTargets](keywordTargets.json) | 594 | 198 | 396 | 22 个合法 ID × 裸/引用 × 缺省/空/正确 ident × 三模式；另有 198 条前置类型对照。B-R8：整词领域词表错误吞掉同名业务 ID，漏过滤执行/正确过滤误拒。 |
| [malformedTargets](malformedTargets.json) | 48 | 12 | 36 | 6 类非法显式目标 × 缺省/空过滤 × 三模式，另有 12 条真正全局正例。B-R8：非法目标消失后被当 GLOBAL。 |
| [malformedMultiplicity](malformedMultiplicity.json) | 480 | 120 | 360 | 10 类 × 6 类非法第二目标 × 当前/历史 × 三模式，另有 120 条唯一合法和两个合法目标对照。B-R7：非法第二目标丢失后执行首个合法对象。 |
| [versionedModifiers](versionedModifiers.json) | 306 | 66 | 240 | 10 类 × 4 种带点号的编码修饰 × 当前/历史 × 三模式，另有 66 条普通编码及真正同名字面目标对照。B-R7：独立版本扫描未应用修饰语判断。 |
| [dismissedTargets](dismissedTargets.json) | 264 | 132 | 132 | 10 类 × 4 种忽略表达 × 三模式的新/旧目标配对，另有明确全局与省略指代对照。B-R7：新目标正确提案误拒 120；B-R8：显式旧 ID 被忽略后的全局列表误拒 12。 |
| [scopeBoundaryHttp](scopeBoundaryHttp.json) | 45 | 24 | 21 | 5 问法 × 缺省/空/正确 ident × 三模式。B-R8：18 条 cred=1/http=1、total=2 返回 [FLOW.1, FLOW_B.7]；3 条正确 FLOW 过滤误拒。 |
| 新增合计 | 1,737 | 552 | 1,185 | B-R7 720 / B-R8 465，无重复归根因计数 |
| 原二十矩阵 | 5,464 | 5,464 | 0 | 原基线 2,098 + R2 扩展 3,366，逐组见 summary.json |
| 全部 | 7,201 | 6,016 | 1,185 | 26 组 |

scopeBoundaryHttp 的通过构成是：6 条明确全局查询的两行结果、3 条前置类型明确的正确 FLOW 单目标结果、15 条凭据前拒绝。范围守恒断言对缺省/空过滤允许准确补回目标或安全拒绝；正确参数正例必须保持可用。非法目标测试要求澄清，不要求系统支持非法 ID。JSON 中 domainIdentValid 为 recipeVersionControl=false 下的首个对象校验补充标记；Recipe 开关另由原 domainConfig 覆盖。

## 复验

仓库根目录运行（JDK 25、本机 Maven 缓存）：

```powershell
& .\docs\validation\capability-routing-systematic-review-r3-2026-12-05\run-audit.ps1 -JavaHome 'C:\Users\roggie\.jdks\temurin-25.0.4.1'
```

默认先执行离线 Maven 回归与格式校验，从 Surefire XML 读取 classpath，再独立编译[原基线驱动](SystematicRoutingAudit.java)、[R2 扩展驱动](ExtendedRoutingAudit.java)、[R3 边界驱动](BoundaryRoutingAudit.java)。只有构建产物已与当前源码匹配时才加 -SkipBuild。重跑仅写 samples/mds-assistant/target/codex-systematic-routing-r3-20261205，不覆盖本归档。修复后应结合新增相邻结构等价类复审，不能仅靠固定题集全绿关闭根因。

## 静态质量与保留门槛

[crapper --no-coverage](crapper.log)最高 CC=16（既有 resolveRecipe），executeTool=10，MdsTurnContext 最高 7，resolveIdent=9，CRAP/coverage=N/A；[dryer --threshold 0.8](dryer.log)仅既有 resolvePlain/resolveVersioned 1.00 候选；[mutator --scan](mutator.log)扫描 18 个生产文件、735 个变异点，未执行变异体。[CodeGraph](codegraph.log)在 MCP Transport closed 后回退 CLI，缺失新类与过期符号以定向当前源码核对，未重建索引。未声称 CRAP<10、覆盖率或变异达标。

B-R9/B-R10/C-1 维持原明确验证范围关闭；B-V1 真实模型同轮 AUTO/LEXICAL 与 FULL 对照及扩展黄金集仍未关闭。固定错误提案仅用于检验代码兜底，正确提案误拒属于代码可用性问题，没有证据将本轮失败归为小模型能力问题。生产 MCP 身份/部署/版本/SLA/签收门槛保持未关闭；MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。有限矩阵不承诺穷尽自然语言。

[操作与交付检查](action-log.json)记录执行与原因；本轮只更新两份架构文档及本归档，未提交/推送已有工作区改动。
