# Route → Step 固定组合验证（2026-12-06）

本轮按框架与业务优先路线新增 `route.step.overview`，复用既有固定计划执行器、唯一目录、Schema / 领域校验、账号能力授权、延迟凭据、整单预算及公开详情投影。现行目录为 **24 项：14 单项、9 固定组合、1 横向查询**，能力发现仍为独立入口。

## 业务边界与复用结果

- 输入完整 Route `ID.版本号`。固定两步：读取 Route，再按实际 `stepIdent` 批量读 Step，不让模型生成任意执行图。
- Step 完整版本标识去首尾空白、去重，最多 50 个；第 51 个在批量调用前拒绝，不静默截断。最多 2 次下游业务读取，共享既有默认 20 秒整单预算（`MDS_COMPOSITE_TIMEOUT`）。预算沿用步骤与 HTTP 剩余时间检查，不是抢占式硬实时取消。
- 保留原始操作顺序与重复操作，默认 LRCP / EDC 配置只展示引用。状态为“已关联 / 未配置步骤 / 未返回步骤”；未返回不证明不存在或权限原因。三类计数按完整父结果的操作数统计；最多展示 50 行，展示截断不影响查询关联集或真实总数。
- 精确父缺失返回空；非法关联、超限、权限拒绝、畸形响应、其他业务错误和超时整单失败。查询外有效 Step 行被过滤，非公开字段不进入公开投影。
- 新增业务实现 [MdsRouteStepOverview](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsRouteStepOverview.java)；Route 详情与组合共用类型化读取。两个固定组合入口的标识解析、规范参数绑定集中到 `MdsQueries` 私有重载，没有新增公共框架 API。

外部契约只读核对了 `RouteOperationDTO.stepIdent`、`StepSearchParam.idents`、`StepSearchListService` 与 `StepEndpoint`。Route 父权限为 `Route_Search`，Step 批量接口 `/utility/flow/step/searchStepList` 由 MDS 校验 **`Flow_Modelling`**。能力注册不会授予这些权限；未修改外部工程、MDS ACL 或账号授权，MCP 默认关闭与既有两项暴露集保持原样。

[场景 06](../../../site/content/docs/scenarios/06-readonly-business-query.md)已加入第二个可运行固定组合及双组合离线命令；[能力指南](../../../site/content/docs/reference/mds-capabilities.md)同步契约，[TODO](../../todo.md#mds-单项与固定组合扩展)区分代码完成与真实联调。此次验证场景 06 的复用，未将其他 8 类场景计为已完成。

## 实际验证

| 验证 | 实际结果 | 证据 |
| --- | --- | --- |
| 新增行为测试 | **44/44 通过**；受限目录和确定性 Planner 两入口 | [测试](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsRouteStepOverviewTest.java)、[JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsRouteStepOverviewTest.txt) |
| 完整 MDS 回归 | **258 总数：251 通过、7 条件跳过、0 失败/错误**；相关依赖模块全部成功，JDK 25，2 分 8 秒 | [最终日志](full-regression-final.log) |
| 前端行为 | 7/7 通过 | [日志](frontend.log) |
| 目录导出 | 显式导出测试 1/1，核对 24 项业务能力与新能力 ID；无真实模型请求 | [fixture](planner-fixture.json)、[导出日志](fixture-export.log) |
| 复杂度与覆盖 | 新增类方法 CRAP 最大 3，指令/分支覆盖 100%；修改的 Step 解析与私有绑定方法 CRAP 均小于 10 | [crapper](crapper.log)、[JaCoCo](jacoco.xml) |
| 重复代码 | 首轮识别到两个组合入口重复，集中绑定逻辑后三个本轮 Java 源码文件无相似度 ≥0.8 候选 | [首次结果](dryer-initial.log)、[最终结果](dryer.log) |
| 实际变异 | 空引用过滤、50 个上限、已关联计数、缺失状态四个选定变异均 KILLED | [执行日志](mutator.log)、[扫描](mutator-scan.log)、[主类结果](mutations.edn)、[状态结果](mutations.Joined.edn) |

扫描共 13 个变异点，本轮只执行上述 4 个，其余 9 个未执行，不报告全量变异通过。整文件 `crapper --threshold 10` 返回 2：既有且本轮未改的 `MdsCapabilityCatalog.summarizeRelated` 为 CC7、覆盖 0%、CRAP56。该旧欠账没有被算作通过，也未顺手扩大本轮重构。

fixture SHA-256：`4b3b3bc14e8eabdc70e331891b5790ea4f0e666355780d29cbc38545db379587`。旧模型分数仅属于旧目录，不能套用到当前 24 项目录。

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

## 红绿过程与检查索引

最初 32 项测试可编译，并全部因能力尚未注册失败，见[行为红灯](red.log)；最小实现后 [32/32 绿灯](green.log)。增加 7 项畸形引用/步骤行用例后，39 项中的 7 项真实失败，见[边界红灯](red-malformed.log)：对象/数组引用被降为空，非法步骤行被过滤。改为入口严格解析后，加上缺省/null 合法分支的 [41/41 绿灯](green-malformed.log)。覆盖检查又补对象、标量、null 三种非数组返回体，最终 44/44；未用编译错误冒充业务红灯。

[行动日志](action-log.json)记录原因与 9 个修改前文件的指纹；[本轮差异](change.patch)基于本轮开始前工作区，另含两个新增文件，不把其他已有未提交工作计入本轮。[检查汇总](checks.json)及[链接检查](links.json)记录编码、链接和差异检查；[全局编码工具日志](encoding.log)与[差异检查日志](diff-check.log)保留原始结果。工具跳过的 JS / 日志 / patch 等由补充的严格 UTF-8 解码检查覆盖，不把跳过项说成工具已扫描。

本轮未请求真实模型或真实 MDS；真实成功读取仍需独立联调，没有通过扩权绕过 ACL。下一项核对 CPO → 配方 / EDC 的真实关联契约，再按同样接入方式实现。未暂存、提交、推送或部署。
