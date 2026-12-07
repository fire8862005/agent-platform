# 能力路由系统审核证据（2026-12-04）

本目录是审核证据与独立复验驱动，不参与生产装配或现役测试发现。对应 [设计 §8.2](../../capability-routing-architecture-design-2026-12-03.md#codex-stage-b-current-20261204) 与 [本轮审核](../../capability-routing-architecture-review-2026-12-03.md#codex-systematic-routing-review-20261204)。设计保持 v9。

## 结果与口径

- Maven：9 模块构建成功，465 项运行、457 通过、8 跳过，0 失败/错误；见 [maven.log](maven.log)。
- 独立审核：2,098 条断言，1,822 通过、276 未满足预期，见 [summary.json](summary.json)。其中 273 条是四个已确认根因的重复/边界证据；3 条 `schema-*` 为合成公开 API 的约束一致性风险，不能算作当前 MDS 的已确认缺陷。数量不是独立缺陷数，也不是模型准确率。
- 所有真实模型、真实 MDS HTTP 调用均为 0；不触发真实身份会话。大部分业务用例固定 Planner 提案并 mock MdsQueries。scopeHttp 使用真实查询、过滤和投影实现及 MockRestServiceServer，domainValidation 使用真实领域校验且模拟 HTTP 不允许请求。
- [source-snapshot.json](source-snapshot.json) 记录审核开始时 16 个生产文件 SHA-256，交付前逐一复核未变。静态工具额外分析 BusinessQueryPlanExecutor，共 17 文件。此目录对应含既有未提交实现的工作区，HEAD 7f83c43 本身不能代表全部被审代码。

## 复验

在仓库根目录执行（需本机 Maven 缓存与 JDK 25）：

```powershell
& .\docs\validation\capability-routing-systematic-review-2026-12-04\run-audit.ps1 -JavaHome 'C:\Users\roggie\.jdks\temurin-25.0.4.1'
```

脚本默认先跑离线 Maven 回归与格式校验，从 Surefire XML 读取 classpath，再编译 [SystematicRoutingAudit.java](SystematicRoutingAudit.java) 并运行十个矩阵。已有匹配当前源码的构建产物时可用 -SkipBuild。所有重跑产物写入 samples/mds-assistant/target/codex-systematic-routing-replay-20261204，不覆盖本目录归档。存在未满足预期的断言时退出 1，不能把此退出码当构建失败或把错误执行计为通过。修改实现后以重跑的新报告为准。

## 矩阵与证据

| 矩阵 | 断言 | 通过 | 未满足预期 | 范围 |
| --- | ---: | ---: | ---: | --- |
| [types](types.json) | 400 | 364 | 36 | 10 类对象 × 10 个目标类型 × 当前/历史 × AUTO/FULL |
| [forms](forms.json) | 420 | 286 | 134 | 10 类 × 7 种表达 × 正确/错误类型/历史 × 两模式 |
| [cardinality](cardinality.json) | 176 | 105 | 71 | 11 组 ID × 4 种并列 × 当前/历史 × 两模式 |
| [scope](scope.json) | 24 | 13 | 11 | 可选过滤、全局查询、错误能力与必填参数对照 |
| [syntax](syntax.json) | 28 | 24 | 4 | 合法 Recipe 语法、历史继承与裸 ID 对照 |
| [domainValidation](domainValidation.json) | 8 | 0 | 8 | 4 个领域非法标识 × 两模式；检查凭据和 HTTP 次数 |
| [framework](framework.json) | 23 | 19 | 4 | 当前/历史排序、Schema 合成风险、预算及 scope 顺序 |
| [scopeHttp](scopeHttp.json) | 12 | 4 | 8 | 真实 MdsQueries：两对象响应、当前/历史、缺省/空/正确过滤 |
| [capabilityBoundary](capabilityBoundary.json) | 105 | 105 | 0 | 21 项目录能力 × 正确/缺省/非法/额外参数/候选外执行 |
| [stateMatrix](stateMatrix.json) | 902 | 902 | 0 | 896 种状态组合 + 6 条空目录、估算、去重与不可变性边界 |

JSON 保留原话、固定计划、预期行为、实际行为及调用计数（按矩阵适用字段记录）。object.related 额外给出 domainIdentValid：mock handler 被调用不等于真实领域标识合法或真实 HTTP 可达。框架合成目录结果不冒充默认 MDS 目录的实机召回结果。

## 静态检查与限制

[crapper.log](crapper.log) 为 --no-coverage，最大 CC=16（resolveRecipe），覆盖率和 CRAP 为 N/A；[dryer.log](dryer.log) 给出 resolvePlain / resolveVersioned 的 1.00 相似度候选，这两个方法的错误语义不同，未据此强制重构；[mutator-scan.log](mutator-scan.log) 仅枚举变异点，没有执行变异体。不得据此宣称 CRAP<10、无重复、覆盖率达标或变异达标。[CodeGraph 降级记录](codegraph.log) 保留索引查询的边界，实际源码优先。

未覆盖真实模型解码与同轮 FULL/LEXICAL 对照、所有自然语言表达、真实下游权限/数据、生产身份与部署门槛。审核是有限矩阵覆盖，不能证明再无缺陷。每个问题的责任、证据强度和关闭标准见对应审核正文。

[操作及交付记录](action-log.json)。本轮只更新设计/审核文档并归档可复验证据，未改生产源码、现役测试或配置，未提交既有工作区改动。
