# Gemini 结构化提案边界复核修复（2026-12-05）

本轮针对架构复核新增的 SP-P1-1～SP-P2-3 修复，不恢复自然语言解析或旧协议兼容。Gemini 的原始复核保留在 [复核文档](../../capability-routing-architecture-review-2026-12-03.md)，本轮结论是本地实现与验证通过，待独立复核。

## 修复与边界

- 原始模型 JSON 在托管 AgentClient 调用内由 MdsProposalProtocol 校验。生产和 Python 评分器共用 mds-proposal-schema.json；顶层六字段必须存在，arguments 仅字符串且非 null，page 仅 offset/limit 严格整数；重复键、未知字段、类型转换和尾随内容均拒绝。
- equipment.list 的注册、无界 HTTP 适配和结果类型删除。模型目录及能力发现共 20 项；最新版流程、首页和失败提示只引导定向查询。全局执行继续关闭。
- BusinessQueryCatalog 在参数 Schema/未知字段检查和 strip 后调用装配时领域约束；Planner 与 MCP 共用顺序。随后才授权并签发凭据。领域异常保持独立，由协议入口各自映射。
- 流程 ID 为 null/空/空白时在 HTTP 前失败，无无过滤回退。权限拒绝审计与指标保留 BUSINESS_QUERY 及实际能力 ID；不会记录问题原文或凭据。
- 删除 renderEmpty、不可达 answer 分支、重复 rejectUnknown 及失效元数据。模板导出改为显式运行 MdsPlannerFixtureExportTest，普通单元测试不会写评测模板。

## 验证

- 先红：red.log 60 项记录 / 11 项失败，复现原始 JSON 宽松转换、空流程目标与权限拒绝审计。domain-red.log 记录共享领域约束曾误抛 Planner 异常；随后去除协议耦合。
- 九模块完整 Maven 与格式检查通过：462 项记录 / 453 通过 / 9 跳过 / 0 失败 / 0 错误。9 跳过包括原有 8 项环境条件及默认关闭的模板导出。随后流程查询去重另跑 MdsQueriesTest 26/26 与格式检查通过，见 query-dedup.log。
- 前端 node --test 7/7；Python unittest 2/2（包含共用的 21 项协议反例及 32 项评分正例/故意错值）。evaluate.py --validate-only 校验 32 条样本，不是模型评测。
- 显式模板导出 1/1，通过占位符、目录与旧提示清理核验；默认输出 samples/mds-assistant/target/mds-proposal-eval/planner-fixture.json。
- crapper --no-coverage 对七个相关生产类最高 CC=9；无覆盖率，CRAP=N/A。dryer --threshold 0.8 的本次重复已消除；仅余原有两个不同 launch 路由处理器的结构相似候选，不改变其独立路由语义。
- mutator 扫描严格协议类 19 个位置，仅实际执行类型与必填字段检查的 2 个变异，2 killed / 0 survivors，不能声称全仓 mutation score。
- 本次修改文件运行全局 encoding_guard、严格 UTF-8 检查及 git diff --check；详见 encoding-guard.log 和 source-verification.json。

## 未关闭项

真实模型语义评测尚未运行，不能报告自然语言理解正确率。生产 MDS/MaxKey 数据权限、MCP 部署门槛仍需独立验收；本轮本地测试不替代这些验收。上游未具备可验证的服务端分页契约前，不开放全局能力。

未提交或推送混合工作区；保留现有分支、无关修改、其他在用工作树。运行产物仅写本项目 target 与本验证目录，不访问受保护历史数据仓。

操作与原因见 [action-log.json](action-log.json)，运行结果见 [test-summary.json](test-summary.json)。
