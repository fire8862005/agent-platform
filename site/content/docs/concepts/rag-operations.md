---
title: "RAG 运行与发布"
description: "在线检索、离线版本发布与运行边界。"
weight: 50
---

基础 RAG 使用授权检索、上下文拼接和引用投影；需要知识版本管理时再引入 PostgreSQL 发布模块。接线从[RAG 场景](/docs/scenarios/05-rag-knowledge-qa/)开始，模块与配置见[知识发布与检索](/docs/architecture/modules/knowledge-pgvector/)。

## 在线查询与离线发布

| 路径 | 顺序 | 关键约束 |
| --- | --- | --- |
| 在线检索 | 可信身份 → 固定活动版本 → 检索 → 上下文 → 生成 → 引用投影 | tenant / subject 来自服务端；检索条件不能被用户过滤器覆盖 |
| 版本暂存 | 校验输入与指纹 → 事务外向量计算 → 事务内写入和探针 | 版本不可变；数量、维度和 profile 不一致时拒绝 |
| 发布与回滚 | 已暂存版本 → expectedVersion CAS → 活动指针 | 回滚切换到已有版本，不覆盖已发布内容 |
| SSE 成功终态 | 生成与引用检查 → 提交完整会话 → 交付 complete | 已经交付的 delta 无法撤回；需要时缓冲全文 |

## 发布约束

发布仓库保留四个操作：stage、publish、activeVersion、retrieve。仓库使用三张表保存向量、不可变版本和活动指针；唯一 DDL 来源为 PgVectorKnowledgeSchema，构造仓库不自动执行 DDL。

stage 先检查已有版本的指纹和 embeddingProfile；相同输入幂等返回，不同内容或模型声明拒绝覆盖。远程向量计算在仓库事务之外执行，向量写入和探针失败一起回滚。retrieve 固定本次读取的版本，并按可信 Reader 过滤。

不能在外部事务中包裹会进行远程向量计算的仓库入口。仓库只能约束自己的连接生命周期，业务自行持有的连接、锁等待、模型超时与生产容量需要在应用中配置。

## 超时与降级

ResilientQueryTransformer 与 ResilientDocumentPostProcessor 限制等待并请求中断，不保证底层远程 I/O 立即停止。fallback 在调用线程同步执行，不受 delegate 的 timeout 再次包裹，因此 fallback 自身应有明确的耗时和失败策略。

检索空结果、低质量证据与引用失败需要各自的业务响应。编号引用校验验证来源编号和投影，不证明模型对资料的理解或回答语义完全正确。

## 权限与可观测性

- 租户、主体、资料可见性和生效版本在检索之前确定。实时订单、余额等事实通过受控 API 查询。
- 诊断记录区分检索、改写、重排、模型和发布阶段，指标使用低基数标签，不记录原文资料、凭据或未经投影的响应。
- 需要多轮时使用 ConversationSupport；需要持久审批或外部操作时使用独立任务机制，避免把业务状态写进聊天历史。
- 运行大批量导入前确认切片数、批量大小、向量维度、模型 profile 与数据库资源；数量上限不是硬内存或延迟保证。

## 接入与验证

- [Context RAG 样例](/docs/samples/context-rag/)提供知识发布与检索运行入口。
- [客服样例](/docs/samples/customer-support-agent/)展示持久会话、授权 RAG 与 SSE。
- [数据库管理](/docs/reference/database/)集中维护数据源、schema 和迁移说明。
- [场景 05](/docs/scenarios/05-rag-knowledge-qa/)维护离线验证命令；真实模型效果、业务权限和生产容量按实际环境单独验证。
