# Route 有界操作历史与摘要质量收口（2026-12-06）

本批新增 `route.history`，并为既有 `summarizeRelated` 补齐 9 项行为测试；摘要语义与生产方法实现保持不变。本次继续完成完整离线回归、当前目录 fixture 及最终文档检查。现行目录为 **26 项：15 单项、10 固定组合、1 横向查询**；能力发现为独立入口，不计入业务能力数量。

## 业务契约与未开放范围

- 输入完整 Route `ID.版本号`。复用现有目录、Schema / 领域校验、账号能力授权、延迟凭据与查询预算。
- 只调用 `/api/PC02/SvcGetObjectHistory`，固定 `pageNumber=1`、`pageSize=20`，不自动翻页、不读取当前 Route 详情；下游按当前身份执行 `Route_History` 权限。注册能力不授予账号或 MDS 权限。
- 校验服务端分页头、总页数、返回记录上限与时间格式；每条记录必须为 `classId=PC02`，且 `refIdent` 与请求 Route 完全一致。非预期对象或畸形响应整单失败，不以过滤方式掩盖数据异常。
- 仅展示操作时间、事务、变更前后状态和差异标记；不公开操作者、历史主键、旧引用或快照。保留服务端真实总数，空历史不证明对象存在或不存在。
- **历史差异暂不开放。** 本批已核对的 `HistoryDiffQueryParam` 仅含 `historyId`，读取服务按该 ID 查单记录；尚未确认服务端校验它属于已授权 Route。对象归属、字段权限与返回边界未确认前，不注册差异能力。
- MCP 默认关闭，仍仅有既有两项暴露工具；未扩量或改 ACL。真实模型效果、真实身份及 MDS 数据权限联调单独记录。

实现：[MdsRouteHistory](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsRouteHistory.java)、[目录](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[读取适配](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java)。源码契约核对范围与既有行为测试见[行动日志](action-log.json)。

## 实际验证

| 验证 | 实际结果 | 证据 |
| --- | --- | --- |
| 新增历史行为测试 | **79/79 通过**，覆盖受限目录、确定性 Planner、范围/授权、分页与对象标识、投影及失败边界 | [测试源码](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsRouteHistoryTest.java)、[JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsRouteHistoryTest.txt) |
| 关联摘要行为测试 | **9/9 通过**，覆盖空/异型行、不同节数量、真实计数及不推断对象存在；未改摘要语义 | [测试源码](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsRelatedSummaryTest.java)、[JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsRelatedSummaryTest.txt) |
| 完整 MDS 回归 | **398 总数：391 通过、7 条件跳过、0 失败/错误**；相关依赖模块全部成功，JDK 25，1 分 32 秒 | [完整日志](full-regression.log)、[结构化检查](checks.json) |
| 前端行为 | **7/7 通过** | [日志](frontend.log) |
| 当前目录导出 | 显式导出 **1/1**；26 项业务能力含 `route.history`，另有独立能力发现；使用 mock 模型，不请求真实模型 | [fixture](planner-fixture.json)、[导出日志](fixture-export.log)、[JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsPlannerFixtureExportTest.txt) |
| CRAP / 覆盖 | `summarizeRelated` 从 **56 降至 7**，指令覆盖 100%；历史读取类方法 CRAP 最大 **7**，指令/分支覆盖 100%；两个相关生产文件阈值 10 检查返回 0 | [质量红灯](crapper-red.log)、[本次报告](crapper.log)、[JaCoCo](jacoco.xml) |
| 重复代码 | 三个相关生产文件无相似度 ≥0.8 的候选 | [dryer](dryer.log) |
| 实际变异 | 继承前阶段 **26 个选定变异全部 KILLED**；本次未重复执行 | [执行日志](mutator.log)、[扫描](mutator-scan.log)、[结果](mutations.edn) |

完整回归中的 7 项跳过分别为：DOCX 可选解析 1 项、MySQL 环境集成 1 项、普通回归默认关闭的 fixture 导出 1 项、PostgreSQL 环境集成 4 项。fixture 已另行显式导出并通过，不将普通回归中的该跳过重算为通过；其他跳过项也不报告为已验证。依赖模块的 PostgreSQL 集成另有 2 项跳过，不计入上表 MDS 398 项口径。

变异扫描共 **49 个点**，仅执行 26 个，**其余 23 个未执行**，不报告全量变异通过。已核对这 26 个变异描述的 UTF-8 字节偏移与当前历史源码一致；本次收口未修改生产代码与测试。既有定向回归为 107/107，见[前阶段日志](targeted-green-final.log)；初始失败与中间候选分别保留于[历史红灯](history-red.log)、[候选结果](history-green-candidate.log)，不把失败日志当作最终通过证据，也不把测试字面量编译问题算作业务红灯。

fixture SHA-256：`afd37c16fe0cb5e3f665503a78e9317aaaa78779649c1620e2a8187cf1cfa99f`。旧目录的模型分数仅支撑其原始版本，不能套用到当前 26 项目录。

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsPlannerFixtureExportTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dmds.export-planner-fixture=true' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

## 文档与交付检查

[TODO](../../todo.md#mds-单项与固定组合扩展)、[场景 06](../../../site/content/docs/scenarios/06-readonly-business-query.md#5-本地验收与参考源码)、[能力指南](../../../site/content/docs/reference/mds-capabilities.md)、[覆盖盘点](../../../site/content/docs/reference/mds-mcp-deployment.md#%E5%B7%A5%E5%85%B7%E6%9A%B4%E9%9C%B2%E4%B8%8E%E6%89%A7%E8%A1%8C%E8%BE%B9%E7%95%8C)、[历史设计的现行入口](../../../site/content/docs/reference/mds-capabilities.md#%E5%AF%B9%E8%B1%A1%E6%A0%87%E8%AF%86%E4%B8%8E%E8%AF%BB%E5%8F%96%E5%A5%91%E7%BA%A6)及 [MCP 当前边界](../../../site/content/docs/reference/mds-mcp-deployment.md#%E9%83%A8%E7%BD%B2%E6%A3%80%E6%9F%A5%E6%B8%85%E5%8D%95)区分当前目录、历史证据与真实联调状态。

[检查汇总](checks.json)、[本地链接与锚点](links.json)、[全局编码工具](encoding.log)、[差异检查](diff-check.log)及[检查脚本](check_delivery.py)记录最终检查。全局编码工具仅按支持类型扫描；跳过的 JS / 日志 / patch 等另做严格 UTF-8 解码，不声称它们已由工具扫描。[本次收口差异](continuation-change.patch)仅比较接手时保存的文件与当前文件，不混入此前其他未提交工作；完整原因与基线 SHA-256 见[行动日志](action-log.json)。

本批离线开发与交付检查已收口；历史差异能力和真实模型 / MDS 联调仍未完成。未暂存、提交、推送或部署。
