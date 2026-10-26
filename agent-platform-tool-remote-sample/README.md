# Remote Tool Sample

`RemoteCustomerClient` 模拟既有系统 HTTP 客户端。真实 MCP 接入时，可以在这一层增加 MCP Client Adapter，把远程工具的 input/output schema 转换成 core 的 `ToolDefinition` 和 `ToolHandler`。

从项目根目录执行 `python scripts/legacy-server.py` 启动独立 HTTP 样例。只支持 `C1001`，返回数据明确标记为演示数据。客户端设置连接和读取超时，并拒绝空响应或客户编号不匹配的结果。该样例不是 MCP Server。
