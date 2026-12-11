---
title: "核心契约"
description: "用纯 Java 契约连接执行、证据和受控查询，为上层模块提供共同语言。"
weight: 10
---

![核心契约架构](/images/architecture/core.svg)
{.architecture-light}

![核心契约架构](/images/architecture/core-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

以 Planner 查询入口为例，目录描述能力并绑定本次候选集。执行器先校验，再调用应用提供的凭据回调；身份认证与业务授权由应用负责。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  P[结构化查询提案] --> C{属于本轮候选集？}
  C -->|否| E[拒绝，不取凭据]
  C -->|是| V{Schema 与领域约束通过？}
  V -->|否| E
  V -->|是| A[应用授权并提供凭据]
  A --> H[调用固定只读 handler]
  H --> R[投影 AgentQueryResult]
  H -->|下游拒绝或异常| F[按契约失败]
~~~

### 调用时序：组件怎样交接

图示 PlannerBusinessQueryExecutor 路径；显式 scope 的入口使用 ScopedBusinessQueryExecutor，固定组合读取使用 BusinessQueryPlanExecutor，不要求每条请求依次经过三个执行器。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 应用
  participant E as Planner 执行器
  participant V as 目录校验
  participant C as 凭据回调
  participant H as 固定 handler
  A->>E: Plan + RenderedCandidates
  E->>V: 候选能力、Schema、领域约束
  alt 校验失败
    V-->>A: 拒绝，不调用 credential
  else 校验通过
    E->>C: 请求本次凭据
    C-->>E: 应用授权后的凭据
    E->>H: 已验证参数与凭据
    H-->>E: 查询投影或异常
    E-->>A: AgentQueryResult
  end
~~~

读图重点是“先验证，再取凭据”。模型不自由拼接 SQL 或任意 URL；组合计划的关联关系、读取上限和失败语义由业务契约确定。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **注册能力与参数**：声明能力、Schema 与领域约束，入口为 `BusinessQueryCatalog`。
2. **限制可执行范围**：校验 scope，再执行受控查询，入口为 `ScopedBusinessQueryExecutor`。
3. **组合固定依赖**：沿真实关联键按计划顺序读取，入口为 `BusinessQueryPlanExecutor`。

## 应用需要提供

- 能力定义、参数 Schema、领域约束与只读 handler。
- 可信调用上下文、执行元数据和明确的执行 scope。

## 能力边界

领域授权、HTTP 与模型接入由上层实现；事件成功不等于业务事实正确。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-core`。

| 依赖 | 类型 |
| --- | --- |
| 无生产依赖 | 纯 Java 核心 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [BusinessQueryCatalog](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryCatalog.java) | 注册能力与参数 |
| [ScopedBusinessQueryExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/ScopedBusinessQueryExecutor.java) | 限制可执行范围 |
| [BusinessQueryPlanExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryPlanExecutor.java) | 组合固定依赖 |
| [ExecutionContext](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/ExecutionContext.java) | 执行关联 |
| [EvidenceTrace](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/EvidenceTrace.java) | 证据与事件 |
| [BoundedExecutionLoop](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BoundedExecutionLoop.java) | 有界续传 |

## 接入与配置

`org.dw:quick-start-boot-core` 零依赖 Spring AI 与 Spring 容器，提供跨模块复用的纯 Java 核心契约：

- **执行关联与事件**：`ExecutionContext`、`ExecutionMetadata`、`AgentExecutionEvent`、`ExecutionEventSink`
- **请求内证据轨迹**：`EvidenceRecord`、`ToolEvidence`、`RetrievalSource`、`EvidenceTrace`（线程安全收集；`SUCCEEDED` 仅代表操作正常结束，不替代业务成功判断或事实核验）
- **有界续传与摘要工具**：`BoundedExecutionLoop`（有界顺序续传循环）、`StructuredDigests`（防边界碰撞的长度前缀 SHA-256 摘要）
- **结构化只读查询协议**：`AgentQueryResult<T>`、`BusinessQueryCatalog<C>`、`BusinessQueryPlanExecutor<C>`

接入指南见 [场景 06：实时业务只读查询](/docs/scenarios/06-readonly-business-query/) 与 [公共身份与查询结果模块](/docs/concepts/identity/)。


## 继续阅读

- [只读与组合查询](/docs/scenarios/06-readonly-business-query/)
- [身份与结果投影](/docs/concepts/identity/)
