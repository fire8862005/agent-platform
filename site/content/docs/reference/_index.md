---
title: 术语与源码
description: 通过术语、模块和原始资料找到实现。
weight: 50
---

- [术语速查](/docs/reference/glossary/) — 对齐执行、会话、任务与证据的含义。
- [场景选型全表](/docs/reference/scenario-matrix/) — 依赖、类名、实现入口及支持度。
- [数据库管理](/docs/reference/database/) — PostgreSQL 配置、schema 与本地初始化。
- [结构化提案设计](/docs/reference/proposal-design/) — MDS 业务查询的协议和确定性边界。
- [MDS 能力接入](/docs/reference/mds-capabilities/) — 当前能力、对象标识与固定组合扩展。
- [MDS MCP 部署](/docs/reference/mds-mcp-deployment/) — 最小工具暴露集与目标环境检查。
- [站点维护](/docs/reference/site-maintenance/) — 文档编辑、本地预览与发布。
{.cards}

## 从问题找到源码

| 问题 | 建议阅读 |
| --- | --- |
| Agent 如何声明与执行 | [执行与治理](/docs/architecture/modules/spring-ai/) |
| 工具如何治理 | [执行钩子](/docs/concepts/execution-hooks/)与受管工具 |
| 普通历史如何存储 | [会话与历史](/docs/architecture/modules/conversation/) |
| 如何检索与发布知识 | [知识发布与检索](/docs/architecture/modules/knowledge-pgvector/) |
| 审批与断连后怎样恢复 | [任务状态与审批](/docs/architecture/modules/task-state/) |
| 如何接入外部系统 | [MCP 客户端](/docs/architecture/modules/mcp-client/)与[服务适配](/docs/architecture/modules/mcp-adapter/) |

各篇指南提供代码示例与实现入口，便于按模块继续阅读和实践。
