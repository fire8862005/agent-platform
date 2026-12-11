---
title: Agent Platform 手册
description: 先了解能解决哪些业务问题，再按场景阅读讲解、样例和接入代码。
weight: 10
type: docs
outputs: [HTML, RSS, print, markdown, LLMSFULL]
---

Agent Platform 帮你把自然语言入口接到现有业务：可以问资料、查系统、连续追问，也可以在确认或审批后继续任务。模型负责理解与生成，业务程序负责数据、权限和实际动作。

**业务使用者先读[框架能力地图](/docs/reference/enterprise-agent-playbook/)，再选[重点讲解](/docs/concepts/)。** 开发者可以从入门和快速开始接入。

- [框架能力地图](/docs/reference/enterprise-agent-playbook/) — 用业务问题快速了解当前能力，以及接入时需要提供什么。
- [重点讲解](/docs/concepts/) — 用设备查询、客服追问和订票确认，解释关键机制与失败处理。
- [Agent 开发入门](/docs/start/agent-development/) — 把模型、工具、RAG 对应到熟悉的 Spring Boot 分层。
- [快速开始](/docs/start/quickstart/) — 准备环境，运行离线验证，完成最小接入。
- [业务助手与样例](/docs/samples/) — 从天气教学、客服、法律到 MDS，看完整业务流程和运行方式。
- [场景实践](/docs/scenarios/) — 九类场景的依赖、代码、验收和边界。
- [系统架构](/docs/architecture/) — 需要接入哪些模块，它们怎样协作。
- [术语与参考](/docs/reference/) — 查 API、配置、数据库和源码。
{.cards}

> [!NOTE] 当前基线
> Java 25 · Spring Boot 4.1.2 · Spring AI 2.0.2 · Jackson 3。指南基于当前实现；离线验证、真实环境联调和模型效果分别验收。
