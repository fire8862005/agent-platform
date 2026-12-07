# MDS 全目录契约收敛：2026-12-07

本轮将现有 **38 项**全部纳入同一个 MdsQueryContract 装配模型，包含原先独立注册的 27 项和共享主数据的 11 项。没有新增能力，没有扩展 MCP 两项暴露集，也没有开放全局查询。

## 收敛范围与保留差异

契约统一声明业务 ID、说明、输入目标、查询形态、路由提示、执行绑定和摘要，统一派生公开 Schema、领域校验和只读元数据。移除独立 DOMAIN_TYPES、主数据能力类型查找、重复参数正则与旧 Registration。对象类型是标识规则的唯一来源；类型与校验随契约装配，不按能力 ID 分支。运行期 Metadata 继续不持有 raw catalog 或 handler。范围提示由现役目录的 ID 和中文说明生成，不维护平行清单。

输入目标分三类：精确对象 object(type, description)、无版本集 identifier(description)、动态关联 relatedTarget(typeDescription, identDescription)。形态分 OBJECT_DETAIL、OBJECT_LIST、BOUNDED_HISTORY、FIXED_COMPOSITE、RELATED_REPORT，派生原有三类公开分类。说明、顺序、Schema、提示与分类均与重构前快照兼容。

真实领域差异继续保留：流程/CPO 的专属字段与权限、Recipe/LRCP 标识规则、Route 有界历史、固定组合的关联与预算、CN 影响面。只有已核实的 11 项同形主数据由共享字段定义批量生成契约与投影；其余能力不强塞进通用文本字段表，也没有增加配置 DSL 或框架公共接口。

## 可复核结果

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| 重构前快照与红灯 | 固定 38 项全量公开契约；116 项中 115 通过，1 项因手写范围遗漏能力失败 | [目录基线](catalog-before.json)、[红灯](red.log) |
| 全目录兼容与入站 | 116/116；含每项缺参、多参、非法标识在凭据/查询前拒绝 | [首次绿灯](green-compatibility.log)、[最终回归](full-regression-converged.log) |
| 任意 ID 与共享摘要 | 40/40；现役目录外随机 ID 覆盖三类目标、五种形态、版本与范围边界，含 LRCP 规范化返回标识 | [最终回归](full-regression-converged.log) |
| Recipe 行为表征 | 37/37；三种标识、查询/返回身份、最大长度和失败边界；重构前后均通过 | [重构前固定](recipe-pin-before-refactor.log)、[最终回归](full-regression-converged.log) |
| 最终完整回归 | MDS 1,277 项：1,270 通过、7 条件跳过、0 失败/错误；全部依赖模块成功 | [日志](full-regression-converged.log) |
| 前端 | 7/7 | [日志](frontend.log) |
| Planner fixture | 显式导出 1/1，与上轮 38 项 fixture 完全一致，未调用真实模型 | [导出](fixture-export.log)、[fixture](planner-fixture.json) |
| CRAP | 四个涉及的生产文件方法全部低于 10；新契约最大 3；原 Recipe 解析 16.2，按三种形式拆分后相关方法为 3/5/5/7 | [之前](crapper-before-recipe.log)、[最终](crapper-final.log)、[覆盖](jacoco.xml) |
| Dryer 0.8 | 无新增候选；只命中基线已有的纯 ID 与版本 ID 两段短校验，语法和错误提示不同，不为指标强并 | [基线](dryer-baseline.log)、[最终](dryer-final.log) |
| 变异 | 选定 35 个位点，其中 **29 个编译成功的行为变异全部检出**，每次实际启动 934 项；另 6 个编译失败单独排除 | [契约](mutator-contract-verified.log)、[Recipe](mutator-recipe.log)、[逐次摘要](mutation-audit-summary.json) |

本轮新增 193 项测试（116 + 40 + 37）。7 项条件跳过仍为 DOCX 可选解析 1、MySQL 1、默认关闭的 fixture 导出 1、PostgreSQL 4；显式导出独立通过，不回改完整回归计数。依赖模块的条件跳过不并入 MDS 计数。

变异工具把编译失败也标记为 KILLED，此处据逐次 javac/JUnit 审计排除：5 个字符串拼接变成减法，1 个将模式匹配条件从 && 改为 || 后 overview 无法确定赋值。其余扫描位点未执行，不宣称全量变异覆盖。首次摘要变异存活暴露了“返回标识与请求标识总相等”的样本缺口，补齐真实 LRCP 摘要的规范标识与空/非详情返回场景后检出。完整原始运行保存在 [mutation-audit](mutation-audit)，含失败的工具基线，不将其算作业务检出。

## 复现

先完成构建，再串行运行变异，避免 Maven 重编译导致测试 classpath 暂时缺类。

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsPlannerFixtureExportTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dmds.export-planner-fixture=true' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

将 [runner](ContractMutationTestRunner.java) 和 [隔离脚本](run_behavior_tests.py) 复制到 target/mds-contract-convergence-2026-12-07/，在项目根目录执行：

~~~powershell
mutator --root . --use-existing-coverage --mutate-all --lines 37,82,155,168,169 --max-workers 2 --test-command 'python D:/code/ai/agent-platform/target/mds-contract-convergence-2026-12-07/run_behavior_tests.py' samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueryContract.java
mutator --root . --use-existing-coverage --mutate-all --lines 177,179,187,195,198,201,202,206,207,210,213 --max-workers 2 --test-command 'python D:/code/ai/agent-platform/target/mds-contract-convergence-2026-12-07/run_behavior_tests.py' samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java
~~~

## 失败记录与边界

原始失败均保留：最初 AssertJ 重载编译错误；合成测试把公开中文分类误写成英文；首次动态范围提示只列 ID 丢失中文说明的 1 项真实回归；规范标识夹具最初误绑到不使用该共享辅助函数的 Recipe 摘要，已改用实际使用它的 LRCP。这些修正没有放宽旧业务测试或公开快照。

验证工具曾与 Maven 重编译并行导致缺类，基线失败未计为变异检出。另一次临时 classpath 快照脚本误把空项当作项目根，已停止并逐项验证清理 29,658 个生成副本条目；强制清理被策略拦截后使用拒绝链接、越界和共享文件的受限清理完成。仅本轮 target 子目录受影响，未改业务源码；最终采用串行构建与变异，不保留该快照机制。

没有运行真实 MDS 或真实模型，不能由离线结果声称真实身份、数据权限或模型质量已经联调通过。当前工作区有此前大量未提交且相互依赖的工作，本轮不捆绑提交或推送。[独立补丁](source-change.patch) 仅相对本轮初始工作区，[文件清单与哈希](changes.json)、[操作及原因](action-log.json) 可复核。继续路线见 [TODO](../../todo.md#mds-单项与固定组合扩展)。

全局 encoding_guard --check-question-runs 覆盖本轮 11 个源码/资源/文档文件及证据目录，见 [encoding.log](encoding.log)。本轮路径与 Markdown 链接检查见 [links.json](links.json)。
