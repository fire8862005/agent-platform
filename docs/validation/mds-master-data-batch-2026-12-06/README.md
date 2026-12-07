# MDS 主数据按形态整批接入验证

本轮从 28 项目录继续推进，一次接入 10 项单对象主数据，最终为 **38 项：26 单项、11 固定组合、1 横向查询**。证据目录沿用任务开始日期；代码开发、真实模型质量与真实 MDS 联调分别记账。

## 交付方式与业务范围

用 `MdsMasterData` 的一份字段契约生成注册、说明、摘要、精确对象读取与公开投影；新增能力不再复制一个查询类。Fab 迁入同一路径，旧 `MdsFabDetail` 和 `MdsQueries.fabDetail` 转发入口已移除。业务类型、精确权限和标识规则复用 `MdsObjectType`；没有新增框架接口、通用 DSL 或动态执行图。

| 能力 | MDS 类 | 操作权限 | 归属校验字段 |
| --- | --- | --- | --- |
| `area.detail` | `FA02` | `Area_Search` | `ident` / `areaId` |
| `department.detail` | `FA03` | `Department_Search` | `ident` / `departmentId` |
| `bom.detail` | `PR13` | `Bill_of_Material_Search` | `ident` / `bomId` |
| `carrier.detail` | `DR06` | `Carrier_Search` | `ident` / `carrierId` |
| `carrier_category.detail` | `DR07` | `Carrier_Category_Search` | `ident` / `carrierCategoryId` |
| `carrier_usage_type.detail` | `DR11` | `Carrier_Usage_Type_Search` | `ident` / `carrierUsageTypeId` |
| `reticle.detail` | `DR04` | `Reticle_Search` | `ident` / `reticleId` |
| `reticle_group.detail` | `DR05` | `Reticle_Group_Search` | `ident` / `reticleGroupId` |
| `reticle_pod.detail` | `DR08` | `Reticle_Pod_Search` | `ident` / `reticlePodId` |
| `reticle_pod_type.detail` | `DR09` | `Reticle_Pod_Type_Search` | `ident` / `reticlePodTypeId` |

上述查询均为无版本明确 ID、当前视图、一次 HTTP 读取。必须严格匹配字符串 `ident` 与本类 ID，公开字段只允许声明的文本；可选文本缺失/null 为空，其他类型拒绝。仅精确类名和对象的不存在响应返回空；授权拒绝、错误类/对象、业务错误和畸形响应失败。BOM 只读头部，部门不展开科室与人员，Carrier/Reticle 本批不公开数值/开关配置，返回的关联标识不继续展开。

Stage 0 MCP 仍只暴露 `equipment.master` 与 `flow.step.overview`；全局执行关闭，关联白名单仍为既有 10 类。新增注册不授予下游权限。实际服务、DTO、权限 SQL 与基类契约的只读源码哈希见 [source-contracts.json](source-contracts.json)。Material 的独立版本控制和基础代码的复合标识保留为后续批次输入，不放宽现有 ID 契约。

## 可复核结果

| 项目 | 结果 | 证据 |
| --- | --- | --- |
| TDD 红灯 | 新增 520 项全部因尚未注册能力失败（430 断言失败、90 执行错误），可编译 | [red.log](red.log) |
| 定向绿灯 | 整批、Fab、既有业务与指标共 601/601 通过；清理闲置常量后再次 601/601 | [初次](green.log)、[最终](final-targeted.log) |
| 最终完整回归 | MDS 1,084 项：1,077 通过、7 条件跳过、0 失败/错误；依赖模块成功 | [最终日志](full-regression-final.log) |
| 前端 | 7/7 通过；复用现有 detail 展示 | [frontend.log](frontend.log) |
| 目录 fixture | 显式导出 1/1，含 38 项业务目录与独立能力发现，10 项新 ID 均在快照内；未调用真实模型 | [导出](fixture-export.log)、[快照](planner-fixture.json) |
| 复杂度/覆盖 | 新增共享实现方法 CRAP 最大 4；文件行 52/52、分支 12/12，均为 100% | [crapper](crapper.log)、[JaCoCo](jacoco.xml) |
| 重复扫描 | 0.8 阈值只命中 MdsObjectType 原有两个校验方法；基线相同，无新增重复候选 | [当前](dryer.log)、[基线](dryer-baseline.log) |
| 条件变异 | 选定 6 点全部检出；最终基线与六次变异均编译成功且各实际启动 601 项测试 | [最终结果](mutator-final.log)、[审计摘要](mutation-audit-summary.json) |

完整 MDS 回归的 7 项跳过仍为 DOCX 可选解析 1、MySQL 1、默认关闭 fixture 导出 1、PostgreSQL 4。显式 fixture 导出独立成功，不回改完整回归的跳过口径。依赖模块 PostgreSQL 的条件跳过不并入 MDS 计数。

变异扫描共 16 点，仅执行类型回落、响应身份与文本校验的 6 个可编译条件变异。其余 10 点都是将字符串拼接 `+` 替换为 `-`，未执行且不计为通过；未对注册和权限常量做全量变异。首轮隔离套件只运行新能力与 Fab 的 582 项，检出 5 点，遗漏既有能力的回落分支；扩大到既有业务查询与指标测试后 601 项检出全部六点，原始结果和 14 份独立编译/执行审计均保留。

## 复现命令

```powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsPlannerFixtureExportTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dmds.export-planner-fixture=true' '-Djava.io.tmpdir=target/junit-tmp' test
```

变异 runner 与 JUnit launcher 先复制回 `target/mds-master-data-batch-2026-12-06/`，完成测试构建后运行：

```powershell
mutator --root . --use-existing-coverage --mutate-all --lines 40,56,62,64 --max-workers 1 --test-command 'python D:/code/ai/agent-platform/target/mds-master-data-batch-2026-12-06/run_behavior_tests.py' samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMasterData.java
```

## 操作与边界记录

[action-log.json](action-log.json) 记录操作及原因，[changes.json](changes.json) 固定本轮文件的前后哈希，[source-change.patch](source-change.patch) 仅展示本轮增量。源码变更前的工作区版本单独保存在 `target/mds-master-data-batch-2026-12-06/baseline/`，未覆盖用户此前未提交改动。

本轮没有真实模型或 MDS 读取证据，不能据此声称真实身份/数据权限与模型理解质量已验证。未修改外部 MDS 仓、ACL、MCP 暴露范围或部署环境。工作区包含此前大量尚未提交且相互依赖的变更，本轮保留在本地，不将它们捆绑提交或推送。后续按 [TODO](../../todo.md#mds-单项与固定组合扩展) 继续同形详情和真实关联固定组合的成组接入。

UTF-8 检查使用全局 `encoding_guard.py --check-question-runs`，仅覆盖本轮仍存在的变更文件及本证据目录，结果见 [encoding.log](encoding.log)；本轮相对路径与 Markdown 链接核验见 [links.json](links.json)。
