---
title: 模块架构
description: 每个模块独立展开主流程、配套接口、依赖与接入边界。
weight: 15
---

从总览定位职责，再选择需要接入的模块。每页提供独立架构图、直接依赖和运行入口。

- [核心契约](/docs/architecture/modules/core/) — 用纯 Java 契约连接执行、证据和受控查询，为上层模块提供共同语言。
- [可信身份](/docs/architecture/modules/identity/) — 从可信 OIDC 登录态建立业务身份，并按浏览器会话隔离下游会话租约。
- [执行与治理](/docs/architecture/modules/spring-ai/) — 把 Agent 定义、请求准备、模型调用、受管工具和生命周期组织在同一执行边界内。
- [会话与历史](/docs/architecture/modules/conversation/) — 以完整文本轮次管理会话历史，提供版本提交和流式终态暂存能力。
- [任务状态与审批](/docs/architecture/modules/task-state/) — 持久化任务状态、人工交互与事件，并用 CAS、幂等键和回执约束外部操作。
- [知识发布与检索](/docs/architecture/modules/knowledge-pgvector/) — 用不可变知识版本、发布 CAS 与租户/主体过滤，管理 PostgreSQL 中的知识快照。
- [HTTP 与 SSE 交付](/docs/architecture/modules/web/) — 将已有执行结果与事件流转换为公开 HTTP/SSE 负载，集中处理错误、心跳和任务游标。
- [MCP 客户端](/docs/architecture/modules/mcp-client/) — 在每次 Agent 执行中建立隔离的 MCP 连接，发现并筛选工具，结束后回收资源。
- [MCP 服务适配](/docs/architecture/modules/mcp-adapter/) — 作为独立业务 MCP 服务的认证与凭据委托边界，把固定业务 API 提供给 Agent。
- [示例应用装配](/docs/architecture/modules/app/) — 用可运行的 Spring Boot 应用展示执行、工具、RAG、SSE 和任务能力如何组合。
{.cards}
