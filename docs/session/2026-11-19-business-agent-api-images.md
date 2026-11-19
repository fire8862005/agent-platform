# 业务 Agent API 续做：图片输入与交付追踪

1. 查阅现行方案、前一轮验收与请求组装路径；把普通调用、任务身份/记忆、直接/提议补丁、持久流的公开入口和行为测试集中索引到方案的“交付追踪”。保留旧设计问题作为历史基线。
2. 对比候补功能，选择与副作用和持久化无关的 PNG/JPEG 字节接入。两阶段审批仍缺多存储崩溃恢复；自动格式修复仍缺无副作用边界及共享预算验收。没有通过绕开安全条件扩大候补范围。
3. 先加调用者行为测试：旧 API 缺少 `withImage(...)`；补上独立的字节校验与快照后，组装未接线时定向测试仍复现模型收到零张图片。将附图安排在原生配置及准备结果之后，避免覆盖最终文本或被准备阶段清空。
4. 验证普通同步、重复流式订阅、图片格式与容量限制、纯文本估算器拒绝、任务状态投影及记忆键保留。预算夹具显式配置 `maxTokens` 后，`AgentRequestImageTest` 5 项、`TaskAgentSupportRequestTest` 2 项均通过。测试使用确定性 `ChatModel`，未调用真实视觉 provider。
5. 更新 Quickstart 与能力边界：普通 Agent 和任务 Agent 共用单个便捷入口；上传、授权、并发及 provider 限制仍归应用。未增加通用媒体上传和自动重试。
6. 尝试 `crapper --use-existing-coverage --threshold 10`、`dryer --threshold 0.8` 和 `mutator --scan`，均因 Tree-sitter Java grammar manifest 下载连接被拒而无有效结果。
7. 用 Corretto 22 运行 `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify`，14 个 reactor 模块均 `BUILD SUCCESS`。本轮 9 个文件通过 UTF-8 检查，文档内本地链接和 Git 差异检查通过；未验证可执行包重打包。独立图片 API 与核心测试提交为 `8cb3330`；方案、接入文档与任务侧验收保留在现有工作区，没有配置 Git 远端。
