# 工作区提交验收（2026-12-07）

本次按用户指令提交现有工作区，采用 ub-mode 与 cn-repo-guardrails。业务能力仍由 MDS 业务契约声明，框架提供通用扩展机制。前序目录中的测试、模型和真实环境结果均保留各自时间与边界；本记录仅说明最终源码的本次提交验收。

| 本次验证 | 结果 |
| --- | --- |
| 全仓 `mvn -o -B -ntp verify` | 19 个模块成功；2494 项中 2473 通过、21 条件跳过，0 失败、0 错误 |
| `python -m unittest discover -s scripts -p test_verify_scenarios.py` | 26 项通过 |
| `node --test samples/mds-assistant/src/test/js/app.test.js` | 7 项通过 |
| `python scripts/verify-format-guards.py` | 格式错误阻断、main/test 部分暂存、独立 Java 保留和暂存版本构建均通过 |
| `git diff --check` 与全局 encoding_guard | 每组提交前检查暂存区；最终复核结果见编码日志 |
| 待提交文本严格 UTF-8 解码 | 提交前检查 1167 个文件，约 40.9 MiB，0 解码错误，无二进制文件 |

全仓跳过项包含可选 DOCX、MySQL、PostgreSQL、若依真实环境和显式开关的 fixture 导出；不计为通过。完整结果见 [build-summary.json](build-summary.json) 与 [verify-final.log](verify-final.log)。本次未重跑真实模型或数据库迁移，也未把历史联调计入本次测试数。

新增修复限于提交所需：Maven 格式钩子只处理标准 main/test 源码路径，独立 Java 工具和验证快照不被改写；集成夹具包含格式配置与 Git 属性，并在验证未暂存内容保留后检查暂存版本；忽略 Python 字节码缓存。首次全仓 verify 因格式失败，随后仅格式化 93 个变更 Java 源文件并完整重跑通过。

Crapper、Dryer 与 Mutator 的业务代码验证沿用各批次已归档证据。本次补充运行提交验证脚本的 Crapper（CRAP 6）、Dryer（0.8 阈值无候选）；Mutator 不支持 Bash，扫描钩子返回无支持源码，本次不据此宣称变异覆盖，钩子由真实 Git/Maven 红绿验证。

操作与原因详见 [action-log.md](action-log.md)。本地按构建门禁、框架契约、样例与 PG、MDS、场景指南、验证归档依次提交；仓库未配置 remote，无法推送。当前分支为 `codex/upgrade-spring-boot-4-spring-ai-2`；保留既有 `maintenance/boot-3.5` 工作树。

原始日志、补丁及测试 XML/TXT 中保留工具输出的尾部空白，避免改变审计证据；最终差异空白检查仅对这四种归档文件类型作路径排除，源码和说明文档仍严格检查。
