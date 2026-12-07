# 能力路由系统复核 R2（2026-12-04）

基于 Gemini 系统审核修复后的工作区进行独立复核。设计 v9 不升版，当前**整体未通过**：B-R7/B-R8 仍有同根因缺口，B-R9/B-R10/C-1 在本文明确的验证范围关闭。对应[设计 §8.2](../../capability-routing-architecture-design-2026-12-03.md#codex-stage-b-current-20261204)与[本轮审核](../../capability-routing-architecture-review-2026-12-03.md#codex-systematic-routing-r2-review-20261204)。

## 结果与证据口径

- [上轮基线重放](summary.json)：2,098/2,098 通过，10 组全部 exit 0。此处 baseline-*.json 是当前代码的重新执行结果；[上轮原始失败归档](../capability-routing-systematic-review-2026-12-04/README.md) 保留不改。
- 本轮扩展 3,366 条：2,426 通过、940 失败。合计 **5,464 条：4,524 通过、940 失败**，20 组矩阵；940 条按根因归并为 B-R7 的 876 条和 B-R8 的 64 条，并非 940 个独立缺陷，也不是模型准确率。七个扩展矩阵 exit 1，另三个扩展矩阵 exit 0；没有未处理 ERROR 用例。见 [summary.json](summary.json)、[逐组退出结果](audit-runs.txt)。
- [Maven](maven.log)：9 模块 BUILD SUCCESS，469 项运行、461 通过、8 跳过，0 失败/错误；MdsPlannerRoutingTest 17/17。
- 真实模型、真实 MDS HTTP、真实 broker 调用均为 0。业务提案固定；大多数 handler 为 mock。scopeHttpForms 使用真实 MdsQueries、过滤与结果投影及 MockRestServiceServer。domainConfig 用真实版本配置、真实边界校验及 stub 的 objectRelated；historyCatalog 使用当前 21 项业务元数据，测定选择器契约，不是模型/实机召回率。
- [起始源码快照](source-snapshot.json) 含 18 个生产文件与 2 个现役测试文件；交付前逐一校验未变。HEAD 7f83c43 加既有工作区改动才是本轮被审对象，HEAD 本身不代表被审代码。未改生产实现、现役测试或配置。

## 本轮扩展矩阵

| 矩阵 | 断言 | 通过 | 失败 | 范围 |
| --- | ---: | ---: | ---: | --- |
| [grammar](grammar.json) | 720 | 630 | 90 | 10 类 × 12 种表达 × 正确/错误类型/历史 × 两模式 |
| [coordinated](coordinated.json) | 960 | 660 | 300 | 10 类 × 12 个连接符 × 前置/后置类型 × 当前/历史 × 两模式 |
| [modifiers](modifiers.json) | 960 | 480 | 480 | 10 类 × 8 个格式/数量修饰 × 3 分隔符 × 当前/历史 × 两模式 |
| [scopeForms](scopeForms.json) | 56 | 28 | 28 | 裸 ID、括号、连接词与标准句式的过滤/列表/正确参数对照 |
| [literalIds](literalIds.json) | 40 | 34 | 6 | 10 个合法设备字面 ID × 当前/历史 × 两模式 |
| [domainConfig](domainConfig.json) | 280 | 280 | 0 | 10 个 related 类型 × 7 个标识 × 两种 Recipe 版本配置 × 两模式 |
| [historyRanking](historyRanking.json) | 126 | 126 | 0 | 3 阈值 × 7 个当前句长度 × K=1/2/6 × 历史开关（合成目录） |
| [globalControls](globalControls.json) | 20 | 4 | 16 | 5 个全局列表语句 × 有无历史 × 两模式 |
| [scopeHttpForms](scopeHttpForms.json) | 36 | 16 | 20 | 6 个定向流程问法 × 缺省/空/正确参数 × 两模式；真实查询实现+模拟 HTTP |
| [historyCatalog](historyCatalog.json) | 168 | 168 | 0 | 7 个当前词组 × 6 个历史词组 × K=1/6 × 历史开关（当前 21 项 MDS 目录） |

原十组基线分别位于 baseline-types/forms/cardinality/scope/syntax/domainValidation/framework/scopeHttp/capabilityBoundary/stateMatrix.json；每组数量及退出码列于 summary.json。JSON 记录适用的原话、固定提案、上下文、期望、实际执行和调用次数；不能把被 mock 的查询调用全部解释成真实 HTTP 可达。object.related 的 domainIdentValid 是 recipeVersionControl=false 下的语法补充标记；配置矩阵另外显式记录版本开关，不能混用。

## 复验

在仓库根目录运行（JDK 25、本机 Maven 缓存）：

```powershell
& .\docs\validation\capability-routing-systematic-review-r2-2026-12-04\run-audit.ps1 -JavaHome 'C:\Users\roggie\.jdks\temurin-25.0.4.1'
```

默认先执行离线 Maven 回归与格式校验，之后从 Surefire XML 读取 classpath，并独立编译 [基线驱动](SystematicRoutingAudit.java) 与 [扩展驱动](ExtendedRoutingAudit.java)。已有匹配当前源码的构建产物可加 -SkipBuild。重跑只写 samples/mds-assistant/target/codex-systematic-routing-r2-replay-20261204，不覆盖归档。存在失败断言则 exit 1；此码代表审核发现问题，不能当成 Java 编译/运行异常。合法的定向过滤可以选择可信补全或取凭据前澄清；scopeHttpForms 和 scopeForms 的范围断言同时接受这两种处理，正确参数正例必须返回目标对象。

## 静态工具和限制

本轮分析范围为 18 个生产文件：[crapper --no-coverage](crapper.log) 最大 CC=16（resolveRecipe），executeTool=10，CRAP/coverage=N/A；[dryer --threshold 0.8](dryer.log) 给出 resolvePlain/resolveVersioned 相似度 1.00 候选，语义不同，不据此机械合并；[mutator --scan](mutator-scan.log) 仅扫描，不执行变异体。crapper/dryer 的指标写入独立 target；mutator 以仓库为 --root 避免跳过范围外文件，--scan 不写指标。[CodeGraph 查询记录](codegraph.log) 与实际源码核对，MCP Transport closed 后使用 CLI，缺失符号回退定向源码，未重建索引。

本轮不宣称 CRAP<10、覆盖率达标或变异达标；有限矩阵不能证明穷尽自然语言。B-V1 真实模型同轮 FULL/LEXICAL 对照、生产 MCP 身份/部署门槛等均未补齐。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。

[操作与交付检查](action-log.json) 记录每个阶段及原因。未提交或推送既有工作区改动。
