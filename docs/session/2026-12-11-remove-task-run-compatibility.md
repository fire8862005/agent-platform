# 任务运行契约去兼容 · 2026-12-11

## 目标与范围

用户明确框架面向全新接入，之前不合理的设计直接调整。本轮聚焦上一轮尚未提交的 TaskRun、Booking、Legal 改动，采用 ub-mode；中文及批量编辑使用 cn-repo-guardrails。开始时工作区已有大量业务和站点改动，保留这些内容，不清理其他 worktree，不把它们混入自动提交。

## 操作与原因

1. 读取最新站点会话、项目约定和相关 diff，通过 CodeGraph 核对存储与调用关系，界定兼容分支的实际影响面。
2. 先新增单事件摘要测试，实际得到旧摘要与统一批次摘要不一致的断言失败，再修改实现。单事件和多事件使用同一个摘要算法，事件顺序与租约 token 都进入摘要。
3. 合并 TaskRunLeaseStore 到 TaskRunStore；流式编排只保留带实例 ID 与租约时长的构造入口，去掉运行时无租约降级和能力判定。显式生命周期仍是独立的领域操作，不会启动 Agent 或续租定时器。
4. 删除仅接收 Flux 并假定工具已经排空的入口，统一为 stream / resumeInput，要求 ManagedExecution 的事件与 toolsDrained 信号以及业务终止策略。Legal 统一使用 analyzeMaterials 和 AgentStreamExecution。
5. TaskRunCommand、Update 统一携带事件列表，删除单事件构造器、首事件字段伪装和 Lifecycle 单事件重载；TaskRunSnapshot 显式携带租约。同步改造调用方和测试。
6. 删除 task-run-lease-migration.sql、启动时旧表升级和升级测试；租约列及到期索引直接放入 task-state-schema.sql。没有执行已有业务数据库迁移。
7. 更新知识库正文、示例代码和图示数据，清除旧 API 与独立后台收尾描述；在 AGENTS.md 固定全新框架直接修改契约的约定。
8. 新增非法事件协议行为测试，覆盖缺少 Start、重复 Start、空白执行 ID、提前交互及缺少 Complete，确保不能提交或交付成功终态。定向格式化本轮 Java 文件。

## 验证与证据

- JDK 25，受影响应用、Legal 及依赖完整 Maven verify 通过，含格式检查；日志 target/no-compat-verify.log。最终契约再跑 8 个相关测试类及 verify，66 项全部通过、无跳过，日志 target/no-compat-final-verify.log。
- 单事件/批次摘要、原子批次回放、并发输入消费、租约 fencing/续租/恢复、工具排空与取消清理，以及 Booking / Legal 接入均有行为测试。
- crapper 使用 JaCoCo 报告检查 JdbcTaskRunStore 与 TaskRunStreamSupport，threshold 10 通过；最高 requireLease 为 9.5，事件协议 capture 覆盖率 100%、CRAP 9.0。日志 target/no-compat-crap.log。
- dryer threshold 0.8 已运行；报告仅剩领域入口和待处理交互校验的薄委托，实际逻辑已集中到 advance / TaskRunLifecycle，保留各领域方法名。日志 target/no-compat-dry.log。
- mutator 定向执行摘要分支的 3 个变异，全部被测试杀死、无存活；结果保存在 target/no-compat-mutation.log。
- 绘图 24 SVG + 11 图示页面一致；check_docs 检查 119 个 Markdown、58 个站点页面，链接与锚点均有效。Hugo production 构建和 check_site 的 69 份 HTML 检查通过。
- git diff --check 通过。本轮 Java、SQL、AGENTS.md、站点正文、图示数据和本记录共 31 个文件通过全局 encoding_guard.py --check-question-runs；文件清单与复核脚本位于 target/check_contract_delivery.py。

target/ 与 .metrics/ 为本地验证产物。既有未提交改动仍留在原工作区；本轮没有提交或推送。
