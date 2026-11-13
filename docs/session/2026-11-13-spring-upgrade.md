# 2026-11-13 Spring 发行版升级记录

## 范围与版本管理

- 操作对象为 `D:\code\ai\agent-platform`，未修改 Snail AI 或 RuoYi。
- 按 ub-mode 先核实发行记录、验证 API 与行为，再逐项适配。Maven Central 的最新正式版为 Boot 4.1.2 / Spring AI 2.0.2；排除 4.2.0-RC2 / 2.1.0-RC2。Spring AI 2.0.2 发布 POM 本身引用 Boot 4.1.2。
- 升级前提交为 `4d40c7d`；建立本地 annotated tag `baseline/boot-3.5.16-spring-ai-1.1.8`，在 `codex/upgrade-spring-boot-4-spring-ai-2` 实施。master 保持旧基线。
- 平台改用 `0.2.0-SNAPSHOT`，避免本地 Maven 产物覆盖旧 `0.1.0-SNAPSHOT`。仓库没有 remote，不合并 master、不做远程发布。
- 用户确认需要同时维护两条版本线后，建立 `maintenance/boot-3.5` 并检出到 `D:\code\ai\agent-platform-boot3`。旧 worktree 从基线 tag 检出且干净；新版工作区仍在 `D:\code\ai\agent-platform`，升级差异独立保留。

## 操作与决策

1. 读取 ub-mode、编码保护及 CodeGraph 指引，确认仓库状态与模块边界。已有 `.codegraph/`、模块 `.metrics/` 与历史 install 日志保留，不纳入升级提交。
2. 用 Maven Central metadata 选择正式版，读取实际 2.x source JAR 核实工具循环、Options 与 MCP API；临时 Maven settings 写入 ignored target，只用于依赖下载，没有修改机器 Maven 配置。
3. 升级父 POM / AI BOM，所有模块统一平台版本。只在 Maven 进程中选择已有 Corretto 22，保持 Java release 21，没有改系统 JDK。
4. 编译暴露 Options builder、模型构造、MCP 定制接口及自动配置包名变化，按原生新 API 迁移。移除只为旧 OpenAI copy 缺陷存在的 StreamOptionsAdvisor，保留新 options 嵌套可变值的快照隔离。
5. 全量测试暴露普通 ChatModel 不再自动接收工具上下文：托管 Advisor 显式绑定本次可信 ToolContext，同时覆盖未选工具。保留同一执行中的状态槽引用，不引入跨请求共享状态。
6. 保留 `AgentContextSupport` / `TaskAgentSupport` 的组合入口，显式安装 ToolCallingAdvisor，并用内部 Advisor 标记受托管循环约束的上下文装配。业务不管理该内部键。
7. Boot 4 默认 Jackson 3，与原 Jackson 2 JsonNode / Bean 不兼容。平台执行器和状态存储保留 Jackson 2 接口；demo 与 context-rag 显式引入兼容模块。独立 MCP 适配服务迁移到原生 Jackson 3，HTTP JsonNode 使用相应类型，没有全局转换兜底。
8. MCP 身份、取消和错误证据回归暴露传输/自动配置包名与 Security 模块迁移；按新版包名修正。源码核实新版官方 MCP 回调仍可能提前记录原始错误，继续保留已有局部安全错误边界。
9. 清理各模块的 classes、test-classes 和 maven-status 后重新编译全部模块，避免 Maven 增量编译漏掉未改文件。没有执行根 clean，没有删除历史运行产物。
10. RuoYi 样例启动测试暴露 RestClient.Builder 不再随旧 Web starter 提供；依赖它的样例显式引入 restclient starter。未改 RuoYi 权限系统。
11. 持久化会话测试暴露 Spring AI 2 JDBC memory 新增 `sequence_id`；更新新库 DDL，不迁移旧表。保留完整成功轮次提交、并发冲突和回滚测试。
12. 更新当前 README 和接入示例，历史 session / CODE_REVIEW 不回写。补充 Boot 3 接入边界和 Jackson 契约；新版使用 Spring AI 2 新 schema，不提供旧 memory 表迁移。

## 验证

验证日志位于 ignored `target/spring-upgrade/`，前几轮失败日志用于保留上述根因证据，不作为通过结果。

- `fresh-compile-2.log`：清除编译缓存后，14 模块 test-compile 通过。
- 最终 `mvn -o -B -ntp spring-javaformat:apply org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify -Djacoco.destFile=...` 全量通过；14 个模块成功。Surefire 汇总 618 项，0 failure、0 error、3 skipped；3 项为需 `RUOYI_BASE_URL` 的真实服务集成测试，自动跳过。RuoYi 真实系统权限验证未执行。
- Maven CLI 以 Boot 4.1.2 启动 Context RAG fat jar 的 `--sample.mode=help` 冒烟通过。无模型凭据的真实 LLM/Embedding 质量评估未执行。
- JaCoCo 模块指令覆盖率：core 94.1%、demo 94.8%、MCP adapter 97.9%、MCP client 99.5%、Spring AI 98.1%、task-state 96.1%、local tools 100%、remote tools 96.9%、web 100%。这些数值来自本次 JaCoCo agent 独立文件，非历史 `.metrics`。
- 初次 `crapper` 运行发现 `AgentRequestContext.from` 覆盖不足（33.3%，CRAP 12.4）；新增请求上下文优先、ToolContext 回退和缺少上下文拒绝的行为测试后，用全量验证覆盖数据复核为 100% 覆盖、CRAP 5.0，低于 10 阈值。数据来自 `target/spring-upgrade/verification-final.exec`。`dryer` 仅报告 `AgentPreparationResult` 两个相似的 options builder overload，保持两个公开签名，不做无收益抽取。针对 OpenAI options 快照复制运行 4 个实际 mutation，全部 killed（100%）。
- `encoding_guard --check-question-runs` 检查 106 个本次文件，0 缺失、0 编码问题；`git diff --check` 通过。mutator 写入工作区 `.metrics`；既有 CodeGraph、target install 日志、模块 metrics 均保留。
- 仓库无 remote，升级尚未提交或推送；升级分支和基线 tag 均为本地 Git 引用。

## 边界

本次是发行版兼容迁移，不重新评估真实模型的答案质量。HTTP / MCP 集成测试使用本机协议替身和真实 SDK；需要外部 RuoYi、模型服务的联调与质量评测应按各样例环境重新运行。Boot 3 应用继续使用旧线，或通过独立 HTTP/MCP 服务接入新版；不能混装 Boot 4 依赖。
