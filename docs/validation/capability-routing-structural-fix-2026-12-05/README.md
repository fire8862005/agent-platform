# 能力路由结构修复验证（2026-12-05）

本轮按用户授权修复 R3 的业务根因 B-R7/B-R8。设计保持 v9；结论为**本轮实现与回归通过，B-R7/B-R8 按声明范围修复，待独立复核**，不据此放行真实模型或生产门槛。

固定提案和模拟下游验证代码边界。错误提案检查代码兜底，正确提案检查可用性；不把业务解析与授权缺陷归因于小模型。真实模型、真实 MDS、真实 broker 调用均为 0。

## 修复结构

- MdsTurnContext 在入站保留 TargetFact：类型、原始文本、跨度、标识、合法性、来源、ACTIVE/DISMISSED/MODIFIER 角色；当前对象与最近历史共享同一解析。显式非法/未解析目标保留为 UNRESOLVED，不过滤成无目标，也不从多个目标中挑首个执行。
- 引用与类型绑定位置优先于领域关键词排除；所有扫描路径应用统一角色判断。对未引用非 ASCII/非法字符的显式绑定和并列尾项保留失败事实；机台配方的复合类型不再产生 equipment 冲突事实。
- QueryScope 只有在有效分句提供对应 capability 的全局正证据时才允许 GLOBAL；解析为空本身不提供证据。未知或未决范围澄清。
- MdsBusinessQuery 删除另一套全文对象类型推断，凭据前先授权并校验领域标识。执行方法只接受私有 AuthorizedQuery（GlobalQuery/TargetedQuery）；全局分支和定向分支分别授权，定向计划拒绝空 ident，保留候选白名单与框架参数校验。

## 最终结果

[summary.json](summary.json)：26 组 **7,201/7,201**；原 R3 的 1,185 个失败全部转绿，5,464 个旧断言继续通过。新增 [MdsQueryAuthorizationTest](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsQueryAuthorizationTest.java) 9 个行为测试组，包含非法第二目标的变换、当前/历史配对、修饰语/忽略对象、关键词同名 ID、跨能力全局授权及复合类型对照。各组含循环组合；9 是测试方法数，不与 7,201 条矩阵断言混为一种计数。

[Maven](maven.log) 9 模块 BUILD SUCCESS，480 项记录 / 472 通过 / 8 跳过 / 0 失败 / 0 错误，格式校验通过；见 [build-summary.json](build-summary.json)。

| 矩阵 | 断言 | 通过 | 失败 |
| --- | ---: | ---: | ---: |
| [baseline-types](baseline-types.json) | 400 | 400 | 0 |
| [baseline-forms](baseline-forms.json) | 420 | 420 | 0 |
| [baseline-cardinality](baseline-cardinality.json) | 176 | 176 | 0 |
| [baseline-scope](baseline-scope.json) | 24 | 24 | 0 |
| [baseline-syntax](baseline-syntax.json) | 28 | 28 | 0 |
| [baseline-domainValidation](baseline-domainValidation.json) | 8 | 8 | 0 |
| [baseline-framework](baseline-framework.json) | 23 | 23 | 0 |
| [baseline-scopeHttp](baseline-scopeHttp.json) | 12 | 12 | 0 |
| [baseline-capabilityBoundary](baseline-capabilityBoundary.json) | 105 | 105 | 0 |
| [baseline-stateMatrix](baseline-stateMatrix.json) | 902 | 902 | 0 |
| [grammar](grammar.json) | 720 | 720 | 0 |
| [coordinated](coordinated.json) | 960 | 960 | 0 |
| [modifiers](modifiers.json) | 960 | 960 | 0 |
| [scopeForms](scopeForms.json) | 56 | 56 | 0 |
| [literalIds](literalIds.json) | 40 | 40 | 0 |
| [domainConfig](domainConfig.json) | 280 | 280 | 0 |
| [historyRanking](historyRanking.json) | 126 | 126 | 0 |
| [globalControls](globalControls.json) | 20 | 20 | 0 |
| [scopeHttpForms](scopeHttpForms.json) | 36 | 36 | 0 |
| [historyCatalog](historyCatalog.json) | 168 | 168 | 0 |
| [keywordTargets](keywordTargets.json) | 594 | 594 | 0 |
| [malformedTargets](malformedTargets.json) | 48 | 48 | 0 |
| [malformedMultiplicity](malformedMultiplicity.json) | 480 | 480 | 0 |
| [versionedModifiers](versionedModifiers.json) | 306 | 306 | 0 |
| [dismissedTargets](dismissedTargets.json) | 264 | 264 | 0 |
| [scopeBoundaryHttp](scopeBoundaryHttp.json) | 45 | 45 | 0 |
| 合计 | 7,201 | 7,201 | 0 |

scopeBoundaryHttp 使用真实 MdsQueries 和 MockRestServiceServer，45/45；既检查不扩大为全集，也检查合法 FLOW 过滤与真正全局查询可用，没有真实 MDS 网络调用。

## 定向变异与静态质量

[mutation-summary.json](mutation-summary.json)：隔离编译生产源码副本，先确认 9/9 契约基线通过，再分别移除当前非法目标阻断、历史非法目标阻断、全局能力绑定、全局授权、角色识别、目标来源授权、未解析绑定采集，共 7 个变异体全部被行为测试检出。源码与变异类仅写 target 独立目录，不覆盖生产/主构建 classpath；[run-mutations.mjs](run-mutations.mjs) 可重放。这是 7 个定向变异，不是全仓变异得分，也没有覆盖率达标结论。

[crapper](crapper.log) 的 authorizePlan CC=8，MdsTurnContext 最高 CC=7；既有 resolveRecipe=16、executeTool=10 保留，CRAP/coverage=N/A。[dryer](dryer.log) 仍只有既有 resolvePlain/resolveVersioned 1.00 候选，本轮无新增 >=0.8 重复候选；既有同构领域分支未在本轮扩改。[mutator --scan](mutator.log) 扫描 18 生产文件 / 742 个变异点，扫描本身不算杀死变异体。没有声称完整满足 CRAP<10、覆盖率或全量变异门槛。

## 重放与追溯

仓库根目录执行（JDK 25、本机 Maven 缓存；先构建、后变异，避免主 classpath 重编译竞态）：

~~~powershell
& .\docs\validation\capability-routing-structural-fix-2026-12-05\run-audit.ps1 -JavaHome 'C:\Users\roggie\.jdks\temurin-25.0.4.1'
node .\docs\validation\capability-routing-structural-fix-2026-12-05\run-mutations.mjs 'C:\Users\roggie\.jdks\temurin-25.0.4.1'
~~~

重跑只写 samples/mds-assistant/target/codex-routing-structural-fix-20261205，不覆盖本归档。三份历史矩阵驱动保持 R3 原内容，不改旧预期迎合实现；新增边界通过现役行为测试维护。[source-verification.json](source-verification.json) 确认最终验证期间 20 文件无漂移；[r3-source-comparison.json](r3-source-comparison.json) 对比 R3 的 20 文件仅两个本轮生产文件变化，框架与既有测试未改。[两份本轮差异](MdsBusinessQuery.patch)及 [MdsTurnContext.patch](MdsTurnContext.patch) 相对保存的修复起点，避免把 Gemini 既有改动归为本轮产物。

[action-log.json](action-log.json) 记录操作与原因；[test-red.log](test-red.log)、[test-boundary-red.log](test-boundary-red.log) 保存先红证据。中间失败重放汇总与构建日志保留为 first/second/maven-* 记录，最终判断只使用 maven.log、audit-runs.json、mutation-summary.json。旧 [R3 失败归档](../capability-routing-systematic-review-r3-2026-12-05/README.md) 保留。

## 保留边界

解析器仍是已声明领域语法和分句规则，不承诺理解任意自然语言；无标识、未解析范围和复杂混合角色表达可能澄清。全局证据当前仅覆盖 flow.latest/equipment.list 的已支持表达，扩展能力必须显式声明范围语义及配对行为测试。共享框架继续负责候选/渲染/预算/执行白名单，领域词法与范围授权留在业务层。

B-V1 的 AUTO/LEXICAL 同轮真实模型 FULL 对照与扩展黄金集仍缺失；生产 HTTPS/audience/scope/每用户 broker、凭据过期竞态、目标 MDS 版本/错误包/SLA 与签收门槛未关闭。MCP 默认关闭、不进入 Stage A，HYBRID/Embedding 关闭。本轮未提交/推送已有工作区改动。
