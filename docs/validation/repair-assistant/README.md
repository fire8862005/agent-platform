# 设备报修接入验证记录（2026-12-12）

## 实验和结论

先冻结平台，用外部包 `com.example.repair` 写出能跑的报修助手（`9d735ab`），再把确实重复的工作移回平台。比较对象是同一业务、同一格式化器、同一模块的全部生产 Java；原有 4 个集成测试保留，最终另加 4 个边界测试。使用预设 ChatModel、真实工具循环、H2 JDBC 和模拟工单网关；没有接入企业设备库、真实模型或真实工单系统。这里测代码负担，不是开发耗时、调用延迟或业务成功率。

| 快照 | A 业务 | B 技术选择 | C 框架接线 | D 重复协议 | E 绕行 | 有效行 | C+D+E |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 基线 `9d735ab` | 99 | 15 | 48 | 44 | 10 | 216 | 102 |
| 回迁 `75ea936` | 96 | 16 | 45 | 0 | 5 | 162 | 50 |

- C+D+E 减少 51.0%，超过 40% 观察线；把 B 也算入非业务代码，117 → 66，下降 43.6%。所有有效行减少 25.0%，业务占比 45.8% → 59.3%。`Repair.java` 的 48 个有效行完全不变。主要收益来自不再手写提交回调、历史协议和 SSE 映射，单看平台接线只少 3 行。
- 去重后 Spring AI 直接导入 6 → 3，仍有 `ChatModel`、`Document`、`ToolCallingChatOptions`。不再实现 `ToolCallback` 或操作 `ToolContext`、`ToolDefinition`。仍需选预算、理解流式增量的可见性；自动历史与业务编排并用时仍有 5 行冲突异常解包。不能据此声称完全不用理解 Spring AI。
- 从冻结基线到回迁，按 Git 生产 Java 物理行统计，平台 +189/−11，旧样例 +40/−152（订票净 −53、客服 −26、法律 0、MDS −33），报修 +25/−112，合计净 −21。相对最初没有报修模块的 `d132dec` 则净增 353 行。法律样例的收益在记忆绑定一致，并没有减少行数。MDS 复用空证据短路、白名单来源和解码正文核验；历史只拆出 `MdsTurn`，没有把保留期、批删、规划或历史接口搬入平台。

### 复算

在仓库根目录执行。`measure.py` 逐快照枚举并校对文件全集，按物理行号人工分类，排除包声明、导入、空行、注释和纯括号标点。每行只计一次；混合行按主要职责归类，例如工具业务描述归 A、限额与线程切换归 B、建 Client 和投影接线归 C、重写默认协议归 D、拼接历史和重建 Answer 归 E。`--lines` 打印每行及分类，便于复核。两次快照都是提交钩子格式化后的代码，不计测试、构建文件和站点。

```powershell
python -X utf8 docs/validation/repair-assistant/measure.py --lines
git diff --numstat 9d735ab 75ea936 -- '*/src/main/*.java'
git diff --shortstat d132dec 75ea936 -- '*/src/main/*.java'
```

## 动作与证据

1. `41059be` 先隔离前轮文档；`9d735ab` 把基线留在独立提交。骨架 3 例失败，补齐后 4 例通过，覆盖修改撤销确认、超时查回执、任务隔离与撤权、SSE 拒绝伪造回执、规范问答引用及历史。
2. `93cb8ec` 窗口外重复轮次触发 `AssertionError: model replay`。提前检查当前代次和轮次，保留追加时的版本校验，`ConversationSupportTest` 15 例通过。预检多一次查询，不保证两个并发首发只执行一个模型调用，不能替代网关幂等。
3. `efa806c` 订票、法律与报修采用任务组合入口。报修旧断言揭示自动历史包装了冲突异常，服务层还原冲突语义后重测。订票 15、任务 10、法律 4、报修 4 例通过。
4. `25aba4a` 对照 MDS 和报修复用证据处理，RAG 35、MDS 35、报修 4 例通过。`e2ba279` 仅替换 SSE 完成结果；外部接入审计原先要求旧映射器存在，改为要求公开 DTO 存在、旧类不存在并继续审计字节码。Web 14、客服 18、报修 4 例通过。
5. `75ea936` 增加过期预约、未确认与伪造版本、过期快照和歧义响应测试。首次仅 7/8，重复 `status` 错误通过。严格拒绝重复键和 `null` 后 8/8。`b8c9584` 增加模块内空结果、权限异常和元数据直接断言，RAG 25、报修 8 例通过。
6. `bf05e51` 更新站点样例和场景。`scripts/render_architecture.py --check`、`scripts/check_docs.py`、`hugo --source site --gc --minify`、`scripts/check_site.py` 通过，24 张 SVG、11 个图示页一致，61 个内容页无失效链接或锚点。

## 质量复核

- 首次全仓构建在报修新增测试的格式校验失败。运行 `mvn -o -pl samples/repair-assistant spring-javaformat:apply` 后，JDK 25 下执行 `mvn -B -ntp -o -T 2 -fae -Djacoco.append=false org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent verify org.jacoco:jacoco-maven-plugin:0.8.14:report`，20 个模块成功。19 份模块测试汇总共 2,732 例，2,711 通过、0 失败、0 错误、21 条件跳过。跳过项为数据库与订票配置 16、私有 DOCX 1、手动导出 1、RuoYi 实服 3；没有沿用前轮外部环境证据。日志 `target/repair-final.log`。
- `python -X utf8 scripts/verify-scenarios.py` 九个场景通过，去重 803 例，其中场景 07 包含报修在内共 105 例。结果 `target/scenario-validation/20261212-223152-e3023f70/result.json`。与全仓测试有重叠，不累加。
- 各批提交前对暂存文件执行 `git diff --cached --check` 和全局 `encoding_guard.py --check-question-runs`。工作树仅当前开发分支及独立维护分支，均保留。

- `crapper.cmd --use-existing-coverage --threshold 10` 和 `dryer.cmd --threshold 0.80` 输入 `git diff --name-only d132dec 75ea936 --diff-filter=ACMR -- '*/src/main/*.java'` 的 20 个文件。使用各模块 JaCoCo 数据，最高 9.1，报修 `RepairKnowledge.ask` 9.0。重复候选仅 `MdsWeb.java:98` 和 `:103`，两个原有登录跳转分别指向 `mds` 和 `assistant`，不是本轮新增重复，不合并认证入口。
- 对报修三个生产类的隔离副本运行 `mutator.cmd --no-coverage --max-workers 4 --test-command 'cmd /c check.cmd' src`，不按覆盖率跳过站点。工具显示 17/17，但工作进程只留下 4 份测试日志，未直接采信。按 `.metrics/mutate` 的 UTF-8 字节位置逐个断言原文、替换并独立 `javac`，将变异类置于 Surefire 类路径最前，用 JUnit Launcher 重跑 8 例。17 个均编译成功并触发测试失败：`Repair` 7、`RepairAssistant` 4、`RepairKnowledge` 6；不是全平台变异覆盖。工作区临时日志 `target/repair-mut/replay.log`，不提交构建产物。
