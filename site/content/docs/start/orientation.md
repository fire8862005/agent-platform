---
title: 怎样读这本手册
linkTitle: 手册导览
description: 按业务理解、开发接入和技术查阅三种需要找到入口。
weight: 10
---

## 先走一条小路径 {#small-path}

业务使用者先看[能力地图](/docs/reference/enterprise-agent-playbook/)，了解问资料、查系统、连续追问和审批任务分别需要什么。然后选一篇[重点讲解](/docs/concepts/)，用具体例子理解流程。

开发者从[Agent 开发入门](/docs/start/agent-development/)开始，把模型与工具对应到熟悉的后端分层。第一次接入只需认识三个名字：`AgentClientFactory` 组合构建助手，`AgentRequest` 描述输入，`AgentClient` 执行请求。

## 选择入口 {#entry}

| 你正在做什么 | 建议先读 |
| --- | --- |
| 判断框架能否满足业务需求 | [框架能力地图](/docs/reference/enterprise-agent-playbook/) |
| 想听懂记忆、权限、知识库和任务机制 | [重点讲解](/docs/concepts/) |
| 熟悉 Spring Boot，初次开发 Agent | [Agent 开发入门](/docs/start/agent-development/) |
| 想看客服、法律或 MDS 的完整流程 | [业务助手与样例](/docs/samples/) |
| 准备第一次接入并运行 | [快速开始](/docs/start/quickstart/) |
| 按需要选择实现方式 | [九类场景](/docs/scenarios/) |
| 查模块关系、配置和源码 | [系统架构](/docs/architecture/)、[参考资料](/docs/reference/) |

## 验证分开进行 {#validation}

确定性测试检查程序怎样调用、保存和处理失败；真实环境联调检查账号、接口与数据权限；模型评测检查自然语言有没有被正确理解。三者各回答一个问题，离线样例跑通后还要继续验证实际业务。
