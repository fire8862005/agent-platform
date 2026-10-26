# Core

这里不放 Spring AI、MCP SDK 或 Web Controller。它定义稳定的企业工具边界：`ToolDefinition` 描述契约，`ToolHandler` 描述执行，`ToolExecutionGateway` 统一做执行前后策略，`EvidenceTrace` 记录程序事实。

真正的权限、租户、Schema、脱敏实现通过 `ToolExecutionPolicy` 注入；默认策略只是学习样例，不代表企业安全实现。
