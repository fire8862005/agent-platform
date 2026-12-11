---
title: "分层与模块"
description: "职责归属、直接依赖与最小接入选择。"
weight: 10
---

## 模块地图

| 层 | 模块 | 负责什么 | 接入时提供什么 |
| --- | --- | --- | --- |
| 业务应用 | app、samples | 登录、领域语义、资源授权、流程装配 | Prompt、工具、DTO、授权与业务规则 |
| 执行与治理 | spring-ai | Agent 定义、Client/Runtime、准备、预算和受管工具 | 模型配置、定义、请求与治理策略 |
| 协议与证据 | core | 执行关联、事件、证据、结构化结果与查询契约 | 领域参数、能力目录、受控 handler |
| 身份与会话 | identity、conversation | OIDC 身份、下游租约、文本轮次和版本提交 | 可信身份、会话归属、保留策略 |
| 知识与状态 | knowledge-pgvector、task-state | 知识版本发布、状态 CAS、持久交互和事件 | 资料权限、状态规则、审批和恢复策略 |
| 交付与连接 | web、mcp-client、mcp-adapter | 公开投影、SSE、外部工具连接和独立适配 | 公开字段、凭据解析、工具上限和 scope |

## 从需求反推依赖

只做固定 Agent 问答，从 `AgentClientFactory.builder(...)` 构建 `AgentClient` 开始；需要按 ID 路由多个助手时，把它们注册为 `AgentClient` Bean 或加入 `AgentRegistry`，再使用 `AgentRuntime`。页面的交付协议不会改变执行边界的职责。

- [单轮与结构化](/docs/scenarios/01-basic-structured-multimodal/) — 最小依赖组合。
- [多轮与历史](/docs/scenarios/04-conversations-and-history/) — 普通记忆与完整历史的区别。
- [任务与恢复](/docs/scenarios/07-task-state-approval-recovery/) — 需要版本、审批和事件回放时再接入。
{.cards}

## 源码导航

~~~filetree {title="按职责读源码"}
- agent-platform/
  - agent-platform-core/                # 共享协议与契约
  - agent-platform-spring-ai/           # 执行与治理
  - agent-platform-identity/            # 可信身份
  - agent-platform-conversation/        # 可选文本历史
  - agent-platform-knowledge-pgvector/  # 可选知识发布
  - agent-platform-task-state/          # 可选持久任务
  - agent-platform-web/                 # HTTP/SSE 投影
  - agent-platform-mcp-client/          # MCP 客户端
  - agent-platform-mcp-adapter/         # 独立 MCP 服务
  - samples/                           # 业务装配示例
~~~

完整依赖以各模块 `pom.xml` 为准，详见[执行与信任边界](/docs/architecture/request-lifecycle/)。
