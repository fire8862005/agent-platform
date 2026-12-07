---
title: "既有 HTTP 系统接入样例"
weight: 60
---

`RemoteCustomerClient` 是 Agent 端的 `@Tool` HTTP 适配器，复用 Spring AI 原生回调与 provider；原业务系统不需要 Spring AI 或 MCP。

`RemoteToolConfiguration` 使用 Boot 的 RestClient.Builder 和 `RemoteToolProperties` 装配连接、读取超时及地址。适配器检查空客户编号与响应客户标识；这只是业务响应校验样例，不是通用 Schema 校验。

先运行 `python scripts/legacy-server.py`，默认地址为 http://127.0.0.1:19090，只提供 C1001 演示数据。真实下游凭据、租户隔离、权限及脱敏由应用和业务系统落实；此样例不是 MCP 服务。
