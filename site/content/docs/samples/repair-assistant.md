---
title: 设备报修：把规范问答和工单提交分开
description: 从一次黑屏报修看设备授权、任务历史、带引用的规范问答和工单回执。
weight: 51
linkTitle: 设备报修
---

> 用户：电脑黑屏，能来 A1 看一下吗？按公司规范应该先联系谁？

第一句话可能产生工单，第二句只需查手册。应用调用 `chat` 收集故障、地点和预约时间，调用 `ask` 查规范。两条路径可以读同一任务的历史，但问答助手拿不到提交工具。样例提供 Java 服务和离线测试，不含自动意图路由、登录或真实工单接口。

## 先跑一遍

在仓库根目录执行下面的命令。首次运行需要下载依赖，之后可以加 `-o`。不需要模型密钥或外部数据库。

~~~shell
mvn -pl samples/repair-assistant -am -Dtest=RepairAssistantTest -Dsurefire.failIfNoSpecifiedTests=false test
~~~

从 [RepairAssistantTest](https://github.com/fire8862005/agent-platform/blob/main/samples/repair-assistant/src/test/java/com/example/repair/RepairAssistantTest.java) 的 `changesInvalidateApprovalAndTimeoutNeverReplays` 开始。测试用预设的模型消息触发真实工具循环，任务与会话分别写入 H2。第一次提交模拟超时，重建服务后查到 `IT-123`，下游只收到一次提交。它验证执行流程，不评价真实模型能否正确理解用户。

## 谁能确认和提交

下图中只有用户操作能确认当前版本。模型能请求提交，不能指定提交人、版本或确认结果。

~~~mermaid
flowchart TD
    A[核对设备权限并打开任务] --> B[补齐故障、地点和预约]
    B --> C[用户确认当前版本]
    C -->|修改内容| B
    C -->|提交| D[复核授权、有效期和版本并占位]
    D --> E[下游创建工单]
    E -->|超时| F[按原操作键查回执]
    E -->|成功| G[展示可信工单号]
    F -->|查到成功| G
    A --> H[检索授权手册并核验正文引用]
~~~

1. `open(owner, chat, device)` 校验设备权限。`owner` 来自认证后的租户、主体和业务任务，不能照收模型或客户端给出的身份。相同聊天标识下的不同任务看不到彼此的历史。
2. `chat` 允许 `amend_repair` 修改三个字段。信息不完整或预约时间已过，`confirm(owner, version)` 会拒绝。确认后改地点要重新确认；不要把确认方法注册成模型工具。
3. `submit_repair` 只收 `{}`。业务重新检查设备权限，执行器校验确认版本和有效期，再用条件更新抢占提交权。下游超时后状态为 `UNCERTAIN`，`progress` 只查原操作键，不会再次下单。
4. `stream` 过滤未经审核的增量文本。成功终态只给允许的引导语与重新读取的进度，模型写出的“已创建工单”不能作为回执。断连不等于下游撤单，应查询进度。

## 哪些内容可以写入历史

[RepairAssistant](https://github.com/fire8862005/agent-platform/blob/main/samples/repair-assistant/src/main/java/com/example/repair/RepairAssistant.java) 用 `TaskAgentSupport.historyId(owner, chat)` 创建会话键，`tasks.persistentRequest(owner, chat, turn, text)` 发起任务对话。自动历史只接受审核过的引导语。已提交的轮次重试会冲突；两个并发首发仍可能都进入模型，不能把历史判重当成下游幂等。

[RepairKnowledge](https://github.com/fire8862005/agent-platform/blob/main/samples/repair-assistant/src/main/java/com/example/repair/RepairKnowledge.java) 先检索授权手册，过滤后为空就不调用模型。应用解码 JSON 后仅核验 `answer` 正文，返回实际引用的公开文档 ID。无依据拒答不写历史，未知状态、重复字段或非法引用使本轮失败。只有通过核验的正文会由 `ConversationSupport.execute` 提交。

接入真实系统时，应用要提供可信身份、设备授权、可按操作键幂等提交和查回执的网关、授权检索及数据库。对照[任务确认与恢复](/docs/scenarios/07-task-state-approval-recovery/)和[知识问答](/docs/scenarios/05-rag-knowledge-qa/)选择所需能力。
