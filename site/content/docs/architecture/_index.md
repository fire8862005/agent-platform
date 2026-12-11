---
title: "系统架构"
description: "系统总览、十个模块架构及关键逻辑流程与调用时序。"
weight: 20
---

一条业务请求可以这样理解：应用确认用户身份，模型理解问题，程序调用允许的业务能力，再把检查后的结果交给用户。问资料时加知识检索，连续追问时加会话，等待确认或审批时加任务状态。

下面的图把这些能力放回模块位置，适合开发接入时查阅。想先用业务例子了解能力，读[能力地图](/docs/reference/enterprise-agent-playbook/)和[重点讲解](/docs/concepts/)。图中展示运行协作关系，具体编译依赖列在各模块正文中。

![Agent Platform 系统总览](/images/architecture/overview.svg)
{.architecture-light}

![Agent Platform 系统总览](/images/architecture/overview-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

静态模块图说明职责与关系，流程图概括一条通用 Agent 请求路径，时序图展示可选组件的调用边界。认证、历史、检索和持久化由应用按需接入；MDS 图是样例实现，不是平台默认工作流。

### 逻辑流程：请求怎样走到公开结果

通过 AgentClientFactory.builder(...) 一次性构建完整 AgentClient；固定助手可直接调用，多助手场景由 AgentRuntime 按 ID 路由已注册的 AgentClient。会话历史、生成前 RAG、上下文预算和 Web/SSE 均在构建期或请求期显式接入。

~~~mermaid
flowchart TD
  U[用户问题或业务事件] --> H[应用入口：HTTP / SSE / 任务]
  H --> I[应用认证授权并构造可信 AgentRequest]
  I --> X{助手如何选定？}
  X -->|固定助手| C[已构建的 AgentClient]
  X -->|按 ID 路由| R[可选 AgentRuntime：路由策略与注册表]
  R --> C
  C --> P[执行器准备本轮请求、生命周期与受管工具]
  P --> K{已配置生成前检索 Advisor？}
  K -->|是| Q[按可信上下文检索并登记来源证据]
  K -->|否| B[运行已配置 Advisor 并组装 Prompt]
  Q --> B
  B --> M[调用模型]
  M --> T{模型请求受管工具？}
  T -->|是| V[工具参数/执行限制；业务回调再授权]
  V -->|返回工具结果| B
  T -->|否| O{按调用入口转换结果}
  O -->|文本| A[输出长度、EvidencePolicy 与可选自动历史提交]
  O -->|结构化实体| E[转换为目标类型]
  O -->|原生响应| N[保留 Spring AI 响应]
  A --> D[应用校验、可选顶层编排与公开投影]
  E --> D
  N --> D
  D --> S[JSON / SSE / 任务事件]
  D --> F[拒绝、失败或取消：按入口映射]
~~~

### 调用时序：普通 Agent 与受管工具

固定 AgentClient 直接进入执行器；若使用 AgentRuntime，先执行可选的顶层路由并从注册表直接取出已构建的完整 AgentClient。图示为文本工具调用路径，Advisor、RAG、上下文预算、自动历史及流式/结构化出口均按应用配置启用。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 业务应用
  participant R as 可选 AgentRuntime
  participant P as RoutePolicy / Registry
  participant C as AgentClient
  participant X as AgentRequestExecutor
  participant G as 已配置 Advisor 链
  participant M as ChatModel
  participant T as 受管工具回调
  A->>A: 认证/授权并构造含可信上下文的 AgentRequest
  alt 直接调用固定 AgentClient
    A->>C: answer(request)
  else 使用 AgentRuntime 按 ID 路由
    A->>R: answer(request)
    R->>P: 顶层路由并查找已注册 AgentClient
    P-->>R: AgentClient
    R->>C: 直接调用选中的 AgentClient
  end
  C->>X: 执行不可变运行配置与可选自动历史
  X->>X: 生命周期、可选历史 open、准备阶段与工具 resolver
  X->>G: 装配请求并进入 ChatClient
  Note over G: 仅运行应用配置的 Advisor；RAG / 上下文组装 / 预算均为可选
  G->>M: Prompt、上下文与最终工具定义
  loop 模型继续处理
    M-->>G: 文本或工具调用
    opt 模型请求受管工具
      G->>T: 经受管边界调用工具
      Note over T: 工具回调/下游负责具体业务授权
      T-->>G: 工具结果与执行证据
      G->>M: 追加工具结果
    end
  end
  M-->>G: 最终响应
  G-->>X: 文本/原生响应与执行状态
  X-->>C: 完成策略、可选历史提交与终态清理
  C-->>A: 返回结果；应用决定公开投影与 SSE 交付
~~~

### MDS RAG 时序：证据不足与引用失败分别处理

这是 MDS 样例的内联调用路径，不是平台默认工作流。非法消息直接返回 HTTP 400，不建立 SSE；合法请求才发送 start。MdsWeb 使用同一个 JdbcMdsConversationStore 读取快照并在成功 Reply 后 CAS 追加；Notice、异常或冲突不会形成成功提交。已启动请求的审计与指标均为尽力记录。

~~~mermaid
sequenceDiagram
  autonumber
  participant U as 浏览器
  participant W as MdsWeb（HTTP / SSE 编排）
  participant C as JdbcMdsConversationStore
  participant B as MdsBusinessQuery
  participant P as HistoryPlanner
  participant K as MdsKnowledgeQa（可选）
  participant A as AgentClient + RAG Advisor
  participant R as 授权 Retriever
  participant M as QA 模型
  participant V as CitationVerifier
  participant O as Audit / Metrics
  alt 消息非法（空白或超长）
    W-->>U: HTTP 400；不建立 SSE、无 start
  else 消息合法
    W-->>U: SSE start
    W->>C: open（可信 owner、conversationId）
    C-->>W: turns、generation、revision
    W->>B: run（问题、历史、Reader、授权回调与能力范围）
    B->>P: propose（候选目录、问题、近期历史）
    P-->>B: 结构化意图与提案
    alt BUSINESS_QUERY
      B->>B: 校验候选、范围、Schema 与领域约束
      B->>B: 授权通过后才调用凭据 Supplier
      B->>B: 调用固定只读 MDS handler
      B-->>W: 成功 Reply
    else CAPABILITY_DISCOVERY
      B->>B: 生成能力目录成功 Reply（不进入 RAG）
      B-->>W: 成功 Reply
    else KNOWLEDGE_QA
      alt 未配置 MdsKnowledgeQa
        Note over B: 抛出 Notice(QUERY_UNSUPPORTED)
      else 已配置
        B->>K: ask（问题、历史、可信 Reader）
        K->>A: client.answer（主体元数据与历史消息）
        A->>R: 按 Reader 检索并过滤可见资料
        R-->>A: 可见片段与来源证据（可能为空）
        alt 没有可用证据
          A-->>K: NoKnowledgeEvidenceException；模型调用前短路
          K-->>B: Refused(NO_EVIDENCE)
          Note over B: 转为 Notice(KNOWLEDGE_NO_EVIDENCE)
        else 有可用证据
          A->>M: 问题、历史、编号资料与结构化输出约束
          M-->>A: JSON（status、answer；引用编号位于 answer 文本）
          A-->>K: Answer 与本轮检索证据
          alt 模型返回 NO_EVIDENCE
            K-->>B: Refused(NO_EVIDENCE)
            Note over B: 转为 Notice(KNOWLEDGE_NO_EVIDENCE)
          else 模型返回 GROUNDED
            K->>V: 解析 answer 中的引用并核验本轮来源
            alt 引用有效
              V-->>K: Grounded answer 与公开引用
              K-->>B: 成功 Reply
            else 引用无效或缺失
              V-->>K: InvalidCitationException
              K-->>B: 异常向上冒泡
              B-->>W: 交由 handleQueryFailure 映射
            end
          end
        end
      end
    else CLARIFY / UNSUPPORTED
      Note over B: 抛出对应 Notice；不进入 RAG
    end
    alt business.run 返回成功 Reply
      W->>C: append（generation、revision、问题与 answer）
      alt CAS 成功
        C-->>W: 已提交
        W->>O: 记录 SUCCEEDED、来源、数量与耗时（尽力）
        W-->>U: mds-result（业务/引用行），再发 complete（answer）
      else CAS 冲突
        C-->>W: CONVERSATION_CONFLICT
        W->>O: 记录 FAILED / CONVERSATION_CONFLICT（尽力）
        W-->>U: SSE error；不发送成功 complete
      end
    else Notice 或执行异常
      W->>O: 分类并记录 REJECTED / DENIED / FAILED / TIMED_OUT（尽力）
      W-->>U: mds-notice 或安全 error；不提交成功轮次
    end
  end
~~~

各模块页面继续展开自己的逻辑流程和调用时序。会话提交、任务恢复与知识发布互有独立边界，不能因为画在同一系统图里就视为一个事务或自动工作流。

<!-- ARCHITECTURE_LOGIC_END -->

## 抓住一条主线

1. **业务应用准备输入**：认证用户，确定资源权限，提供 Prompt、工具和领域规则。
2. **执行框架组织调用**：固定定义使用 AgentClient，多定义使用 AgentRuntime，执行器统一管理准备、预算、模型和受管工具。
3. **交付公开结果**：应用按需要投影 JSON 或 SSE，知识、会话、任务和 MCP 按场景挂接。

## 模块架构

- [核心契约](/docs/architecture/modules/core/) — 用纯 Java 契约连接执行、证据和受控查询，为上层模块提供共同语言。
- [可信身份](/docs/architecture/modules/identity/) — 从可信 OIDC 登录态建立业务身份，并按浏览器会话隔离下游会话租约。
- [执行与治理](/docs/architecture/modules/spring-ai/) — 把 Agent 定义、请求准备、模型调用、受管工具和生命周期组织在同一执行边界内。
- [会话与历史](/docs/architecture/modules/conversation/) — 以完整文本轮次管理会话历史，提供版本提交和流式终态暂存能力。
- [任务状态与审批](/docs/architecture/modules/task-state/) — 持久化任务状态、人工交互与事件，并用 CAS、幂等键和回执约束外部操作。
- [知识发布与检索](/docs/architecture/modules/knowledge-pgvector/) — 用不可变知识版本、发布 CAS 与租户/主体过滤，管理 PostgreSQL 中的知识快照。
- [HTTP 与 SSE 交付](/docs/architecture/modules/web/) — 将已有执行结果与事件流转换为公开 HTTP/SSE 负载，集中处理错误、心跳和任务游标。
- [MCP 客户端](/docs/architecture/modules/mcp-client/) — 在每次 Agent 执行中建立隔离的 MCP 连接，发现并筛选工具，结束后回收资源。
- [MCP 服务适配](/docs/architecture/modules/mcp-adapter/) — 作为独立业务 MCP 服务的认证与凭据委托边界，把固定业务 API 提供给 Agent。
- [示例应用装配](/docs/architecture/modules/app/) — 用可运行的 Spring Boot 应用展示执行、工具、RAG、SSE 和任务能力如何组合。
{.cards}

## 接下来读什么

- [分层与模块](/docs/architecture/layers/) — 按职责选择最少的依赖。
- [执行与信任边界](/docs/architecture/request-lifecycle/) — 串起请求、工具、身份与结果。
- [场景快速上手](/docs/reference/scenario-matrix/) — 按业务需求找到运行入口。
{.cards}

> [!IMPORTANT] 业务决策的归属
> 应用负责登录、资源 ACL、审批含义和外部交易规则；框架提供执行、隔离、预算和观测机制。
