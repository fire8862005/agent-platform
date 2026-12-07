# 架构与推进计划同步（2026-12-05）

本轮响应 Gemini 更新后的复审与推进问题。采用 ub-mode、cn-repo-guardrails、codegraph 和 neat-freak；范围限于当前架构入口、推进清单及独立复审指出的三类 P3 残留。保留已有混合未提交改动和其他在用工作区，未提交、推送或部署。

## 记录索引与链接检查范围

以下记录分属三次动作，历史命令、数字和测试结果保持各自范围：

| 记录阶段 | 操作与检查索引 | 链接检查覆盖范围 |
| --- | --- | --- |
| 前半轮：架构入口同步及 P3 残留清理 | [action-log.json](action-log.json)、[checks.json](checks.json)、[encoding.log](encoding.log) | 仅当轮新增 Markdown 链接，共 23 处；不是全文档检查。43/43 等运行结果只属于该轮 |
| 本轮“后续规划同步细化” | [roadmap-sync-checks.json](roadmap-sync-checks.json)、[roadmap-sync-encoding.log](roadmap-sync-encoding.log)；动作见下方同名小节 | 仅当轮新增 Markdown 链接，共 20 处；不是全文档检查，未运行代码测试 |
| 本次 Gemini 有条件通过意见收口 | [gemini-closeout-actions.json](gemini-closeout-actions.json)、[gemini-closeout-checks.json](gemini-closeout-checks.json)、[gemini-closeout-encoding.log](gemini-closeout-encoding.log)、[gemini-closeout-diff-check.log](gemini-closeout-diff-check.log) | 对能力盘点、Stage 0 实机清单、能力指南、TODO 四份文档及本索引的全文本地链接/锚点检查；只读解析链接目标，不递归审计目标文档的出链 |

## 权威来源与结论范围

[Gemini 独立复审](../../capability-routing-architecture-review-2026-12-03.md#gemini-structured-proposal-recheck-20261205) 已关闭 SP-P1-1～SP-P2-3；其中 462 条 Maven 记录、453 通过、9 跳过属于 Gemini 的独立复验。本轮不将其重复计作自己的新增测试。

模块划分保持现状，职责、结构化协议、范围与验收方式已有实质变化。MDS 六字段提案属于应用层；框架提供托管转换、受控目录与参数/领域约束机制。LLM 负责语义，代码验证确定性约束；原文引用位置存在不证明否定或转折被正确理解。

## 过期点与处理

| 位置 | 过期点 | 处理 |
| --- | --- | --- |
| 平台 architecture / api-quickstart | 旧 96 输出 Token 预算，结构化转换和路由分类边界不够明确 | 改为当前 384；说明严格转换器、模型分类与服务端授权，增加 MDS 数据流 |
| 当前 MDS 结构化设计 | 缺少新旧架构基线与后续入口 | 增加职责/协议/范围/验收对照，保留通用框架与应用协议边界 |
| TODO | 模型/全局事项混在会话持久化，下一阶段仍沿旧安排 | 独立跟踪模型语义和真实身份/数据权限两条验收线；能力扩展、全局与目录优化各有进入条件 |
| 旧扩展设计与 MDS 盘点 | 旧 21 项目录与词法职责仍称当前 | 明确 2026-12-02～03 历史快照；指向当前 20 项设计，保留旧统计及模型结果 |
| Review / README | 待独立复核历史描述与现状入口混淆 | 保留 Gemini 原文，标明复审前记录并补充当前入口 |
| app.js / MdsAssistant / MdsCapabilityCatalog | 已撤销 equipment.list 展示字典、Prompt 残句、固定流程 P1 hint | 删除残留，不新增语义匹配或兼容逻辑 |

状态与后续事项只在 [TODO](../../todo.md#结构化提案与查询边界) 跟踪；本文件记录本次动作及验证。

## 本轮实际验证

- JDK 25 离线 Maven 9 模块 reactor 成功，定向运行 MdsPlannerContextTest、MdsPlannerRoutingTest、MdsBusinessQueryTest、MdsProposalBoundaryTest、MdsPlannerFixtureExportTest：**43/43 通过、0 跳过**，格式校验通过。显式开启 fixture 导出，包含清理后的真实生产 Prompt/完整目录；没有调用真实模型。
- 前端 node --test：**7/7**；Python test_protocol：**2/2**；evaluate.py --validate-only：**32/32 样本格式通过，model_evaluated=false**。
- crapper --no-coverage 对两个修改的 Java 类最高 CC=7，覆盖率与 CRAP=N/A；dryer --threshold 0.8 未检出重复候选。
- mutator 仅扫描这两个类的可变异位置。改动是自然语言说明与 hint 删除，未执行新变异；不能把既有测试或扫描包装成 Prompt 理解质量的证明。
- 本轮新增文档链接、相对路径及锚点检查，UTF-8 全局 encoding_guard 与 git diff --check 的结果见 checks.json、encoding.log 和 diff-check.log。

未运行新协议真实模型语义评测，未做生产 MDS/MaxKey 数据 ACL 或 Stage 0 MCP 部署验收；全局执行继续关闭。完整命令、动作与理由见 [action-log.json](action-log.json)，原始定向验证日志与本文件同目录。

## 后续规划同步细化（2026-12-05）

用户进一步要求按新架构同步原规划。本次只修改推进文档，不改变生产代码或执行部署。

1. 读取现行 TODO、能力指南、原 MDS 盘点阶段与 Stage 0 清单，定向核对相关历史上下文；发现指南仍把已实现扩展称作待评审，盘点仍建议 lexical/HYBRID，清单仍引用已替换的 v9 第 8 节。
2. 将 TODO 的建议段改成有依赖与完成证据的推进表：现行基线 → 并行模型语义/真实身份权限及会话验收 → Web 定向路径发布验收 → 业务驱动扩能力。增加 MCP 专题任务，总体状态仍只在 TODO 跟踪。
3. 将 MCP 作为独立部署分支，保留两项工具与既有生产签收门槛；明确工具参数协议不包装为六字段，Web 的账号配置不等同 MCP broker。重验受共享执行边界变化影响的工具与当前协议 L-14，不用旧协议结果关闭新项。
4. 替换盘点文档的旧 Stage 0～4 路线和词法升级建议，更新能力指南入口。保留外部交易统计和原实机历史，未把旧记录改成新协议验收。
5. 检查本次新增链接与锚点、改动范围、历史段保留、UTF-8 编码和 diff；具体结果见 [roadmap-sync-checks.json](roadmap-sync-checks.json)，编码命令输出见 [roadmap-sync-encoding.log](roadmap-sync-encoding.log)。本次为文档变更，无新增代码测试、crapper/dryer/mutator 或真实模型运行；上文 43/43 等测试结果属于前一轮，不能重复计入本次。

<a id="gemini-roadmap-closeout-20261205"></a>
## Gemini 有条件通过意见收口（2026-12-05）

审核依据为本聊天提供的独立复核结论与 2 项 P1 / 3 项 P2。逐条核实后均采纳；本次仅修订规划文档和验证索引，状态为“已修订并自查，待 Gemini 确认”，不代替独立复核放行。

| 编号 | 修订与自查范围 |
| --- | --- |
| P1-1 | 能力盘点第 6 节改为引用现行结构化设计及 TODO，删除旧候选/裁剪指标；第 4.2/4.3 节显式区分 2026-12-03 快照与已落地现状 |
| P1-2 | L-14 与 TODO 明确 A/B/C 的 Web 双能力准入前提、MCP 不读取 Web 配置及预期差异；跨入口 ACL/投影与 32+ 项模型语义评测各自留报告。L-03 增加领域格式非法零凭据/零下游调用用例并保留待复验，L-02 区分已注册未暴露与已移除/未注册 |
| P2-1 | 能力指南补 Schema/未知字段/strip → 装配领域格式 → 授权与延迟凭据顺序；改用现行显式复审锚点，补协议类与三项核心边界测试入口 |
| P2-2 | 硬性安全/协议底线与待业务约定的语义/澄清门槛分开报告；部署保留/备份检查移到第 3 步；两条旧协议联调移为历史注记 |
| P2-3 | 本索引和历史检查 JSON 标明前半轮/细化轮次及增量覆盖范围；本次对四份指定文档及本索引做全文本地链接/锚点检查 |

本次不修改生产代码、测试，也不执行模型评测、业务联调、部署、提交或推送；未重计前轮测试。新增的领域格式与 L-14 条件是后续验收用例，不能因文案修正而标为已运行。样本写操作/注入零误放行是评测底线，不是代码语义判定或对所有自然语言的证明。完整动作、命令和实际检查结果见上表本次索引。

<a id="2a-2b-closeout-20261206"></a>
## 2A/2B 复核收口（2026-12-06）

本节补记模型语义门槛、当前配置下的真实身份/数据 ACL 结果及 Web 发布前剩余事项；不改生产代码/测试，不部署，也不重跑会改变真实会话状态的身份探针。

### 2A：参考门槛与实测

- 将当前冻结 32 项集的逐项通过率参考线定为 80%；Ollama `qwen3:8b` 实测 28/32（87.5%），六字段结构与既有 Schema 校验 32/32。完整结果见[评测记录](../mds-proposal-eval-2026-12-05/README.md#qwen3-8b-expanded-eval-20261206)。
- 四项语义失败保留在报告中。`business-deploy` 是请求被预期为 `UNSUPPORTED`、模型却选择只读 `flow.deployment` 的误解；这不是成功的语义理解，但当前目录无写操作 handler，故不能执行部署写入。
- 上述参考线只对本轮冻结集有效；不比较不同数据指纹分数、不追求自然语言 100%、不添加关键词或句式兜底。

### 2B：按当前身份与 MDS ACL 解释

- 本机隔离 Web 构建、真实 MaxKey/OIDC、MDS/Oracle 探针覆盖 A/B/C。A 的授权设备/流程读取成功；B 未获 Web `mds.query-capabilities` 时在凭据前拒绝；B 获得 Web 能力后，设备/流程仍被当前 MDS 数据 ACL 拒绝且没有写入会话历史。C 的设备/流程查询也被当前 MDS ACL 拒绝。Web 能力授权与 MDS 数据授权是两层，当前结果不构成给 B 扩权的理由。
- 探针记录 40 个检查中的 38 个通过。`b-granted-flow-acl` 的旧断言把成功当预期；依据当前 MDS ACL，应期望 `BUSINESS_PERMISSION_DENIED`。`clear-all-a-isolated` 的固定人数断言也不成立：B 访问 A 会话后会出现 B 所有者范围内的空会话，不能硬编码 B 恰为 1 个。原报告保留失败状态，不篡改为全通过；隔离、跨身份历史/删除、A 清理后历史不可访问及重启后 A/B/C 空列表均有独立通过项。
- 若业务今后要求 B 读取这些数据，应先由数据负责人调整 MDS ACL，再重验；在此之前按拒绝处理。原始本地证据位于 `samples/mds-assistant/target/strong-model-identity-20261205/identity-results.json`。

### 当前开发推进（2026-12-06 更新）

用户明确当前只做框架与业务功能开发，原第 3 步的发布、部署、备份和生产签收安排已从现行计划删除。本轮已修正 2B 探针并用独立测试库完成 39/39 实机复验，后续按真实需求补业务能力；不增加自然语言词法兜底。原始 38/40 报告与上文复核结论保留，新动作与结果见[开发验证记录](../mds-development-2026-12-06/README.md)。

### 本轮验证记录

- JDK 17 默认环境首先被项目 Enforcer 拒绝（要求 JDK 25+）；切换本地 Temurin 25.0.4.1 后，执行 `mvn -o -pl samples/mds-assistant -am -Dtest=MdsProposalBoundaryTest,MdsQueryAuthorizationTest,MdsPlannerContextTest -Dsurefire.failIfNoSpecifiedTests=false test`，33/33 通过。
- `qwen3:8b` 报告来自已有运行产物，本轮只核验并归档，没有重新调用模型；身份探针只读复核已有报告，没有重跑破坏性会话操作。没有部署、提交或推送。
