---
title: HTTP 客户工具：接上已有服务
description: 把本地客户查询换成 RestClient，观察 Agent 如何调用已有 HTTP API，而不改变原服务的职责。
weight: 15
linkTitle: HTTP 客户工具
---

客户系统已经提供了 `GET /customers/{id}`，用户却希望直接说“查一下客户 C1001”。你可以在 Agent 一侧增加一个适配器，让原系统继续运行自己的 HTTP 接口。

这篇承接[本地工具](/docs/samples/local-sample/)：模型仍然提出客户编号，Java 回调仍然返回摘要，只是数据改从另一个服务取得。本模块是工具适配库，不是独立 Agent 应用，也不使用 MCP。

## 先确认原接口可以访问

仓库提供了一个模拟既有系统的 Python 服务。在一个终端启动：

~~~powershell
python scripts/legacy-server.py
~~~

在另一个终端请求唯一演示客户：

~~~powershell
curl.exe http://127.0.0.1:19090/customers/C1001
~~~

你应看到包含 `customerId`、`status`、`name` 和来源字段的 JSON。先直接验证下游，后面遇到失败时就能分清是接口不可用，还是模型没有正确选择工具。

## 让回调调用这个接口

[RemoteCustomerClient](https://github.com/fire8862005/agent-platform/blob/main/samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote/RemoteCustomerClient.java) 的 `query(customerId)` 是带 Tool 注解的普通方法。它检查编号非空，再用 `RestClient` 请求固定路径，最后核对响应非空、返回的客户标识与请求一致。

这一步很容易被忽略：HTTP 200 不意味着返回了正确客户。适配器要按业务契约检查响应，之后才把它作为工具结果放回模型。当前检查是客户接口的示例规则，不是通用 Schema 校验器。

连接由 `RemoteToolConfiguration` 装配，复用 Boot 的 `RestClient.Builder`；`RemoteToolProperties` 提供地址及连接、读取超时。模型只接触业务参数，目标地址和凭据由服务端管理。

## 把它放回完整调用链

~~~mermaid
flowchart TD
  M[模型提出 customerId] --> T[RemoteCustomerClient]
  T --> H[固定 HTTP 客户接口]
  H --> V[检查状态与返回标识]
  V --> R[工具结果进入模型]
  R --> A[生成客户摘要]
~~~

原业务服务无需引入 Spring AI 或 MCP，也不必改变自己的权限机制。Agent 侧负责自然语言和工具执行，下游仍负责当前调用者能读哪些数据。

先验证适配器模块：

~~~powershell
mvn -B -ntp -pl samples/remote-sample -am test
~~~

curl 验证模拟下游，模块测试验证接线；完整自然语言路径需要在装配该工具的 Agent 应用中继续验证。演示只有 C1001，未知编号会失败，不能将本地成功当作正式接口权限已经接通。

## 接正式系统时，再补业务约束

将 base URL、凭据和 DTO 对接到真实系统，保留状态与标识检查，再落实租户过滤、脱敏、错误投影和限流。不要让用户原话或工具参数接收任意 URL、认证头或查询语句。

源码与配置集中在[远程样例目录](https://github.com/fire8862005/agent-platform/tree/main/samples/remote-sample/src/main/java/quick/start/boot/agentplatform/sample/remote)。如果后续需要让多个 Agent 通过统一协议发现这项工具，再进入[RuoYi MCP 适配](/docs/samples/ruoyi-mcp-adapter/)，了解独立适配服务的部署和身份桥接。
