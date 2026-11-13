# 2026-11-13 双版本功能核查与新版兼容清理

## 范围与核查方法

- 新版：`D:\code\ai\agent-platform`，`codex/upgrade-spring-boot-4-spring-ai-2`，Boot 4.1.2 / Spring AI 2.0.2 / 平台 0.2.0-SNAPSHOT。
- 旧版：`D:\code\ai\agent-platform-boot3`，`maintenance/boot-3.5`，Boot 3.5.16 / Spring AI 1.1.8 / 平台 0.1.0-SNAPSHOT。
- 两个分支的共同提交都是 `4d40c7d`。新版迁移改动尚在工作区，不能仅用分支之间的 commit diff 判断功能差异；本次直接对照旧版 worktree 与新版文件。
- 按 ub-mode 核实文件及测试清单，定向审阅生产代码迁移差异，运行两线的 Maven verify。CodeGraph 辅助核对执行器、证据装饰器和 JDBC 状态存储的影响面；索引提示过期的文件以当前源码为准。
- 文件清单无旧版文件缺失；旧版 178 个生产 Java 文件中，138 个完全相同，40 个涉及新 API、JSON 类型或版本行为适配。文件数量相同与测试通过只是证据之一，不等于真实模型输出逐字相同。

## 功能对照

| 能力 | 旧线 | 新线 | 迁移判断 |
| --- | --- | --- | --- |
| Agent 定义、注册替换删除、路由、同步/流式/结构化输出 | 保留 | 保留 | 业务入口一致，底层原生类型需重新编译 |
| 请求准备、快照隔离、工具选择与可信 ToolContext | 保留 | 保留 | 新版按 builder 构造 options；平台显式绑定本次请求上下文并维持快照隔离 |
| 期限、取消、委派、并行调用、作用域预算 | 保留 | 保留 | 执行治理机制保留 |
| 对话记忆、上下文来源、状态投影、分段预算 | 保留 | 保留 | ToolCallingAdvisor 替代旧 API；补充默认循环逐轮预算回归 |
| RAG、检索证据、工具证据与交付策略 | 保留 | 保留 | 检索正文和证据仍由业务显式映射 |
| JDBC 状态、CAS、补丁校验、确认和外部操作恢复 | 保留 | 保留 | 新线统一 Jackson 3；存储表和领域规则未变 |
| MCP 身份、委托、凭据隔离、错误隔离和取消 | 保留 | 保留 | 使用新 SDK 与 Boot 4 原生模块 |
| 订票、法律、context-rag 和 RuoYi 适配样例 | 保留 | 保留 | 使用协议替身/嵌入式数据库验证，不代表外部服务已联调 |

旧测试中两处方法改名，分别对应 Spring AI 2 移除的 `toolNames` 和 `internalToolExecutionEnabled`。`ToolCallAdvisor` 本身仍存在但已弃用，代码改用推荐的 `ToolCallingAdvisor`。保留多模态拒绝、输出预算拒绝、显式工具循环逐轮预算测试，并新增默认工具循环的同步/流式预算测试。ChatClient 的默认工具 Advisor 仅在未关闭自动注册且链中没有 `ToolAdvisor` 时添加。没有为旧字段构造模拟兼容 API。

## 发现与修正

1. 初始升级保留 Jackson 2 造成了额外接入要求。先新增只导入 Boot 4 JacksonAutoConfiguration 的测试，确认 Jackson 3 Bean 存在而 AgentRequestExecutor 缺失；失败日志 `target/spring-upgrade/native-jackson-red.log` 保留根因。
2. 新版执行器、证据解析、JDBC 状态、样例和测试统一到 Jackson 3，删除显式 Jackson 2 databind、boot-jackson2、jsr310 依赖。原补丁工具的严格字段与尾随内容校验用新 mapper builder 显式保留。Jackson 3 mapper 不可变，JDBC 存储可直接持有实例，不再 copy。
3. 使用 Boot 4 推荐的 `spring-boot-starter-webmvc` 和 `spring-boot-starter-security-oauth2-resource-server`，替换发布 POM 已标记弃用的旧名称。
4. 继续保留必要机制：OpenAI 嵌套可变值快照隔离、每次请求 ToolContext 绑定、托管工具循环标记、MCP 错误/凭据隔离。它们维护当前版本的真实契约，不是兼容旧版的分支。
5. 同步 README、API 快速上手、任务状态和升级指南；修正指南中重复创建已存在维护分支的命令。初始升级 session 保留历史决策，当前结论以本文为准。

## 验证与边界

- 首次直接运行旧线 verify 被 JDK 17 检查拒绝；随后仅在进程内指定已有 Corretto 22，保持 release 21。旧线 14 模块 verify 通过，617 项，0 失败、0 错误、3 跳过；旧线源码保持干净。
- 最终新版 `mvn -s target/spring-upgrade/settings.xml -B -ntp spring-javaformat:apply org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 通过，14 模块成功。Surefire 为 624 项，0 失败、0 错误、3 跳过。
- `ContextBudgetTest` 新增默认工具循环的同步/流式用例；`AgentAutoConfigurationTest` 验证只用 Boot 4 Jackson 自动配置即可创建默认执行器。订票、法律、RAG、MCP 与适配样例均通过。
- `encoding_guard --check-question-runs` 检查 142 个变更文件，0 缺失、0 编码问题；`git diff --check` 通过。CodeGraph impact 查询运行，但 CLI 不支持 `--depth` 参数；随后用不带该参数的查询核对调用关系。`dryer` 对重点实现未发现相似度达到 0.8 的重复代码。
- 审阅 Apache/Maven 发布的 Boot 4.1.2 starter POM 后，确认旧 `spring-boot-starter-web` 与 `spring-boot-starter-oauth2-resource-server` 已标为 deprecated；新版分别改用 `spring-boot-starter-webmvc` 与 `spring-boot-starter-security-oauth2-resource-server`，Maven Central 解析及全量构建通过。
- 初始升级记录中“执行器和任务状态保留 Jackson 2”是升级阶段决策，后被本轮新旧并行核查修正。当前新版不再依赖 Jackson 2 databind/Boot compatibility 模块；旧线仍独立使用 Jackson 2。旧 JSON 历史数据和调用方序列化行为仍须按业务 DTO 做迁移验证。
- 新版按 Spring AI 2 schema 使用新数据库，不承诺兼容旧版 JDBC memory 表，也不提供旧表数据迁移。只有应用选择跨版本复用自己的历史 JSON 数据时，才需验证自定义 Jackson 模块、注解、日期/数字序列化；两版独立存储时无需因此做数据迁移。
- 需要 `RUOYI_BASE_URL` 的 3 项外部集成测试跳过；真实模型/Embedding 质量、真实 RuoYi 权限系统联调未执行。
- 修改前的文件副本、核查脚本、清单和验证日志保存在 ignored `target/spring-upgrade/`；未删除既有未跟踪产物、未修改 Snail AI/RuoYi、未切换或覆盖旧线源码。
