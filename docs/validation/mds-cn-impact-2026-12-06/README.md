# CN 绑定对象的一层影响面（2026-12-06）

本批新增 `cn.impact.overview`，现行目录为 **27 项：15 单项、11 固定组合、1 横向查询**；能力发现为独立入口，不计入业务能力数量。复用现有固定计划、Schema / 领域校验、账号授权、延迟凭据与整单 deadline，不新增公共框架 API。

## 契约与边界

- 输入无版本 CN 编号。先按 `Change_Notice_Search` 读取 CN 和绑定内容，再按各对象自己的 Report 权限读取 `SvcRelatedObject`。注册能力不授予账号或 MDS 权限。
- CN 内容使用 MDS 类名 `className`，而非 class ID；仅映射既有 10 类关联白名单。所有内容和引用在首个子报告前完成校验，按“类型＋规范标识”去重；未知类型、非法或跨对象响应整单失败。
- 最多接受 50 条内容、10 个去重对象、12 次业务读取和各对象各视图合计 200 条关联记录，共享默认 20 秒预算。接口无服务端分页；这些是应用侧接受上限，不保证服务端计算量或 HTTP 响应字节数。
- 保留 Using / InUsed 方向及当前 / 生产视图，每方向展示最多 50 行。计数基于全部实际叶子，不信任服务端 count；不沿报告目标继续查询，不公开 originIdent、内部树或快照。
- CN 精确缺失返回空，空内容保留 CN 摘要且不读报告；空报告不证明绑定对象存在或不存在。权限拒绝、业务错误、畸形结构、超限和超时整单失败。
- 关闭 Recipe 版本控制时，CN 的 Machine Recipe 标识丢失命名空间，拒绝展开；开启时要求完整命名空间、名称和版本，不猜 `Default`。Formula 等白名单外类型拒绝。
- Stage 0 MCP 保持既有两项暴露范围；真实模型、真实身份与 MDS 成功读取尚未验证。Route 历史差异仍因对象归属校验未确认而不开放。

实现：[固定计划](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCnImpactOverview.java)、[报告解析](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCnImpactReport.java)、[注册目录](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[行为测试](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCnImpactOverviewTest.java)。外部源码核对范围及 SHA-256 见[行动日志](action-log.json)，仅只读核对外部 MDS 仓库。

## 验证与质量

| 验证 | 结果 | 证据 |
| --- | --- | --- |
| 新增行为 | 104/104 通过；目录及指标一起定向回归 123/123 | [最终定向日志](green-final.log)、[JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsCnImpactOverviewTest.txt) |
| 完整 MDS 回归 | 502 项：495 通过、7 条件跳过、0 失败/错误；依赖模块均成功，耗时 1 分 33 秒 | [完整日志](full-regression.log)、[检查汇总](checks.json) |
| 前端行为 | 7/7 通过，包含新能力标签断言 | [日志](frontend.log) |
| Planner fixture | 27 项业务能力，另有独立能力发现；确定性导出不请求真实模型 | [fixture](planner-fixture.json)、[导出日志](fixture-export.log) |
| CRAP / 覆盖 | 新增生产方法 CRAP 最大 8，均低于 10；指令 / 分支覆盖 100% | [crapper](crapper.log)、[JaCoCo](jacoco.xml) |
| 重复代码 | 4 个相关生产文件无相似度 ≥0.8 的候选 | [dryer](dryer.log) |
| 真实变异 | 扫描 57 点，选定 28 点全部检出，其余 29 点未执行 | [最终执行](mutator.log)、[实际执行审计](mutation-audit-summary.json) |

TDD 证据：[初始红灯](red.log)中 77 项测试可编译，68 断言失败、9 执行错误来自能力未注册；[最小实现](green-candidate.log)后通过。补充至 104 项时，[严格标识类型红灯](red-root-type.log)复现 report.ident 数字被既有适配器转成字符串接受；在 CN 报告解析入口严格校验字符串后修复，未改既有 object.related 行为。

变异首轮因 worker 找不到相对 runner 而失败，主动判定为[无效记录](mutator-initial-invalid.log)，未计作检出。修正为绝对入口后，[前轮结果](mutator-survivor.log)为 25 检出、1 存活：owner 的必填标志与后续精确比较等价。已删除冗余标志，直接验证字符串类型及对象归属，保留 104 项行为测试；最终 28 个选定变异全部重跑。最终编码检查曾发现三份诊断因进程编码不一致产生 U+FFFD；已固定 Java 输出为 UTF-8 并移除 Python 容错解码，完整重跑选定集。29 次独立审计均编译成功、实际启动 104 项 JUnit，含 1 次基线通过和 28 次变异失败；未把入口错误或编译错误算作检出，不声称全量变异通过。

7 项条件跳过为 DOCX 可选解析 1 项、MySQL 集成 1 项、普通回归默认关闭的 fixture 导出 1 项及 PostgreSQL 集成 4 项。fixture 已另行显式导出 1/1 通过，不回改完整回归的跳过计数；依赖模块另有 2 项 PostgreSQL 条件跳过，不计入 MDS 502 项口径。

fixture SHA-256：`b8f17aae1d7e89a947e5c12efa41dd6c1c31484cb974143b5c444dec746fbe58`。

复现命令：

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsPlannerFixtureExportTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dmds.export-planner-fixture=true' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

变异使用的 [Python runner 快照](run_behavior_tests.py)与 [JUnit launcher](CnImpactMutationTestRunner.java)原存于本仓 `target/mds-cn-impact-2026-12-06/`；复现时将二者放回该路径并完成上述测试构建。runner 从 worker 读取待变异源码，从原仓报告获取 classpath，编译到独立临时目录，执行真正的行为测试。最终选点与当前源码指纹见审计汇总；完整命令使用绝对 runner 路径，行号选择为 `25,34,43,45,49,52,53,59,68,80,95,104,127`。

## 交付检查

[TODO](../../todo.md#mds-单项与固定组合扩展)、[场景 06](../../../site/content/docs/scenarios/06-readonly-business-query.md#5-本地验收与参考源码)、[能力指南](../../../site/content/docs/reference/mds-capabilities.md)、[现行覆盖](../../../site/content/docs/reference/mds-mcp-deployment.md#%E5%B7%A5%E5%85%B7%E6%9A%B4%E9%9C%B2%E4%B8%8E%E6%89%A7%E8%A1%8C%E8%BE%B9%E7%95%8C)已同步当前目录与离线 / 真实联调边界。旧模型分数、旧 fixture 只代表其原始版本。

[检查脚本](check_delivery.py)、[结果](checks.json)、[本地链接及锚点](links.json)、[编码](encoding.log)、[差异](diff-check.log)及[编码/差异命令脚本](run_delivery_guards.py)记录本轮交付核对：191 个本地链接及锚点零失效，encoding_guard 返回 0，差异及本轮新增/修改行空白检查通过；8 个外部契约文件哈希未变。全局 encoding_guard 按支持类型扫描本轮文件；跳过的 JS、日志、patch 等额外严格 UTF-8 解码。[本轮 patch](change.patch)与开始时保存的 12 文件基线比较，另含 3 个新增源码 / 测试文件，不混入其他未提交变更。

未暂存、提交、推送或部署；未执行真实模型或 MDS 联调。
