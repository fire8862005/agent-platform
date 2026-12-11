---
title: 重点讲解
description: 用具体业务问题讲清框架能做什么、怎样工作，以及需要应用接入的部分。
weight: 40
---

助手怎样查业务系统？能记住多少内容？资料更新后何时生效？断线了还会不会重复执行？这里从这些问题讲起，再带你找到实现入口。

**想先全面了解能力，读[框架能力地图](/docs/reference/enterprise-agent-playbook/)。** 下面六篇分别展开关键机制，每篇先看例子和处理流程，最后再看 API 与接入方式。

- [模型怎样安全地调用业务](/docs/concepts/capability-contracts/) — 从“查设备 EQP-001”到受控查询，缺参时为什么要先问清楚。
- [谁能查，哪些能返回](/docs/concepts/identity/) — 同一句话，不同账号应看到什么；内部字段怎样变成公开结果。
- [怎样接着聊，也能查到旧记录](/docs/concepts/conversations/) — 近期追问、完整历史、并发发问和断线后的结果确认。
- [模型这次能看到什么](/docs/concepts/context-management/) — 记忆、知识、任务事实各放哪里，内容太长时怎样取舍。
- [什么时候检查、保存和记录](/docs/concepts/execution-hooks/) — 哪些步骤必须影响成功，日志怎样旁路记录，任务怎样收尾。
- [怎样依据资料回答，更新怎样生效](/docs/concepts/rag-operations/) — 检索、引用、权限、知识发布与回滚的完整过程。
{.cards}

开发时需要完整代码，可继续查[上下文配置](/docs/reference/context-configuration/)、[执行扩展 API](/docs/reference/execution-hook-api/)和[模块参考](/docs/architecture/)。
