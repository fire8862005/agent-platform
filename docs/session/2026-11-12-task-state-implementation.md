# 任务状态与安全执行实施记录

## 目标与验收

按 ub-mode 先验证行为，再实现和整理。目标仓库为 agent-platform；起点 f504a0f，原有未跟踪 `.codegraph/` 和 `target-platform-install.log` 不提交。JDK 使用已有 Corretto 22，Spring AI 保持 1.1.8。

1. 可选任务状态模块：隔离身份、有版本的持久化状态、CAS 更新、每次模型调用重新投影；不与聊天窗口混用。
2. 可选工具边界：调用前检查、输入/输出大小上限和显式结果投影；保持原生回调元数据，不自动重试副作用。
3. 独立订票样例：约束补丁保留未改字段、方案确认与版本绑定、执行前校验、持久化操作键、回执核查与重启恢复。
4. 用行为测试覆盖长对话、跨租户隔离、并发冲突、过期确认、崩溃恢复、未知结果、恶意参数和大结果；生成可重复的验收记录。
5. 完成格式、编码、全量回归、crapper/dryer/mutator 与分阶段提交。框架不接入真实支付或航空服务；不自建通用持久化工作流引擎，不把离线验证当作真实模型评估。

## 操作日志

1. 读取 ub-mode、编码守卫、现行扩展契约和最近实现记录；用 CodeGraph 确认已有 prepare、工具包装和预算检查。新能力采用可选模块及独立样例，保留默认装配。
2. 启动修改前全量基线，日志 `target/task-state-baseline.log`。状态数据、样例数据库与报告只写项目 target 或测试独立临时目录；不访问历史数据仓。
3. 全量修改前 verify 通过。TaskStateStore 红灯为 4 用例中 2 失败、1 错误；实现所有者隔离、持久化 JSON 和单语句 CAS 后通过。TaskStateAdvisor 的 3 个行为用例在空实现上失败，接入原生工具循环后通过，覆盖同步/流式、状态刷新与旧投影移除、100 轮历史淘汰及预算检查。
4. GuardedToolCallback 的 3 用例先全部红灯，再实现调用前授权、字符上限及结果投影；不改变默认装配。追加编码往返回归测试复现数据库被不可恢复 JSON 污染的问题，改为写入前校验。当前新机制 11 用例通过，日志 `target/task-mechanisms-green.log`。
5. 首笔提交 99e9ce7 完成可选模块。订票服务 6 个用例先红后绿；独立下游恢复 4 用例先红后绿。Runtime 集成复现后置 Advisor 改 options 不能传回原生工具执行上下文的问题，改为请求/订阅独立的 TaskStateSlot，工具读取本轮所见版本；同步/流式回调断言与 Runtime 一起转绿，日志 `target/booking-integration-green.log`。样例使用独立任务/下游文件库，未知回执只查询，不自动重送。
6. 增加总预算恰好相等、超出一分钱、过去日期、各字段单独补丁和非法状态输入验收；请求状态引用改为持有通配快照，避免 unchecked 泛型转换。补充简单/一般/复杂接入路线和状态恢复边界；修正预算文档对默认工具大小限制的误述。
7. 使用 JaCoCo 共享执行数据运行全量验证；crapper 识别的方法最高 CRAP 约 8.1，小于 10；dryer 在 0.8 阈值无重复候选。mutator 对 GuardedToolCallback 6 个、JdbcTaskStateStore 4 个、BookingService 10 个选定变异全部 KILLED，原源码未被替换；覆盖大小边界、CAS、确认、预算、日期和版本判断。日志为 `target/task-state-{crapper,dryer,mutation-boundary,mutation-store,mutation-booking}.log`。变异分数只指这些选定位置，不代表全仓库所有语义。
8. 最终全量 verify 通过，共 568 用例，0 失败、0 错误，3 个需要外部环境的 RuoYi 联调用例按条件跳过，见 `target/task-state-final-verify.log`。先安装本地模块，再按 README 命令执行 BookingDemo 两次；状态均为 BOOKED，orderId、operationKey、version 完全一致，第二次没有重新提交。汇总在 `target/booking-acceptance.json`，演示日志为 `target/booking-demo-{first,restart}.log`。
9. 对本轮 33 个文件运行全局 encoding_guard 的 `--check-question-runs`，全部通过；提交钩子再次检查暂存文件编码和 Java 格式。质量工具生成的 `.metrics/` 已移动到 `target/task-state-quality/metrics/`，空变异工作目录已清理；保留验收日志和两个演示数据库供复核。原有 `.codegraph/`、`target-platform-install.log` 不提交，不创建额外 worktree。
10. 本地按顺序提交：99e9ce7（状态存储与工具边界）、d1c3202（修复原生循环状态传递）、6ece37c（订票样例及验收）；最后补齐接入文档与本记录。仓库没有 remote，未执行 push。

## 验证结论与限制

关键任务约束由数据库和代码保证，不依赖模型回看窗口；请求版本、人工确认、报价和预算在副作用前校验。跨系统结果不明确时保持 SUBMITTING/UNCERTAIN，用持久化操作键查回执，不自动重放下单。

本次实际运行的是确定性 ChatModel + 原生 Spring AI Runtime/工具循环 + 独立 H2 文件数据库。未联调真实模型、航空服务、支付、生产数据库或向量库；未实现通用持久化工作流引擎、分布式全局配额或自动槽位抽取。真实业务接入项与简单/一般/复杂路线见 `docs/agent-capabilities.md`。
