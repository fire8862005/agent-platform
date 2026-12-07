---
title: "系统架构"
description: "一张总览图与十个模块的独立架构图。"
weight: 20
---

先看一张总览图，再展开需要接入的模块。图中展示运行协作关系，具体编译依赖列在各模块正文中。

![Agent Platform 系统总览](/images/architecture/overview.svg)
{.architecture-light}

![Agent Platform 系统总览](/images/architecture/overview-dark.svg)
{.architecture-dark}

## 抓住一条主线

1. **业务应用准备输入**：认证用户，确定资源权限，提供 Prompt、工具和领域规则。
2. **执行框架组织调用**：固定定义使用 AgentClient，多定义使用 AgentRuntime，执行器统一管理准备、预算、模型和受管工具。
3. **交付公开结果**：应用按需要投影 JSON 或 SSE，知识、会话、任务和 MCP 按场景挂接。

## 模块架构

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

## 接下来读什么

- [分层与模块](/docs/architecture/layers/) — 按职责选择最少的依赖。
- [执行与信任边界](/docs/architecture/request-lifecycle/) — 串起请求、工具、身份与结果。
- [场景快速上手](/docs/reference/scenario-matrix/) — 按业务需求找到运行入口。
{.cards}

> [!IMPORTANT] 业务决策的归属
> 应用负责登录、资源 ACL、审批含义和外部交易规则；框架提供执行、隔离、预算和观测机制。
