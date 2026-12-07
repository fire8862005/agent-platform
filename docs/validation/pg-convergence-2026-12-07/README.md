# PostgreSQL 单库迁移验收（2026-12-07）

Agent Platform 自身持久化已切换到公共 PostgreSQL 的 `quick_ai_local`，按 12 个 schema 管理。公共 Compose 仍在用户指定的公共仓库维护；现存 MDS 业务服务和 MaxKey 内部数据库、架构未改。连接、职责与操作入口见[数据库管理](../../../site/content/docs/reference/database.md)。

## 数据迁移

切换前停写并读取五份 H2 快照及原 PG 知识库，迁移 13 张表、985 行。按主键排序的全表内容摘要、行数全部一致；重复执行不覆盖，冲突会整体回滚。

| 数据 | 表数 | 迁移行数 |
| --- | ---: | ---: |
| MDS 会话与成功轮次 | 2 | 18 |
| MDS 查询审计 | 1 | 22 |
| Web 任务、run 与事件 | 3 | 5 |
| Web 航空模拟器 | 2 | 0 |
| 客服会话与轮次 | 2 | 12 |
| 知识版本、active 与向量 | 3 | 928 |
| 合计 | 13 | 985 |

[首次迁移](migration-apply.log)、[幂等复迁](migration-repeat.log)、[切换前只读核对](migration-verify.log)分别留证。合成夹具覆盖中文、emoji、空值、微秒时间和源目标列序差异，见[夹具结果](migration-fixture-result.json)；冲突后已有数据未覆盖、新行回滚，见[回滚结果](migration-rollback.json)。清理前已核对五份原始 H2 文件的 SHA-256 未改变，见[源文件复核](source-preservation-final.json)。

验收期间 PG 已接受新问答和演示写入，因此当前行数不再等于切换前 985 行；不能用旧快照再次执行整表相等迁移。随后只读逐行复核原始主键对应的内容，允许新 PG 存在新增记录；13 表、985 行的摘要仍与切换前一致，见[删除前复核](legacy-preserved-rows.log)。按用户授权，已删除 5 份原始 H2、5 份副本、2 份关联 trace、4 份退役连接/结构备份，以及旧知识库容器和卷，见[清理记录](legacy-cleanup.json)。其他未纳入迁移验收的历史测试库未删除，已删除旧库不再作为本机回退入口。

## 真实运行验收

- 首次切换：[真实 OIDC 登录、迁移前会话、RAG 引用与历史、匿名拒绝](web-acceptance.json)全部通过。
- [无依据问题](web-refusal.json)返回 KNOWLEDGE_NO_EVIDENCE，不写成功轮次。
- Agent 实际停止再启动后，[新 PG 会话与 RAG](web-after-restart.json)继续通过。
- 停止旧容器 agent-platform-mds-rag-postgres-1 后，[历史与真实 RAG](web-old-store-stopped.json)再次通过，确认没有依赖旧库。之后已按授权删除旧容器和 agent-platform-mds-rag_knowledge-data 卷，公共 PG 继续运行；[删除后的真实登录、历史与 RAG](web-after-legacy-deletion.json)6 项全部通过。
- 模型为 qwen3:1.7b，CPU 4 线程。知识版本仍为 mes-sdd-v2.4-20261207，profile 为 qwen3-embedding:0.6b:1024，共 926 切片；未重新嵌入，见[数据库状态](database-state.json)。
- [独立场景](cli-results.json)：基础预订到 SUCCEEDED；start、answer、approve 分三次进程达到 COMPLETED / BOOKED；再次运行 all 保持 6 个事件与原结果；客服 SSE 后重开存储恢复 2 个成功轮次。最后三个入口复验使用独立 JVM，无 Maven 内嵌 Reactor 线程残留警告。

MDS 启动时的配置列表拼接缺陷已按真实失败修复。CLI 入口改为独立 Java 进程，仍从同一私有配置读取连接。账号口令、Cookie、会话标识和 SSE 正文仅保存在本地私有目录，公共报告只保留必要状态、计时、引用数与摘要。

## 回归与交付检查

[完整 reactor 汇总](test-summary.json)：19 模块构建成功，2479 项中 2466 项通过、13 项条件跳过、零失败和错误。显式启用的真实 PG 验证包括 MDS 存储 4 项、预订顺序/并发 2 项、context memory 重开 1 项及通用知识库 1 项；条件跳过不算 PG 通过。汇总来自本轮 full-regression.log，不扫描历史或变异缓存报告。

新增错误分类后的[定向测试](schema-error-tests.log)10 项全部通过，与全量结果有重叠，不相加。[定向变异](mutator.log)仅选择重复 DDL 错误分类分支，执行 10 个、全部检出；整个类有 31 个候选站点，未宣称全部做过变异。

[CRAP](crapper-final.log)本轮 Maven 生产 Java 文件最大约 9.0；[格式](format-validate.log)限定本轮 20 个 Java 文件。[dryer](dryer.log)的 5 个候选属于 Bean 装配入口或两个样例各自的发布/检索薄适配，没有为这些一行转发新增跨样例抽象。独立 MigrateJdbc 工具使用真实 JDBC 夹具验证，不在 Maven 覆盖率或上述 CRAP 范围中。

最终编码、脚本语法、Compose、链接、差异与运行状态见[检查清单](checks.json)；行动及理由见[行动记录](actions.json)。33 个本轮临时测试 schema 已按明确清单清理，见[清理记录](test-cleanup.json)，12 个现役 schema 不受影响。

## 保留边界

本次验收证明单库切换和现有开发场景可用，不代表完整业务问题集的语义正确率、负载容量或完整数据库备份恢复已验收。DOCX 图片/流程图解析、资料治理与其他既有待办继续保留。schema 是数据组织方式，同一应用角色下不是租户安全边界；授权与资料过滤继续由原服务端身份和 ACL 执行。

## 文档与配置收尾（2026-12-07）

本节记录迁移及旧库清理后的知识同步，不改写上面的历史测试结果。

| 核对项 | 权威依据 | 处理 |
| --- | --- | --- |
| 审计连接说明仍指向 H2 与独立凭据 | [MdsQueryAuditConfiguration](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueryAuditConfiguration.java) | 修正快速开始、身份与查询指南；连接和 schema 统一引用[数据库管理](../../../site/content/docs/reference/database.md)。 |
| Web Demo 仍描述文件库，且未说明如何加载公共连接 | [BookingAssistantConfiguration](../../../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/config/BookingAssistantConfiguration.java)、[公共默认值](../../../config/database.properties) | 修正 Demo README 的 PG schema 与绝对配置路径示例；明确仅从根目录启动不会自动导入 database.properties。 |
| 知识配置残留三个未被实现读取的独立连接项 | [MdsKnowledgeConfiguration](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java) | 移除旧 jdbc-url、username、password 项，显式列出 schema；仍共用 spring.datasource 连接。 |
| TODO、历史交接与当前迁移状态混用 | [旧库清理记录](legacy-cleanup.json)、本目录迁移记录 | TODO 改为公共 PG 的现状，原 MySQL 与独立卷结果标明历史；旧交接记录增加现行入口。完整备份恢复未验收的边界保留在数据库管理，不纳入声明排除运维任务的功能 TODO。 |

配置定向回归 `MdsKnowledgeConfigurationTest`：8 项通过，零失败、错误和跳过。中文文档及配置的编码、链接、PowerShell 片段和本轮独立差异检查记录在 `target/neat-freak-pg-2026-12-07/`。本次未操作数据库、容器或正在运行的应用，也不表示重新完成业务质量、容量或发布验收。
