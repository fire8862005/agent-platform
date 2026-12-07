# Fab 定向主数据接入（2026-12-06）

本批新增 `fab.detail`，现行目录 **28 项：16 单项、11 固定组合、1 横向查询**；能力发现为独立入口，不计入业务能力数量。厂务域首先接入单个 Fab 的明确只读意图，直接复用目录、Schema / 领域校验、账号授权、延迟凭据与对象适配；没有新增公共框架 API。

## 已核实契约

- 输入不含版本的明确 Fab ID，首尾空白按既有规则去除。只请求一次 `/api/FA01/SvcGetObjectInfo`，固定 `productionDataFlag=false`；使用用户凭据、`Fab_Search`，MDS 的 BaseClassQueryService 继续执行对象权限校验。权限名已由既有初始化 SQL 核实，注册不授予权限。
- Fab 不参与版本控制，Recipe 版本开关不改变其请求标识。响应 `ident` / `fabId` 必须都是字符串且与请求标识一致；不能把数字、布尔或结构转成文本。缺少、跨对象或畸形字段整单失败。
- 仅读取工厂 ID、前导字符 `prefixVal`、描述 `description` 和主数据部署状态 `curSetupState`。三项可选文本缺失 / null 为空字符串，实际类型错误拒绝；不臆造业务状态。
- 不公开 BaseClassDTO 继承的 owner、角色 / 权限、CDA、classLog、操作者或快照；不展开区域、设备、部门或人员，不扫描列表，不扩关联报告白名单。既有 10 类关联对象和 Stage 0 的两项 MCP 暴露范围保持原样。
- 只有精确 `Fab [请求标识] does not exist` 返回空。错误对象、其他业务错误、权限拒绝和畸形响应均失败；空结果沿用统一的“未返回匹配记录”摘要，不声称对象已找到。

实现：[当前主数据读取 / 严格解析 / 纯投影](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMasterData.java)、[类型元数据](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java)、[注册](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[行为测试](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsFabDetailTest.java)。外部 10 个契约文件的只读核对及 SHA-256 见[行动日志](action-log.json)。

## 实际验证

| 验证 | 结果 | 证据 |
| --- | --- | --- |
| 新增行为测试 | 62/62，通过受限目录和确定性 Planner，覆盖权限、投影、双标识与字段类型、错误边界、取凭据前拒绝 | [JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsFabDetailTest.txt) |
| 定向回归 | 81/81，含目录与指标测试 | [日志](green.log) |
| 完整 MDS 回归 | 564 总数：557 通过、7 条件跳过、0 失败/错误；依赖模块成功，JDK 25，1 分 21 秒 | [日志](full-regression.log)、[检查结果](checks.json) |
| 前端 | 7/7，已有行为测试增加 Fab 标签断言 | [日志](frontend.log) |
| 当前 fixture | 显式 mock 导出 1/1，28 项业务能力＋独立能力发现，不请求真实模型 | [fixture](planner-fixture.json)、[日志](fixture-export.log) |
| CRAP / 覆盖 | 新增生产方法 CRAP 最大 4，均小于 10；指令与分支覆盖 100% | [crapper](crapper.log)、[JaCoCo](jacoco.xml) |
| 真实变异 | 新增 Fab 类扫描的 5 个点全部实际执行并检出，无未执行点；未对目录及旧适配器做全量变异 | [扫描](mutator-scan.log)、[执行](mutator.log)、[审计](mutation-audit-summary.json) |
| 重复候选 | 新增类无候选；5 个相关生产文件中仅命中既有 MdsObjectType 两个校验方法，基线也存在，本轮未改 | [当前](dryer.log)、[基线](dryer-baseline.log) |

完整回归的 7 个跳过项是 DOCX 可选解析 1 项、MySQL 集成 1 项、默认关闭的 fixture 导出 1 项、PostgreSQL 集成 4 项。fixture 已独立显式导出通过，不回改普通回归跳过口径；依赖模块另有 2 项 PostgreSQL 条件跳过，不计入 MDS 564 项。

TDD [初始红灯](red.log)为 62 项可编译，48 断言失败、14 执行错误，来自能力未注册。[候选实现](green-candidate.log)后 61/62 通过，唯一失败是测试要求空摘要含数字 0，而既有统一摘要为“未返回匹配记录”；调整测试验证已有公开语义后最终通过，未为该断言修改生产空结果行为。

变异 runner 明确以 UTF-8 编译、输出和严格解码，每次用独立临时类目录编译真实待变异源码，并运行真实 62 项行为测试。6 份独立审计均编译成功、启动 62 项测试，1 次基线成功与 5 次变异失败；无入口 / 编译错误冒充检出。保存 [Python runner](run_behavior_tests.py)与 [JUnit launcher](FabDetailMutationTestRunner.java)；复现时放回 `target/mds-fab-detail-2026-12-06/` 并完成本地测试构建。执行命令：

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsPlannerFixtureExportTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dmds.export-planner-fixture=true' '-Djava.io.tmpdir=target/junit-tmp' test
mutator --root . --use-existing-coverage --mutate-all --max-workers 1 --test-command 'python D:/code/ai/agent-platform/target/mds-fab-detail-2026-12-06/run_behavior_tests.py' samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsFabDetail.java
~~~

Fixture SHA-256：`ad724c930b0cc5608f81baa5e10d55cccb7e697e51fab18af307b07776c05b7f`。旧目录的模型分数只代表原版本，不能套用到当前 28 项目录。

## 交付与未完成项

[TODO](../../todo.md#mds-单项与固定组合扩展)、[场景 06](../../../site/content/docs/scenarios/06-readonly-business-query.md#5-本地验收与参考源码)、[能力指南](../../../site/content/docs/reference/mds-capabilities.md)、[覆盖盘点](../../../site/content/docs/reference/mds-mcp-deployment.md#%E5%B7%A5%E5%85%B7%E6%9A%B4%E9%9C%B2%E4%B8%8E%E6%89%A7%E8%A1%8C%E8%BE%B9%E7%95%8C)、[设计现行入口](../../../site/content/docs/reference/mds-capabilities.md#%E5%AF%B9%E8%B1%A1%E6%A0%87%E8%AF%86%E4%B8%8E%E8%AF%BB%E5%8F%96%E5%A5%91%E7%BA%A6)及 [MCP 边界](../../../site/content/docs/reference/mds-mcp-deployment.md#%E9%83%A8%E7%BD%B2%E6%A3%80%E6%9F%A5%E6%B8%85%E5%8D%95)同步现行目录。旧批次数字及历史验证报告保持其原版本口径。

[检查脚本](check_delivery.py)、[编码 / 差异命令脚本](run_delivery_guards.py)、[检查结果](checks.json)、[链接及锚点](links.json)、[全局编码工具](encoding.log)与[差异](diff-check.log)记录本轮验证：196 个本地链接及锚点零失效，全局编码工具返回 0，本轮新增 / 修改行无空白问题，git diff --check 通过；10 个外部契约文件哈希未变。全局 encoding_guard 对本轮文件按支持类型扫描，跳过的 JS / 日志 / patch 等额外严格 UTF-8 解码。[本轮 patch](change.patch)仅比较开始时保存的 13 个已有文件基线，另含两个新增源码 / 测试文件；不混入其他已有未提交工作。

真实模型和 MDS 数据权限 / 成功读取尚未联调；Route 历史差异仍因归属校验未核实而关闭。未暂存、提交、推送或部署。
