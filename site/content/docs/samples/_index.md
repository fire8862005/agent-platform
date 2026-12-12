---
title: Agent 与样例
description: 从一个用户问题出发，读懂助手如何查数据、用资料、记住业务状态并执行任务。
weight: 25
linkTitle: Agent 与样例
no_list: true
---

一个聊天窗口背后，可能只是一次客户查询，也可能是一段需要补材料、等确认、查回执的业务流程。这里从具体的用户问题讲起，再带你找到 Spring Boot 中承接它的服务、工具和数据。

第一次接触 Agent，建议先读[开发入门](/docs/start/agent-development/)。接着从客服开始：它可以离线运行，业务也容易理解，不必先准备认证系统或向量数据库。

## 从一次查询开始

“查天气”“查客户”看起来只是换了一种问法，真正增加的是一步自然语言理解：模型提出参数，Java 服务校验并查询，实际返回值再成为回答的依据。先走通这条短路径，就能看懂工具调用。

- [天气助手：模型怎样调用业务方法](/docs/samples/weather-agent/)

  用“上海明天要带伞吗”贯穿参数、工具与天气数据。教学设计，仓库暂无天气实现。

- [本地客户工具：读懂第一个 Tool](/docs/samples/local-sample/)

  从 C1001 客户摘要入手，看普通 Java 方法如何进入模型的调用链。

- [HTTP 客户工具：接上已有服务](/docs/samples/remote-sample/)

  把本地方法换成 RestClient，原业务系统继续提供自己的 HTTP API。
{.cards}

## 当回答需要资料和业务上下文

用户接着会追问“签收十天还能退吗”“这份案件材料还缺什么”。助手此时既要找到资料，也要分清用户说过的话、系统保存的事实和本轮检索结果。客服先讲资料怎样进入回答，法律再增加案件状态，MDS 则把自然语言接到现有企业系统。

- [客服助手：先查政策，再回答](/docs/samples/customer-support-agent/)

  从一条退款问题开始，对照固定 RAG 与按需查手册；可运行离线 Demo。

- [法律助手：围绕一个案件持续分析](/docs/samples/legal-agent/)

  把案件事实、法规依据和人工审阅串起来；提供服务组件与测试。

- [MDS Assistant：查询现有业务系统](/docs/samples/mds-assistant/)

  从设备查询走到连续追问和文档问答，理解能力契约、上下文预算、RAG 与知识发布；独立 Web 应用。
{.cards}

## 从回答问题走向持续办事

解释政策与执行退款之间，还隔着确认、并发和重复提交。订票样例专门展开这些问题。需要重启后续聊、管理文档版本或通过 MCP 接入远程工具时，再进入另外两篇。

- [订票助手：确认之后怎样可靠提交](/docs/samples/booking-agent/)

  约束、报价、人工确认与回执恢复；使用本地航空模拟器。

- [设备报修：把规范问答和工单提交分开](/docs/samples/repair-assistant/)

  用同一设备任务追问规范、修改预约、确认提交，超时只查回执。可离线运行。

- [Context RAG：让历史和知识持续可用](/docs/samples/context-rag/)

  按命令行实验观察持久会话、知识发布与子 Agent 交接。

- [RuoYi MCP：把工具交给其他 Agent](/docs/samples/ruoyi-mcp-adapter/)

  分清 Agent、适配服务与原系统，接通当前用户有权访问的部门查询。
{.cards}

每篇的运行部分会说明需要准备什么、应该看到什么。离线 Demo 使用预设模型，适合观察调用过程；换成真实模型后，还要检验它是否理解了用户。MDS 提供了单独的[语义评测指南](/docs/samples/mds-assistant-evals/)。如果你已经确定技术需求，可以直接到[九类场景](/docs/scenarios/)查依赖、API 和验收方式。
