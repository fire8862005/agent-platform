# LRCP → EDC 固定组合与离线接入验证（2026-12-06）

按用户“框架与业务接入优先、模型准确率以后优化”的目标，本轮完成一个可离线验证的业务增量，并修正场景 06 的过时接入示例。状态以 [TODO](../../todo.md#mds-单项与固定组合扩展) 为准，本文记录本轮证据。

## 实现与接入

- 新增业务能力 `lrcp.edc.overview`；目录为 **23 项：14 单项、8 固定组合、1 横向查询**，另有独立能力发现入口。业务实现见 [MdsLrcpEdcOverview](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsLrcpEdcOverview.java)。
- 固定步骤为读取 LRCP、校验完整关联集、顺序读取 Plan / Spec、组装公开结果。复用既有 `BusinessQueryPlanExecutor`、Schema / 领域校验、账号能力授权、延迟凭据和详情投影，框架公共 API 没有变化。
- 默认设置只使用实际返回的 Plan / Spec 标识，特殊机台设置只使用 Spec；按类型和标识去重，最多 10 个子对象 / 11 次业务读取。共享既有默认 20 秒整单预算，超限和非法关联在首次子查询前拒绝。该预算包含步骤和 HTTP 剩余超时检查，不是抢占式硬实时取消。
- 父缺失返回空；精确子对象缺失保留原始引用、计数并提示；拒绝、其他业务错误、畸形响应、身份不匹配及超时均使整单失败。LRCP 原始设置与子对象公开主数据、量测项、规格上下限保留，每个子表最多展示 50 行，保留真实总数与截断提示。Formula、前置 Plan 或更深关系不展开。
- 新测试复现了旧的 LRCP / EDC 子表畸形响应可被当作空表的问题；本轮仅将相关四个列表解析改为复用已有 `detailItems` 校验。
- [场景 06](../../../site/content/docs/scenarios/06-readonly-business-query.md) 用当前真实计划、注册方式替换失效类型与旧接口说明，列明最小业务接入点和无需真实模型的命令。此次验证的是该场景，未声称全部 9 类指南已完成核对。

外部 MDS 契约只读核对：`lrcp/struct/infos/LogicalRecipeDefaultSetDTO.java`、`LogicalRecipeSpecialSetDTO.java` 与 LRCP / Plan / Spec 的 `GET_OBJECT_INFO` 注册。父权限码为 `Logical_Recipe_Search`，子权限为 `EDC_Plan_Search` / `EDC_Specifications_Search`，使用当前视图。没有修改外部工程、ACL 或账号授权；MCP 默认关闭及两项暴露集不变。

## 实际验证

| 验证 | 本轮结果 | 证据 |
| --- | --- | --- |
| 新增固定组合 | 23/23 通过；受限目录与确定性 Planner 两个入口 | [新测试](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsLrcpEdcOverviewTest.java)、[JUnit 报告](surefire-reports/quick.start.boot.mdsassistant.MdsLrcpEdcOverviewTest.txt) |
| 完整 MDS 回归 | 214 总数，207 通过、7 条件跳过、0 失败/错误 | [完整 Maven 日志](full-regression.log)，JDK 25，相关依赖模块亦全部成功，全程 1 分 47 秒 |
| 前端行为 | 7/7 通过 | [前端日志](frontend.log) |
| 当前目录 fixture | 显式导出测试 1/1，未请求真实模型 | [fixture](planner-fixture.json)、[导出日志](fixture-export.log)；SHA-256 `293fcaf10324d589ddb7547d63db066d854789f701c11c661acdec16dbeea6cc` |
| 复杂度与覆盖 | 新增类方法 CRAP 最大 3；本轮修改的列表读取及新 handler 为 1，指令覆盖均 100% | [crapper](crapper.log)、[JaCoCo](jacoco.xml) |
| 重复代码 | 本轮三个 Java 源码文件无相似度 ≥0.8 候选 | [dryer](dryer.log) |
| 实际变异 | 选取的 3 个分支变异均 KILLED | [执行日志](mutator.log)；范围为上限比较、空引用过滤、Plan / Spec 分支；其余 17 个扫描点未执行，不报告全量变异通过 |

整文件 `crapper --threshold 10` 返回 2：既有且本轮未改的 `MdsCapabilityCatalog.summarizeRelated` 为 CC7、覆盖 0%、CRAP56。没有将该失败报告成整文件质量通过，也未为此扩大本轮修改范围。

完整回归命令：

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

## 红绿过程与边界

第一次测试夹具存在字符串转义及异常构造错误，先修正后再取真实行为红灯。能力尚未注册时新增 19 项全部因缺失能力失败，见[行为红灯](red-behavior.log)；最小实现后 19/19，见[首轮绿灯](green.log)。继续补入 Planner 与畸形 EDC 响应后，23 项中的 2 项复现畸形子表被静默降为空，见[边界红灯](red-malformed-edc.log)；修复后完整回归全部通过。没有用编译失败冒充缺失行为的红灯。

本轮没有请求真实模型或真实 MDS，真实成功读取与现有数据权限需独立联调。目录内容随新能力增加，已导出新 fixture；旧 44 项模型效果仍仅属于旧目录版本。未调整模型参数、Prompt 模板、提案 Schema 或全局查询范围，未提交、推送或部署。

[行动日志](action-log.json)保存操作原因与修改前指纹；[检查汇总](checks.json)记录编码、链接和差异检查；[本轮差异](change.patch)以修改前工作区为基线，避免把此前未提交工作计入本轮。
