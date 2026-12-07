# 九类框架场景接入与成组验证（2026-12-07）

依据 [TODO](../../todo.md#框架按场景复杂度推进) 优先核对场景支持。本轮以 ub-mode 完成接入核对、成组验证入口和失败判定；已有样例可直接复用，未引入新的框架 API、业务 ID 特判或统一 DSL。

## 实现与使用

- [场景总目录](../../../site/content/docs/reference/scenario-matrix.md#全场景离线验收)统一说明最小选择、依赖、业务职责、成功/拒绝/恢复行为和不支持范围；九篇指南链接同一验收入口。
- [场景清单](../../../scripts/scenarios.json)列出现有测试源码路径；[运行器](../../../scripts/verify-scenarios.py)从路径派生模块和 FQN，九类场景合并为一次 Maven reactor，共享套件去重。
- 每次运行有独立日志、JUnit 报告快照和结果；漏跑、旧报告、零测试、跳过、失败、错误和进程非零均拒绝通过。入口加单写者锁；不要与其他 Maven 构建并行。

~~~powershell
. .\scripts\use-jdk25.ps1
python scripts/verify-scenarios.py
# 可只选场景，仍合并运行
python scripts/verify-scenarios.py 07 09
~~~

默认使用本地 Maven 缓存；首次依赖未齐时可加 `--online`。Python 3 / Node.js 仅为仓库验收工具，不增加业务运行时依赖。

## 实际结果

最终执行 73 个 Java 套件和 2 个前端测试文件，去重共 **695 项通过，0 失败、0 错误、0 跳过**，Maven reactor 耗时 3 分 7 秒。各场景计数允许复用同一套件，不能直接相加；去重总数见 [scenario-result.json](scenario-result.json)，Java 日志见 [scenario-maven.log](scenario-maven.log)，控制台汇总见 [scenario-run-final.log](scenario-run-final.log)。报告快照保存在原始结果中的独立 target run 目录；[套件摘要](scenario-suite-summary.json)另存用例名称和报告 SHA256。

| 场景 | 包含用例数（共享套件重复展示） | 结果 |
| --- | ---: | --- |
| 01 单轮、结构化与多模态 | 57 | passed |
| 02 HTTP 与 SSE 交付 | 67 | passed |
| 03 本地与 HTTP 工具 | 28 | passed |
| 04 多轮记忆与持久历史 | 24 | passed |
| 05 RAG 知识问答 | 63 | passed |
| 06 实时只读与固定组合查询 | 251 | passed |
| 07 任务、审批与恢复 | 65 | passed |
| 08 委派与有界并行 | 53 | passed |
| 09 MCP 客户端与业务适配 | 104 | passed |

覆盖单轮/结构化/图片，HTTP/SSE，本地/HTTP 工具，多轮历史，RAG，只读/固定组合，任务/审批/恢复，委派/有界并行，MCP 客户端/独立适配；包含结构化转换失败、授权前拒绝、下游失败脱敏、取消不提交历史、CAS 冲突、不确定回执恢复、父子预算与凭据隔离。

全仓基线另有 **19 个模块构建成功，2440 项中 2427 通过、13 条件跳过、0 失败/错误**，见 [full-reactor-baseline.log](full-reactor-baseline.log)。跳过项包含 PG / MySQL / 若依真实环境、外部 DOCX 以及显式开关的 Planner fixture 导出；没有将它们算入本轮 695 项通过，也没有通过合成结果关闭真实环境任务。

## 命令缺陷与 TDD

- 原指南命令在 core 依赖模块报 `No tests matching pattern`，目标测试未启动，见 [红灯](documented-command-red.log)。添加 `-Dsurefire.failIfNoSpecifiedTests=false` 后实际执行目标并通过，见 [绿灯](documented-command-green.log)；共修复 [11 条命令](documented-command-fixes.json)。运行器仍逐套件检查报告，不能仅靠该参数或 Maven exit 0 宣称完成。
- [26 项运行器测试](../../../scripts/test_verify_scenarios.py)通过，见 [runner-final.log](runner-final.log)。覆盖单次合并构建、共享套件计数、漏报告/旧报告/零测试/跳过、失败进程、Node 失败、路径和清单、报告保全、并发锁、CLI、中文可读结果，以及同模块多套件/同目录多前端。
- 首次 TDD [红灯](runner-tdd-red.log) / [绿灯](runner-tdd-green.log)，报告保全强化 [红灯](runner-hardening-red.log) / [绿灯](runner-hardening-green.log)均保留。NTFS 时间精度导致的夹具问题通过显式设置写入时间修正，未放宽生产报告新鲜度判定。

## ub-mode 质量与操作记录

- Crapper：17 个函数全部低于 10，最高 8，方法覆盖率 100%，文件覆盖率 99%（单独 `__main__` 入口由真实 CLI 执行验证），见 [crapper.log](crapper.log)、[coverage.lcov](coverage.lcov)。
- Dryer 0.8：无重复候选，见 [dryer.log](dryer.log)。
- Mutator：最终 **86 / 86 检出、0 幸存、0 未覆盖**。第二轮实际运行 86 个位点，每次启动 26 项行为测试，84 检出、2 幸存；补同目录多个前端的真实场景后只重跑 2 个幸存位点并检出，未更改生产脚本，见 [第二轮](mutator-round2.log)、[最终](mutator.log)、[审计摘要](mutation-audit-summary.json)。第一轮的 75/86 与最早 worker 找不到入口的无效结果均保留并区分，未用导入/路径错误混计通过。
- coverage 只安装到 target 独立目录；simple index 两次截断后依据单版本元数据及 SHA256 直接安装，见 [依赖记录](quality-dependency.json)。没有改全局 Python 环境。
- [操作与原因日志](action-log.json)、[本阶段独立补丁](source-change.patch)、[变更摘要](changes.json)、[反向补丁检查](patch-check.log)、[链接检查](links.json)、[编码检查](encoding.log)记录本阶段边界。补丁以第二阶段开始时的 11 个文档快照为基线，另包含 3 个新脚本/清单文件；保留已有未提交修改，未将前一批改动混入本补丁，未提交/推送。

## 仍未完成的事项

当前场景支持是对已有公共 API、样例及上述失败行为的确定性验证。真实 MDS 成功数据、真实 MCP 目标环境、业务资料许可和 RAG 质量、MDS 写操作契约、价格/预算/异常规则仍在 TODO 跟踪。provider 故障切换、跨进程持久编排/自动续跑、跨 Store 原子事务及按需钩子属于明确边界，尚无证据需要本轮新增机制；本轮没有声称这些行为已支持。

前一阶段的三类基础代码详情整批接入及 41 项统一查询契约见[独立记录](../mds-code-details-batch-2026-12-07/README.md)，不与本阶段补丁或测试计数混合。
