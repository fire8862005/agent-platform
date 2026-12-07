---
title: "本地工具样例"
weight: 50
---

`LocalCustomerTool` 使用 Spring AI `@Tool`、`@ToolParam`，配置类通过 `ToolCallbacks.from(bean)` 创建原生 `ToolCallbackProvider`。不依赖平台 core，不定义平台权限码。

只提供 C1001 演示数据；未知客户由样例业务方法拒绝。真实接入时通过业务服务执行数据权限、租户范围与字段筛选，不能由模型声称已授权。
