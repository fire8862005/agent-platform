# 基础代码复合标识详情整批验证（2026-12-07）

现目录由 38 项扩到 41 项（29 单项、11 固定组合、1 横向查询）。Reason Code、Message Code、CDA Code 直接复用 MdsQueryContract 和 MdsMasterData，无逐项实现类、能力 ID 特判或框架 API 变更。

## 源码契约及边界

- 三类标识分别为 reasonCategoryId.reasonCodeId、service.messageCode、customerDefTypeIdent.customerDefCode。DTO 的 splitJoint、注解的 PERIOD 默认分隔符、类 ID、GET_OBJECT_INFO 服务、权限初始化及版本类白名单均已核对，见 [source-contracts.json](source-contracts.json)。外部 MDS 源码只读。
- 两段各接受 1–128 位 ASCII 字母、数字、下划线或连字符，总长最多 257；这是助手明确允许的标识范围，不是 MDS 所有可存储值的承诺。第二段可以为数字，含义仍是代码；Recipe 版本开关不参与。
- 同一身份字段定义驱动输入说明、响应逐段归属及公开投影。每次只读当前视图一次，继续使用精确 Search 权限和对象 ACL。ident 与两个组成字段均要求字符串且精确匹配。可选文本仅对缺失/null 返回空，其他类型拒绝。
- 通知仅显示标识，不取正文或接收者；不公开部门科室、owner、权限、CDA 列表和审计。未扩大关联白名单、MCP 两项暴露集、全局查询或账号授权。Material 独立版本契约继续待核实，不借 Recipe 开关。

## 结果

| 验证 | 实际结果 | 证据 |
| --- | --- | --- |
| TDD 红灯 | 新批次最初 216 项均因能力未注册而失败，编译成功 | [日志](tdd-red.log) |
| 首次绿灯 | 新批次与既有主数据、Fab 共 798/798 | [日志](tdd-green.log) |
| 完整回归 | MDS 1,584 项：1,577 通过、7 条件跳过、0 失败/错误；全部依赖模块成功 | [最终日志](full-regression-final.log) |
| 前端 | 7/7 | [日志](frontend.log) |
| Planner fixture | 显式导出 1/1；新增三项后为 41 项，移除这三行与旧 fixture 完全一致 | [fixture](planner-fixture.json)、[比较](fixture-comparison.json)、[导出](fixture-export.log) |
| CRAP | 两个涉及的生产文件方法全部小于 10，最大 8；新增身份/解析方法覆盖率均 100% | [报告](crapper.log)、[覆盖](jacoco.xml) |
| Dryer 0.8 | 无新增候选；仍只有基线已有的纯 ID / 版本 ID 短解析函数，语法和提示各有语义，不做无关合并 | [报告](dryer-first.log) |
| 变异 | 选定 12 个行为变异均编译成功且检出；每次实际启动 1,241 项测试；两个基线成功，无编译失败混计 | [主数据](mutator-master-data.log)、[复合解析](mutator-compound.log)、[逐次审计](mutation-audit-summary.json) |

新增测试共 307 项：独立整批行为 292、现役全目录拒绝矩阵增加 9、任意能力 ID 的统一目标测试增加 6。原 38 项冻结资源未改写，兼容测试继续逐项比较其说明、Schema、路由提示、相对顺序和分类。7 条件跳过仍为 DOCX 可选解析 1、MySQL 1、默认关闭的 fixture 导出 1、PostgreSQL 4；显式导出结果单列，不改完整回归计数。

首轮完整回归的三个失败均是已有目录数量断言仍为 38；改为准确的 41 后通过，未放宽边界。原始失败见 [日志](full-regression.log)。变异仅针对选定身份/字段/复合语法位点，不宣称执行全部扫描位点。先完成 Maven 再串行变异，未采用目录快照或复制 classpath。

## 复现

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Djacoco.append=false' '-Djava.io.tmpdir=target/junit-tmp' org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsPlannerFixtureExportTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dmds.export-planner-fixture=true' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

将 [runner](ContractMutationTestRunner.java) 和 [隔离脚本](run_behavior_tests.py) 复制到 target/mds-code-details-batch-2026-12-07/，再执行：

~~~powershell
mutator --root . --use-existing-coverage --mutate-all --lines 65,71,73,121,125,133 --max-workers 2 --test-command 'python D:/code/ai/agent-platform/target/mds-code-details-batch-2026-12-07/run_behavior_tests.py' samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsMasterData.java
mutator --root . --use-existing-coverage --mutate-all --lines 151 --max-workers 1 --test-command 'python D:/code/ai/agent-platform/target/mds-code-details-batch-2026-12-07/run_behavior_tests.py' samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsObjectType.java
~~~

未运行真实 MDS 或模型，不能把离线通过当成真实身份、数据或模型效果联调。工作区含此前未提交且相互依赖的工作，本轮未捆绑提交或推送。独立变更见 [补丁](source-change.patch)、[哈希](changes.json)、[操作与原因](action-log.json)；编码检查见 [encoding.log](encoding.log)，链接检查见 [links.json](links.json)。后续优先级以 [TODO](../../todo.md) 为准。
