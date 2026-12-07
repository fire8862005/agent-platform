---
title: "上下文、持久化会话、RAG 与结构化交接"
weight: 20
---

这是独立的教学样例，不改变 demo-app 或 starter 的默认装配。重点是把 Advisor 接线之外需要考虑的边界落成可验证代码。

## 运行

需要 JDK 25 和 Maven。先在本地 Ollama 准备模型，样例不会自动下载：

```powershell
ollama pull qwen3:1.7b
ollama pull qwen3-embedding:0.6b
mvn -pl samples/context-rag -am package -DskipTests
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=help
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=memory "--sample.question=请记住我正在学习 Agent。"
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=memory "--sample.question=我正在学习什么？"
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=handoff "--sample.question=RAG 如何保留资料来源？"
```

从仓库根目录执行，先按[统一数据库管理](/docs/reference/database/)初始化公共 PG 并配置 .local/database.properties。memory 使用 quick_ai_local.context_memory，知识库使用 context_knowledge；两次命令复用同一个连接和 schema，验证进程重启后的恢复。模型地址和名称仍可用 Spring AI 属性覆盖。

模式说明：

| 模式 | 验证的机制 | 主要代码 |
| --- | --- | --- |
| memory | 读取历史 → 模型生成 → revision CAS 和完整问答原子提交 | `PersistentConversation` |
| stage / publish | 文件分块 → pgvector 入库 → 检索验证 → 显式切换生效版本 | `KnowledgeFiles`、`PgKnowledgeLibrary` |
| search / rag | 只查当前版本和有权限的片段；`search` 只返回来源，`rag` 也生成回答 | `PgKnowledgeLibrary`、`RagAnswerService` |
| handoff | 固定目标工具 → 结构化 Brief → 托管子调用 → JSON 与来源白名单校验 | `ResearchHandoff` |

调用聊天模型的模式显式挂载 [上下文预算](/docs/architecture/request-lifecycle/#执行与扩展契约)，有工具时通过原生 ToolCallingAdvisor 逐轮检查。`memory` 的独立示例不挂 MessageChatMemoryAdvisor：它可能提前写入 user 消息，和此处“完整成功轮次才提交”的业务语义不同。`handoff` 沿用独立的内存知识示例，不依赖 PostgreSQL。

## 会话边界

`ConversationKey(tenant, subject, conversation)` 使用无分隔碰撞的复合编码。租户和主体必须从服务端认证结果获取；本例中的固定身份只用于本机学习，不能直接作为公网接口的鉴权实现。

模型调用在数据库事务外；读取时短事务锁住 revision 行并读取历史，提交时 CAS 更新 revision，再在同一个 DataSource 事务中调用原生 JdbcChatMemoryRepository.saveAll。跨实例并发生成允许同时进行，但只有一个版本能提交；冲突明确抛出 ConcurrentModificationException，不自动重试工具。数据库、JdbcTemplate、TransactionTemplate 和 repository 必须使用同一 DataSource，且所有写入都经过该边界。

失败、空回答及 finishReason=length 的截断回答不入库。仅保留最近 10 个完整问答对；这是一种明确的遗忘策略，不是摘要或长期记忆。此处只演示同步文本，未实现流式提交、请求幂等键、业务审计日志或会话共享授权。数据库内的原子提交不等于模型调用、数据库和外部工具之间的分布式事务；副作用工具需要自己的幂等机制。

`sample-schema.sql` 使用 Spring AI 2 的原生 memory 字段（包含 `sequence_id`）并扩长会话 ID，额外增加 revision 表。该脚本供新版样例初始化新库使用；新版不兼容 Spring AI 1.x 的旧表结构，本项目也不提供旧表迁移脚本。升级版样例请在公共 PostgreSQL 中使用新的独立 schema，按[数据库管理](/docs/reference/database/)初始化。

## 导入、发布与问答

从仓库根目录运行，与其他场景共用公共 PostgreSQL 的 quick_ai_local，schema 独立。Ollama 需运行并已装好上述模型。

```powershell
./scripts/initialize-agent-database.ps1 -ComposeFile 'D:/code/java/develop platform/quick-start-boot-framwork/docker/postgres/docker-compose.yml'
$jar = 'samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar'
$manifest = 'samples/context-rag/knowledge/refunds-v1.json'
java -jar $jar --sample.mode=stage --sample.knowledge.version=v1 "--sample.knowledge.manifest=$manifest"
java -jar $jar --sample.mode=search
java -jar $jar --sample.mode=publish --sample.knowledge.version=v1
java -jar $jar --sample.mode=search
java -jar $jar --sample.mode=rag
```

要验证更新，导入 `v2` 后先执行 `search`，来源版本仍是 `v1`；发布后再查，来源版本变为 `v2`：

```powershell
java -jar $jar --sample.mode=stage --sample.knowledge.version=v2 --sample.knowledge.manifest=samples/context-rag/knowledge/refunds-v2.json
java -jar $jar --sample.mode=search
java -jar $jar --sample.mode=publish --sample.knowledge.version=v2 --sample.knowledge.expected-version=v1
java -jar $jar --sample.mode=search
```

`stage` 读取清单和同目录资料；每条资料都需要一个探针问题，并须命中自己的来源。底层已委托给可选模块 `agent-platform-knowledge-pgvector`：所有文件解析与分批向量计算在数据库事务外完成，向量写入、版本登记和探针验证在同一个 `READ_COMMITTED` 短事务内原子提交，任何探针失败都回滚该版，旧版仍可查询。同一版本可重复导入内容相同的清单，但不允许修改已经暂存的内容；清单是完整知识快照，不是增量补丁。新指纹（`knowledge-release-fp-v2`）与旧版 JSON 序列化指纹不兼容：已有发布版本仍可正常检索，但对旧版本号重新 `stage` 会按不可变约束拒绝，新增发版请使用新版本号（不默认清库或重建表）。

`publish` 单独切换生效版本。首次发布不带 `expected-version`；从 `v1` 切到 `v2` 加 `--sample.knowledge.expected-version=v1`，防止覆盖并发发布。这个命令相当于管理员批准后的动作，不实现身份认证或审批流。`search` 与 `rag` 都不接受查询版本，从 PostgreSQL 选择生效版；同一批命中同时用于模型上下文与来源。未命中不调用聊天模型。

| 清单 `kind` | 分块单位 | 适用资料 |
| --- | --- | --- |
| `POLICY` | 以空行分隔小节，标题、规则、例外同块；超出预算时报错并人工调整小节 | 政策、制度、条款 |
| `FAQ` | UTF-8 TSV，每行一个以 Tab 分隔的问答；问题和答案同块 | 客服问答 |
| `TEXT` | `TokenTextSplitter` 按约 256 token 和标点分割 | 普通长文本 |

文件格式决定用哪个 Reader，资料结构决定用哪种分块，两者不必一一对应。CLI 信任本机操作者提供的清单和文件路径；不适合作为文件上传服务。样例访问规则是同租户共享（清单不填 `subject`）或指定用户可读（清单填 `subject`）。服务端部署应从认证会话注入租户和用户，不能采信 CLI 参数、用户请求或模型提供的身份。样例使用本地初始账号、精确向量检索和单租户内全量快照，不提供数据库级 RLS、大规模异步导入、清理历史或审批系统。

PostgreSQL 连接统一由 config/database.properties 和 .local/database.properties 管理，不再接收 sample.knowledge 的独立连接参数。查询固定 topK=4、阈值 0.35；更换 Embedding 模型应准备新的 schema 与版本，并同步维度后重新导入。问题集仍应覆盖同义问法、规则例外、权限与更新撤回，检索来源不是逐结论事实证明。

```powershell
# 先在公共库中准备临时 agent_test_<8位随机值>_context schema 并授权。
# AGENT_PG_TEST_URL/USER/PASSWORD/SCHEMA 通过当前进程环境提供，SCHEMA 是不带 _context 的前缀。
$env:CONTEXT_RAG_PG_TEST = 'true'
mvn -pl samples/context-rag -am test '-Dtest=KnowledgeFilesTest,PgKnowledgeLibraryTest,KnowledgeIndexTest,PersistentConversationTest,ResearchHandoffTest,ContextRagApplicationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

`PgKnowledgeLibraryTest` 使用真实 PostgreSQL/pgvector 和可重复的词项向量替身，不依赖 Ollama；未设置变量时跳过。`KnowledgeIndexTest` 的内存评估用于验证接线，不代表实际模型的召回质量。

## 编排边界

Brief 只携带问题和最多 5 个资料片段，每片段最多 1200 字符；不传父会话、用户身份或任意 agentId。子 Agent 沿用现有 Runtime 的目标检查、父子关联、期限和取消机制，独立定义工具与记忆。Findings 必须是有界结构化 JSON，来源 ID 只能来自本次 Brief。

字段与来源 ID 校验只能约束结构和来源集合，不能证明 summary 内容正确。子模型结果也不会自动成为父 Agent 的事实证据。示例不新增 DAG、任务数据库、审批或可靠调度能力。

小白对应：预算像出门前称行李；会话提交像核对完一页账再落账；RAG 像按权限和版本查资料；Brief 像只给同事一张任务单。专业上分别对应上下文预算、乐观并发控制及事务、检索增强生成、显式状态交接。

真实 PostgreSQL 命令行历史恢复由 [ContextRagApplicationPgTest](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/test/java/quick/start/boot/agentplatform/sample/context/ContextRagApplicationPgTest.java) 独立验证，沿用 `MDS_STORAGE_PG_TEST=true` 和 `AGENT_PG_TEST_*` 环境配置，并要求专用测试 schema。它不混入日常离线场景，也不能把缺少环境时的跳过算作通过。
