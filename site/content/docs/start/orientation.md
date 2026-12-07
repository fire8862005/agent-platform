---
title: 怎样读这本手册
linkTitle: 手册导览
description: 用一条真实请求理解系统，而不是一开始就记住所有模块。
weight: 10
---

## 先走一条小路径 {#small-path}

这本手册记录 Agent Platform 当前已实现的架构与接入方式。第一次接入，只需要理解三个名字：`AgentDefinition` 声明 Agent，`AgentRequest` 描述输入，`AgentClient` 执行固定定义。

> [!TIP] 带着问题阅读
> 先让一个场景工作，再理解它用到的层。HTTP、会话、知识库、持久任务和 MCP 都按需加入。

## 选择入口 {#entry}

| 你正在做什么 | 建议先读 |
| --- | --- |
| 第一次接入 | [快速开始](/docs/start/quickstart/) |
| 想弄清模块关系 | [系统架构](/docs/architecture/) |
| 为业务选择机制 | [九类场景](/docs/scenarios/) |
| 想理解契约与权限 | [能力契约](/docs/concepts/capability-contracts/) |

## 验证分开进行 {#validation}

**确定性测试**验证调用、协议、隔离、失败与恢复；**真实环境联调**验证当前身份与数据权限；**模型效果评测**验证自然语言理解。离线样例通过，不代表生产业务联调已经通过。
