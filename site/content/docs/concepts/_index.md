---
title: 重点讲解
description: 围绕边界与失败路径理解系统中的关键机制。
weight: 40
---

![模型、业务与框架的职责边界](/images/boundaries.svg)

这些机制分别解决不同的问题。先明确决策归属，再挑接入点。

- [能力契约与确定性执行](/docs/concepts/capability-contracts/) — 模型理解意图，代码验证提案，服务端授权执行。
- [身份与结果投影](/docs/concepts/identity/) — 可信主体、下游凭据与公开响应各自的边界。
- [会话与历史](/docs/concepts/conversations/) — 记忆窗口、完整轮次与并发提交。
- [执行钩子](/docs/concepts/execution-hooks/) — 扩展生命周期时保留治理与证据。
- [RAG 运行与发布](/docs/concepts/rag-operations/) — 在线检索、离线发布与超时降级。
- [知识发布与检索模块](/docs/architecture/modules/knowledge-pgvector/) — 独立架构图、暂存、探针、CAS 与权限过滤。
{.cards}
