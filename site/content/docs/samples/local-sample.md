---
title: 本地客户工具：读懂第一个 Tool
description: 从 C1001 客户查询出发，看一个普通 Java 方法怎样被模型发现、申请调用并用于回答。
weight: 10
linkTitle: 本地客户工具
---

> 用户：帮我查一下客户 C1001 的状态。

如果你已经会写客户查询 Service，这篇只增加一件事：让模型知道有一个方法可以查客户。查询本身仍由 Java 执行，事实来自返回 DTO。

本模块是工具库，提供方法和 Spring 配置，需由 Agent 应用装配；它不是独立聊天服务。演示只包含客户 C1001，适合先观察最短的工具链。

## 从一个普通方法开始

打开 [LocalCustomerTool](https://github.com/fire8862005/agent-platform/blob/main/samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local/LocalCustomerTool.java)，先看方法的输入输出：`queryCustomer` 接受 `customerId`，返回 `CustomerSummary(customerId, status, name)`。如果编号不是 C1001，就抛出业务异常。

这里和普通 Service 没有什么不同。查询未知编号失败，就应该沿错误路径处理，而不能让模型补一条客户记录。

## 注解把用途和参数介绍给模型

方法上的 `@Tool` 声明名称与描述，`@ToolParam` 说明客户编号。配置类用 `ToolCallbacks.from(bean)` 创建 Spring AI 原生回调，再通过 `ToolCallbackProvider` 提供给 Agent 定义。

模型看到的是工具的名称、用途和参数结构。当它返回一次查询调用请求，Spring AI 找到已注册回调，执行 `queryCustomer`，把真实 DTO 放回模型上下文，再继续生成回答。

~~~mermaid
flowchart TD
  Q[查询 C1001] --> M[模型提出客户工具调用]
  M --> J[Java 校验并读取演示记录]
  J --> D[CustomerSummary]
  D --> A[模型根据返回值回答]
~~~

工具描述影响模型是否选择这项操作，方法中的校验决定能否执行。当前样例不依赖平台 core，也不定义平台权限码；正式数据权限应由你的业务服务落实。

## 先验证工具，再接模型 {#怎样验证}

在仓库根目录运行，无需外部模型：

~~~powershell
mvn -B -ntp -pl samples/local-sample -am test
~~~

这会验证工具实现和接线。自然语言是否被理解为“查 C1001”，需要接真实模型后另测。可以按[快速开始](/docs/start/quickstart/)启动 demo-app，查看 [DemoRuntimeConfiguration](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/config/DemoRuntimeConfiguration.java)：`customer` 定义绑定客户工具，`assistant` 定义不带这项工具。工具属于哪个定义是显式装配的。

## 换成自己的客户查询

把 C1001 分支替换成现有 Service，先确认客户归属、租户范围和输出字段。只将必要业务参数暴露给模型，身份从服务端取得；记录授权与错误结果，避免把完整客户实体直接交付给用户。

[同目录配置](https://github.com/fire8862005/agent-platform/tree/main/samples/local-sample/src/main/java/quick/start/boot/agentplatform/sample/local)展示了 provider 装配。如果客户系统在另一个服务中，下一篇[HTTP 客户工具](/docs/samples/remote-sample/)会保留相同调用链，只把方法内部换成远程请求。
