---
title: 场景实践
description: 按业务复杂度选择机制，查看依赖、代码、验收命令与能力边界。
weight: 30
---

从单次问答到受控协作，先解决当前问题。HTTP/SSE、会话与 MCP 可以按需求组合。

> [!TIP] 先选择最少的机制
> 固定查询足够时就使用固定计划。需要长任务、审批或协作时再增加对应机制。

面对企业级 Agent 方案，先看[企业级能力地图](/docs/reference/enterprise-agent-playbook/)：它区分平台已有原语、应用必须承担的业务责任和仍可补强的框架能力。

- [01 · 单轮与结构化](/docs/scenarios/01-basic-structured-multimodal/) — 文本问答、结构化 DTO、原生响应与图片输入。
- [02 · HTTP 与 SSE](/docs/scenarios/02-http-sse-delivery/) — 同步响应、流式事件、错误脱敏与公开投影。
- [03 · 本地与 HTTP 工具](/docs/scenarios/03-local-and-http-tools/) — 受控业务工具、HTTP 接入、参数与权限边界。
- [04 · 多轮与历史](/docs/scenarios/04-conversations-and-history/) — 记忆窗口、持久化历史与主体隔离。
- [05 · RAG 知识问答](/docs/scenarios/05-rag-knowledge-qa/) — 授权检索、引用、上下文治理与可控知识发布。
- [06 · 只读与组合查询](/docs/scenarios/06-readonly-business-query/) — 能力契约、定向查询、固定依赖计划与授权。
- [07 · 任务、审批与恢复](/docs/scenarios/07-task-state-approval-recovery/) — 状态 CAS、人工确认、幂等操作与断连回放。
- [08 · 委派与有界并行](/docs/scenarios/08-multi-agent-delegation/) — 受控交接、父子期限、工具预算与上下文隔离。
- [09 · MCP 客户端与适配](/docs/scenarios/09-mcp-client-and-adapter/) — 可信连接、主体凭据、工具发现与独立业务适配。
{.cards}

## 看懂选型

~~~mermaid
flowchart TD
  S[你要解决什么问题] --> A{需要业务数据或操作吗}
  A -->|不需要| B[01 单轮与结构化]
  A -->|文档知识| C[05 RAG 知识问答]
  A -->|只读业务数据| D[06 只读与组合查询]
  A -->|方法或 HTTP| E[03 本地与 HTTP 工具]
  A -->|长任务与确认| F[07 任务与审批]
  A -->|外部 MCP| G[09 MCP 接入]
  B --> H[按需叠加 02 HTTP/SSE、04 多轮历史、08 受控协作]
  C --> H
  D --> H
  E --> H
  F --> H
  G --> H
~~~

更完整的依赖、类名和实现入口，见[场景选型全表](/docs/reference/scenario-matrix/)。
