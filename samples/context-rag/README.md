# 上下文、持久化会话、RAG 与结构化交接

这是独立的教学样例，不改变 demo-app 或 starter 的默认装配。重点是把 Advisor 接线之外需要考虑的边界落成可验证代码。

## 运行

需要 JDK 21+ 和 Maven。先在本地 Ollama 准备模型，样例不会自动下载：

```powershell
ollama pull qwen2.5:7b
ollama pull nomic-embed-text
mvn -pl samples/context-rag -am package -DskipTests
java -jar samples/context-rag/target/quick-start-boot-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=help
java -jar samples/context-rag/target/quick-start-boot-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=rag "--sample.question=RAG 如何保留资料来源？"
java -jar samples/context-rag/target/quick-start-boot-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=memory "--sample.question=请记住我正在学习 Agent。"
java -jar samples/context-rag/target/quick-start-boot-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=memory "--sample.question=我正在学习什么？"
java -jar samples/context-rag/target/quick-start-boot-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=handoff "--sample.question=RAG 如何保留资料来源？"
```

从仓库根目录执行时，H2 文件位于 `target/context-rag-sample/`；也可传 `--sample.workspace=你的独立输出目录`。同一会话的两次 memory 命令展示进程重启后的恢复。模型地址和名称用 `--spring.ai.ollama.base-url=...`、`--spring.ai.ollama.chat.options.model=...`、`--spring.ai.ollama.embedding.options.model=...` 覆盖。模型窗口与 `num-ctx`、预算参数需保持一致；tokenizer 和安全余量需按实际模型校准。

模式说明：

| 模式 | 验证的机制 | 主要代码 |
| --- | --- | --- |
| memory | 读取历史 → 模型生成 → revision CAS 和完整问答原子提交 | `PersistentConversation` |
| rag | 资料切片 → embedding → 带范围过滤的向量检索 → 原生 RAG Advisor → 来源返回 | `KnowledgeIndex`、`RagAnswerService` |
| handoff | 固定目标工具 → 结构化 Brief → 托管子调用 → JSON 与来源白名单校验 | `ResearchHandoff` |

三种模式都显式挂载 [上下文预算](../../docs/architecture.md#执行与扩展契约)，有工具时通过原生 ToolCallingAdvisor 逐轮检查。memory 的独立示例不挂 MessageChatMemoryAdvisor：它可能提前写入 user 消息，和此处“完整成功轮次才提交”的业务语义不同。

## 会话边界

`ConversationKey(tenant, subject, conversation)` 使用无分隔碰撞的复合编码。租户和主体必须从服务端认证结果获取；本例中的固定身份只用于本机学习，不能直接作为公网接口的鉴权实现。

模型调用在数据库事务外；读取时短事务锁住 revision 行并读取历史，提交时 CAS 更新 revision，再在同一个 DataSource 事务中调用原生 JdbcChatMemoryRepository.saveAll。跨实例并发生成允许同时进行，但只有一个版本能提交；冲突明确抛出 ConcurrentModificationException，不自动重试工具。数据库、JdbcTemplate、TransactionTemplate 和 repository 必须使用同一 DataSource，且所有写入都经过该边界。

失败、空回答及 finishReason=length 的截断回答不入库。仅保留最近 10 个完整问答对；这是一种明确的遗忘策略，不是摘要或长期记忆。此处只演示同步文本，未实现流式提交、请求幂等键、业务审计日志或会话共享授权。数据库内的原子提交不等于模型调用、数据库和外部工具之间的分布式事务；副作用工具需要自己的幂等机制。

`sample-schema.sql` 使用 Spring AI 2 的原生 memory 字段（包含 `sequence_id`）并扩长会话 ID，额外增加 revision 表。该脚本供新版样例初始化新库使用；新版不兼容 Spring AI 1.x 的旧表结构，本项目也不提供旧表迁移脚本。升级版样例请使用独立的新数据库。

## RAG 边界与评估

知识库在构造时完成切片、embedding 和 SimpleVectorStore 索引，构造成功后只读。每次 CLI 启动重建小型内存快照；同范围、同版本、同 sourceId 重复输入会被拒绝，chunk ID 在相同切片配置和输入顺序下稳定。修改资料需发布新版本。SimpleVectorStore 适用于教学和小数据集；大规模、多副本、索引发布与备份应替换为业务选定的向量库和索引流水线。

检索固定 topK=3、相似度阈值 0.55，在检索时用类型化 FilterExpression 同时限制 tenant 和 version，避免把过滤字符串拼接进查询。真实业务还需加入用户可访问文档 ACL；这里只演示租户级共享知识。Scope 必须由应用根据权限构造，不能直接信任模型或请求中的 tenant。版本、模型和分块参数改变后需重新索引和评估。

无命中直接返回资料不足。命中时通过原生 RetrievalAugmentationAdvisor 注入同一批文档，返回 `retrievedSources`（chunkId、sourceId、version）。它表示实际检索来源，不表示每条生成结论已得到支持；系统提示也不能保证抵御所有资料中的恶意指令。需要业务级逐结论核对时，应接入自己的验证与证据策略。

```powershell
mvn -pl samples/context-rag -am test -Dtest=PersistentConversationTest,KnowledgeIndexTest,ResearchHandoffTest,ContextRagApplicationTest -Dsurefire.failIfNoSpecifiedTests=false
```

`KnowledgeIndexTest` 用真实切片器、向量存储和 RAG Advisor，embedding 使用可重复的词项向量替身。标注集演示 source 级 Recall@3 和 MRR@3（同一 source 的多个切片去重）。这里的 1.0 只证明接线正确，不能代表真实 embedding 的检索质量，也不评价生成真实性。上线前需换业务标注集与真实 embedding，另行测量生成正确率、延迟和 token 成本。

## 编排边界

Brief 只携带问题和最多 5 个资料片段，每片段最多 1200 字符；不传父会话、用户身份或任意 agentId。子 Agent 沿用现有 Runtime 的目标检查、父子关联、期限和取消机制，独立定义工具与记忆。Findings 必须是有界结构化 JSON，来源 ID 只能来自本次 Brief。

字段与来源 ID 校验只能约束结构和来源集合，不能证明 summary 内容正确。子模型结果也不会自动成为父 Agent 的事实证据。示例不新增 DAG、任务数据库、审批或可靠调度能力。

小白对应：预算像出门前称行李；会话提交像核对完一页账再落账；RAG 像按权限和版本查资料；Brief 像只给同事一张任务单。专业上分别对应上下文预算、乐观并发控制及事务、检索增强生成、显式状态交接。
