# CPO → LRCP / EDC 固定组合验证（2026-12-06）

本轮按 `ub-mode` 推进第二批最后一项固定组合，新增 `cpo.lrcp.edc.overview`。现役目录为 **25 项：14 单项、10 固定组合、1 横向查询**。复用既有目录、Schema、领域校验、授权、延迟凭据和固定执行器；场景 06 已用第三个新组合验证接入，不增加公共框架 API。自然语言解析准确率继续作为独立效果任务，本轮没有运行真实模型评测或调参。

## 能力契约与边界

- 输入完整 CPO 流程标识 `ID.版本号`，先读取父对象，再顺序读取实际配置的子对象。
- 仅沿 `CpoFlowOperationDTO` 的 `defaultLrcpIdentInProcess`、`defaultEdcPlanIdentInProcess`、`defaultEdcSpecIdentInProcess` 三类引用展开；配方指逻辑配方 LRCP。
- 子引用复用现有版本规则，按“对象类型＋规范查询标识”去重。非版本控制环境中 `L` / `L.0` 规范为 `L.0`，只读一次；原始操作配置保持原样。
- 最多 **10 个子对象 / 11 次业务读取**，共享默认 **20 秒整单预算**。完整引用集的格式和上限均在首个子查询前校验。
- 保留操作顺序、重复操作和真实总数；每张表最多展示 50 行，展示截断不影响关联集。
- 父对象缺失返回空；精确子对象缺失保留引用并提示。权限拒绝、非法引用、畸形响应、其他错误和超时整单失败。
- 不从 InRoute 字段补配置，不继续展开 Route、Step、LRCP 内部配方 / EDC、Plan Formula 或前置 Plan。

新增实现为 [MdsCpoConfiguredOverview](../../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCpoConfiguredOverview.java)。CPO 读取入口复用既有严格列表和引用解析，修复畸形响应被静默降为空的已复现问题。CPO 与 LRCP 的子详情展示重复已集中到现有纯投影层，原有 LRCP 行为由完整回归验证。

外部工程只读核对了 `CpoFlowOperationDTO`、`CpoFlowEndpoint`、`CpoFlowServiceImpl` 和 `FlowServiceImpl`：父端点 `/utility/cpo-flow/searchDetail` 使用当前视图，权限为 **`U_Cpo_Flow_Query`**；子对象分别使用 `Logical_Recipe_Search`、`EDC_Plan_Search`、`EDC_Specifications_Search`。注册能力不授予下游权限；未改外部工程或 ACL，MCP 默认关闭与既有两项暴露集保持原样。

[场景 06](../../../site/content/docs/scenarios/06-readonly-business-query.md)、[能力指南](../../../site/content/docs/reference/mds-capabilities.md)、[覆盖盘点](../../../site/content/docs/reference/mds-mcp-deployment.md#%E5%B7%A5%E5%85%B7%E6%9A%B4%E9%9C%B2%E4%B8%8E%E6%89%A7%E8%A1%8C%E8%BE%B9%E7%95%8C)与 [TODO](../../todo.md#mds-单项与固定组合扩展)已同步。其他 8 类场景未据此计为全部完成。

## 实际验证

| 验证 | 实际结果 | 证据 |
| --- | --- | --- |
| 新增行为测试 | **52/52 通过**；覆盖受限目录与确定性 Planner 两入口及读取边界 | [测试](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCpoConfiguredOverviewTest.java)、[JUnit](surefire-reports/quick.start.boot.mdsassistant.MdsCpoConfiguredOverviewTest.txt) |
| 完整 MDS 回归 | **310 总数：303 通过、7 条件跳过、0 失败/错误**；相关依赖模块全部成功，JDK 25，1 分 43 秒 | [日志](full-regression.log) |
| 前端行为 | **7/7 通过** | [日志](frontend.log) |
| 目录导出 | 显式导出测试 **1/1**；25 项业务能力含新 ID，无真实模型请求 | [fixture](planner-fixture.json)、[导出日志](fixture-export.log) |
| 复杂度与覆盖 | 新增类方法 CRAP 最大 **5**；新增类指令 / 分支覆盖 **100%**；修改的 CPO 读取方法 CRAP **5**、指令覆盖 **100%** | [crapper](crapper.log)、[JaCoCo](jacoco.xml) |
| 重复代码 | 初轮检出展示重复（1.00 / 0.92），集中纯投影后，本轮 5 个 Java 源码文件无相似度 ≥0.8 候选 | [初轮](dryer-initial.log)、[最终](dryer.log) |
| 实际变异 | 上限边界、子对象缺失和父对象缺失分支的 **5 个选定变异全部 KILLED** | [执行日志](mutator.log)、[扫描](mutator-scan.log)、[结果](mutations.edn) |

共扫描 10 个变异点，仅执行上述 5 个，其余 5 个未执行，不报告全量变异通过。`crapper --threshold 10` 整文件返回 2：既有且本轮未改的 `MdsCapabilityCatalog.summarizeRelated` 为 CC7、覆盖 0%、CRAP56。该旧欠账未算作通过，未扩大本轮重构范围。

fixture SHA-256：`450444c0a3f75b1282f2861c45d0c6ab879fcc735a26e1c32f33c9126978ba9f`。旧模型分数仅属于各自历史目录，不能套用到当前 25 项目录。

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

## 红绿过程与检查索引

初始 49 项测试可编译，因能力未注册出现 35 项断言失败、14 项执行错误，见[能力红灯](red.log)。最小实现后，49 项中 38 项通过、11 项边界失败、0 错误，见[边界红灯](red-boundary.log)：畸形操作列表、无父标识却含操作、非字符串配置引用被降为空。读取入口严格解析后，补充三个父返回体非对象分支，最终 [52/52 绿灯](green.log)。纯投影重构在绿灯后进行，完整回归覆盖最终产品代码。

[行动日志](action-log.json)记录每阶段原因及 11 个修改前文件的 SHA-256。[本轮差异](change.patch)以本轮开始前工作区为基线，含 11 个已有文件和 2 个新增文件，不计入其他已有未提交工作；其中 LRCP 组合类为此前已有的未跟踪文件。

[检查汇总](checks.json)、[本地链接与锚点](links.json)、[全局编码工具日志](encoding.log)及[差异检查日志](diff-check.log)记录交付检查。编码工具仅按实际支持类型扫描；被跳过的 JS、日志、patch 等由严格 UTF-8 解码补充，不把跳过项报告为工具已扫描。

本轮未请求真实模型或真实 MDS；真实成功读取仍需使用已有权限身份独立联调，没有通过扩权绕过 ACL。下一项是核实同对象有界历史 / 差异契约，再选择最小业务单元实现。未暂存、提交、推送或部署。
