# Agent 示例覆盖补齐（2026-10-31）

接续 [API 语义修订](2026-10-31-agent-api-contracts.md)。基础文本、工具、SSE、原生响应、RAG、治理和应用接入已有示例；本轮补齐 Runtime 进阶路径，并给出六步推荐阅读顺序。

## 本轮范围

- runtime-examples 新增 coordinator 定义和 CustomerAgentDelegationTool，固定委派 customer，后者只绑定本地客户工具；无需数据库或远程工具服务。
- RuntimeExamplesController 新增原生响应流、同步生命周期和流式生命周期入口。DemoAnswerLifecycle 提供启动、结果、成功、失败、取消、清理的完整实现，示例只记录状态日志。
- configured 会话示例要求显式提供 conversationId 和 memoryConversationId；前者只关联执行，后者决定记忆分区。HTTP 集合连续三次请求演示更换关联仍共享记忆、关联相同但记忆分区不同则隔离。
- 快速指南、demo 能力矩阵、HTTP 集合及根 README 同步更新。定义查询超时、预算和重复订阅等故障边界继续由现有自动测试演示。
- learning 保持单 Agent 完整应用示例；本轮未修改 learning 或 Lingclaw，未修改框架核心 API。

子 Agent 使用原生响应调用，子证据不自动进入父事实证据。coordinator 使用通用策略，父回答仍为 NO_SOURCE；不能将子模型摘要当作已核实的客户事实。

## 验证

- JDK 22，mvn -o -B -ntp -pl agent-platform-demo-app -am verify：204 项通过（demo 189、web 15），JAR 打包及 Java 格式校验成功。日志 target/examples-coverage-verify.log。
- 新增六项测试，复用真实 HTTP 及 Ollama 协议替身，覆盖父子完整工具循环、Runtime 原生流与工具隔离、同步及流式业务生命周期、工具失败清理、缺失记忆 ID 拒绝。既有会话测试调整为验证关联与记忆 ID 独立。
- 全局 encoding_guard --check-question-runs 检查本轮 12 个文件；HTTP 集合额外调用 inspect_file，另检查本轮文件的 git diff --check 和文档本地链接。

本轮无需真实模型、PostgreSQL 或 Open-Meteo。真实模型是否委派和调用工具由模型决定，自动测试使用确定性协议替身。未提交 Git。
