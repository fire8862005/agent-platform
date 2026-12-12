---
title: Context RAG：让历史和知识持续可用
description: 通过几次命令行实验，观察重启续聊、知识版本发布和子 Agent 交接。
weight: 60
linkTitle: Context RAG
---

客服已经能回答一轮，接下来往往会遇到两个问题：服务重启后，刚才的对话还在吗？政策改了，助手什么时候开始使用新版？本样例把这两个问题拆成可以逐步观察的命令行实验。

这是独立的 Spring Boot CLI，没有默认聊天网页。生成回答使用真实 Ollama，持久历史和知识库使用 PostgreSQL；先按[数据库指南](/docs/reference/database/)准备公共连接，再运行实验。

## 先问两次，观察重启后的历史 {#运行}

准备 JDK 25、Maven 和本地 Ollama。模型由你显式下载，样例不会自动拉取：

~~~powershell
ollama pull qwen3:1.7b
ollama pull qwen3-embedding:0.6b
mvn -pl samples/context-rag -am package -DskipTests
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=help
~~~

第一次运行 memory，告诉助手一条信息；进程退出后再运行一次，追问刚才的内容：

~~~powershell
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=memory "--sample.question=请记住我正在学习 Agent。"
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=memory "--sample.question=我正在学习什么？"
~~~

两次命令从仓库根执行，使用相同连接与会话，历史保存在 `quick_ai_local.context_memory`。[PersistentConversation](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PersistentConversation.java) 是**原生 Spring AI `ChatClient` 手工版本控制对照示例**（不依赖 `agent-platform-conversation`），读取最近轮次、调用模型，确认回答完整后，再把一对问答原子提交。常规业务应用无需手写这套逻辑，应优先按[多轮与历史场景](/docs/scenarios/04-conversations-and-history/)选用 `ConversationSupport.scoped(...)`（严格持久历史）或 `AgentConversations`（轻量上下文记忆）。

模型调用放在数据库事务外，避免生成期间长期占用事务。提交用 revision 做乐观并发控制：两个请求可以同时生成，但只有符合当前版本的一方提交；另一方明确返回冲突，不自动重试工具。

这里仅保留最近十个完整问答对。持久化使重启后能读取历史，窗口策略仍会遗忘更早内容；它不是自动摘要或无限长期记忆。

> [!DETAILS] 需要接入自己的持久会话时
> 可信 `ConversationKey(tenant, subject, conversation)` 使用无分隔碰撞的复合编码；示例固定身份仅用于本机教学。正式服务需认证并检查会话归属。
>
> 读取时短事务锁住 revision 行并取历史，提交时 CAS 更新 revision，再在同一 DataSource 事务中调用 `JdbcChatMemoryRepository.saveAll`。数据库、JdbcTemplate、TransactionTemplate 和 repository 必须共享同一 DataSource，全部写入经过此边界。
>
> 失败、空回答和 `finishReason=length` 的截断回答不入库。本例是同步文本，不实现流式提交、请求幂等键、业务审计或会话共享；数据库原子提交也不覆盖外部工具副作用。
>
> 本路径不叠加 `MessageChatMemoryAdvisor`，避免其提前写入 user 消息与“完整成功轮次才提交”的语义冲突。`sample-schema.sql` 使用 Spring AI 2 原生字段及 revision 表，不兼容 Spring AI 1.x 旧表；升级请使用新独立 schema。

## 再导入一版政策，看看谁能读到 {#导入发布与问答}

现在把关注点从“说过什么”转到“依据什么回答”。管理员把资料按结构分块，计算 Embedding 后暂存到知识库；验证通过，再显式发布。用户检索时只读当前生效版本和有权限的片段。

Embedding 可以先理解为用于相似度检索的数值表示。它帮助系统找到与问题相近的片段；找到片段之后，`rag` 模式才把片段和问题一起交给聊天模型。你也可以先用 `search` 只看检索结果，分清问题出在召回还是生成。

按以下顺序导入 v1。初始化命令中的 Compose 路径是本机公共 PG 示例，其他环境替换为自己的公共配置：

~~~powershell
./scripts/initialize-agent-database.ps1 -ComposeFile 'D:/code/java/develop platform/quick-start-boot-framwork/docker/postgres/docker-compose.yml'
$jar = 'samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar'
$manifest = 'samples/context-rag/knowledge/refunds-v1.json'
java -jar $jar --sample.mode=stage --sample.knowledge.version=v1 "--sample.knowledge.manifest=$manifest"
java -jar $jar --sample.mode=search
java -jar $jar --sample.mode=publish --sample.knowledge.version=v1
java -jar $jar --sample.mode=search
java -jar $jar --sample.mode=rag
~~~

`stage` 读取完整资料清单，每条资料用探针问题验证能否命中自己的来源；它只准备版本。首次发布前还没有本次暂存的生效版，`publish` 之后的 search 才会读取它。已有生效版时，stage 也不会切换当前版本。

解析和向量计算在数据库事务外完成，写入与探针验证在一个短事务内提交；任一探针失败会回滚这版，原生效版仍可读。[KnowledgeFiles](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/KnowledgeFiles.java) 负责资料解析，[PgKnowledgeLibrary](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java) 把版本操作接到通用 pgvector 知识模块。

## 政策更新了，先暂存再切换

接着导入 v2，但先不发布。第一次 search 仍应看到 v1；带预期旧版本发布后，再查才是 v2：

~~~powershell
java -jar $jar --sample.mode=stage --sample.knowledge.version=v2 --sample.knowledge.manifest=samples/context-rag/knowledge/refunds-v2.json
java -jar $jar --sample.mode=search
java -jar $jar --sample.mode=publish --sample.knowledge.version=v2 --sample.knowledge.expected-version=v1
java -jar $jar --sample.mode=search
~~~

`expected-version=v1` 是一次 CAS：只有当前版本仍为 v1 才允许切换，避免两个管理员相互覆盖。`publish` 是管理员批准后的命令入口，本身不实现登录或审批。用户侧的 `search/rag` 不接收任意查询版本；同一批命中同时用于上下文和来源，未命中时不调用聊天模型。

清单按资料结构选择分块方式：

| kind | 怎样保留上下文 | 适用资料 |
| --- | --- | --- |
| POLICY | 规则与例外同块，按空行分节；超预算需人工调整 | 政策和制度 |
| FAQ | TSV 每行的问答保留在同一块 | 常见问题 |
| TEXT | 按约 256 token 和标点切分 | 普通长文本 |

文件格式决定 Reader，资料结构决定分块方式。改分块后应重新检查探针和真实问题；来源存在，不代表模型解释的每条结论都正确。

> [!DETAILS] 正式维护知识版本时的约束
> 清单是完整快照，不能当作增量补丁。同版本可重复导入相同内容，但不能修改已暂存内容。`knowledge-release-fp-v2` 与旧 JSON 序列化指纹不兼容，已有发布版仍可读；新增发版用新版本号，不默认清库。
>
> 知识库使用 `context_knowledge`，连接统一取 `config/database.properties` 和 `.local/database.properties`。查询固定 topK=4、阈值 0.35，精确向量检索；更换 Embedding 模型需同步维度并准备新的 schema 与版本。
>
> CLI 信任本机操作者提供的资料路径，不作为文件上传服务。清单 subject 为空表示同租户共享，非空只对指定主体可见；正式服务从认证上下文注入身份。本例不提供数据库级 RLS、大规模异步导入、历史清理或审批系统。

## 把一个研究子问题交出去

学会历史和资料后，再试 `handoff`。它使用独立内存知识示例，不依赖 PostgreSQL：

~~~powershell
java -jar samples/context-rag/target/quick-start-boot-agent-context-rag-sample-0.2.0-SNAPSHOT.jar --sample.mode=handoff "--sample.question=RAG 如何保留资料来源？"
~~~

父 Agent 通过固定目标工具发起子调用，把问题和有限资料封装成 `Brief`；子 Agent 返回结构化 `Findings`。这很像调用另一个服务并传 DTO：只传任务需要的信息，接收后检查结构和来源集合。

[ResearchHandoff](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/ResearchHandoff.java) 限制 Brief 最多五个片段、每片段最多 1200 字符，不传父会话、身份或任意 agentId。子调用复用 Runtime 的目标检查、父子关联、期限与取消，工具和记忆由子定义独立设置。返回来源 ID 必须来自本次 Brief。

这些检查能限制结构和来源范围，但无法证明摘要正确，子结果也不会自动成为父 Agent 的事实证据。样例不增加 DAG、持久任务调度或审批；需要这些机制时，再按具体业务接入。

## 回到代码验证你的改动

CLI 的模式入口在 [ContextRagApplication](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/ContextRagApplication.java)，生成资料回答的接线在 [RagAnswerService](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/RagAnswerService.java)。调用模型的路径配置上下文预算，有工具时逐轮检查，避免历史和资料越积越多。

知识库的真实 PG 测试使用独立临时 schema 和词项向量替身，不需要 Ollama。准备并授权测试 schema 后再运行，避免测试接到现役表：

~~~powershell
# 先在公共库中准备临时 agent_test_<8位随机值>_context schema 并授权。
# AGENT_PG_TEST_URL/USER/PASSWORD/SCHEMA 通过当前进程环境提供，SCHEMA 是不带 _context 的前缀。
$env:CONTEXT_RAG_PG_TEST = 'true'
mvn -pl samples/context-rag -am test '-Dtest=KnowledgeFilesTest,PgKnowledgeLibraryTest,KnowledgeIndexTest,PersistentConversationTest,ResearchHandoffTest,ContextRagApplicationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
~~~

未配置环境时条件测试会跳过，不能视作真实 PG 验证通过。命令行跨进程历史恢复另由 [ContextRagApplicationPgTest](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/test/java/quick/start/boot/agentplatform/sample/context/ContextRagApplicationPgTest.java) 验证，使用 `MDS_STORAGE_PG_TEST=true`、`AGENT_PG_TEST_*` 与专用 schema。真实模型仍要独立检查同义问法、政策例外、资料撤回和更新后的回答。
