# 可读日志与订票最终方案交互

## 操作日志

1. 复核此前日志分级和订票交互改动，确认日志测试失败的原因是测试环境没有配置 Console appender，`CapturedOutput` 无法收到下沉到 `DEBUG` 的结构化事件。
2. 为 demo 测试日志配置 Spring Boot 默认 Console appender，并保留 `quick.start.boot.agentplatform.springai=DEBUG`，使可读日志和诊断日志都可验证。
3. 保留结构化事件在 `DEBUG`，将执行开始、工具准备、工具调用、执行完成和清理失败改为中文可读摘要；失败诊断继续只写错误类型，详细关联字段只写 `DEBUG`。
4. 将订票业务的等待提示改为“当前方案（最终版）”分行摘要，列出出发日期、行程和总预算，再提示用户继续补充/调整；摘要由服务端任务状态生成，不由模型回答拼接。
5. 增加对摘要顺序和自然语言“不需要修改了”场景的行为断言，运行订票服务、日志、诊断、终态和资源边界测试。
6. 运行 Spring Java Format、`encoding_guard` 和 `git diff --check`；格式检查和编码检查通过。
7. 按要求运行 CRAP、Dryer、Mutator。三个工具在当前 Python 环境均因缺少 `tree_sitter_language_pack` 无法分析 Java，未形成有效指标。

## 结果

- `INFO/WARN` 面向运行人员阅读，`DEBUG` 保留 executionId、toolCallId、错误位置和诊断链，避免把机器字段混入主流程日志。
- 订票交互事件的 `InteractionRequested.prompt` 先展示最终方案，再给出继续对话提示；普通模型文本仍作为 `Delta/Complete` 展示。
- 运行时内容格式继续由 `AgentContentFormat` 事件字段决定；订票方案使用 `PLAIN_TEXT`，避免业务摘要被误当作 Markdown。

## 验证

- 相关测试：51 项通过，包括 `BookingAssistantServiceTest`、`AgentToolLoggingTest`、`DiagnosticLoggingTest`、`AgentExecutionTerminalTest`、`RequestContextBoundaryTest` 和 `ExecutionResourceContractTest`。
- Reactor `verify`（跳过测试）通过，Spring Java Format 校验通过。
