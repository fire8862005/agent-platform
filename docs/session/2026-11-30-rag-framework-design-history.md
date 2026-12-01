> **历史快照，非现行实施要求。** 归档日期：2026-11-30。当前交付范围以[首版实施方案](../rag-framework-abstraction-design-2026-11-30.md)为准。
>
> 本文保留收敛前设计第 1–7 节全文与复核结果，仅为移动目录调整相对链接；公共维度包装器、旧 STAGING 草案等取消项不再构成交付前置条件。原始文件 SHA-256：`d549ae1fe9af6f006acc39b1c4c41a2307183c8bb8bb32517ccd363f036405c3`。

# RAG 通用治理与知识仓库框架抽象设计提案（2026-11-30）

> 本文为框架抽取实施前提案。现有样例局部修补与 Gemini 历史实测见[主报告第 14 节](../rag-production-gap-analysis-2026-11-30.md)，前轮独立证据见其第 15 节。**最新复核结论见本文第 7 节与主报告第 16 节：第 6 节“事务外预计算 + 单事务原子落库”方向通过，本轮已补正事务入口、隔离级别与证据表述；框架抽取尚未实施，相关验收仍须随实现完成。第 4 节 STAGING 草案及第 5 节针对其前提的租约建议不再作为新方案实施要求。**

---

## 1. 背景与实证根因

第 14 节记录了 Gemini 的真实 PG / Ollama 运行，提出模型选项、入库负载及跨样例复用三个方向。下述模型故障因果已按本轮独立证据更正；历史运行成功不自动证明需要平台级改造。

### 1.1 模型选项派生与调用路径边界（本轮证据更正）

- Spring AI 2.0.2 的直接 `OllamaChatModel.call(Prompt)` 路径确实会校验非空 model，并要求原生选项类型；这不能直接推导为 ChatClient 路径必然失败。
- 本机对应 sources JAR 中，`DefaultChatClientUtils` 先从 `chatModel.getOptions().mutate()` 派生 builder，再合并调用方 customizer。原通用 `defaultOptions(ToolCallingChatOptions.builder().maxTokens(512))` 在本轮 Ollama / OpenAI 工具循环探针中均保留原生类型、model 与输出上限；真实 Ollama 客户端连接本地 HTTP stub 也正常发送 model 与 num_predict=512。
- 隔离重编译上一轮 `MdsKnowledgeQa.java`，当前 6 项 QA 测试（包含新增保型测试）全过。因此不能将新增测试称为该故障的“先红后绿”，也不能将 `CustomerSupportAgent`、`BookingAgent`、`ContextRagApplication`、`LegalCaseAgent`、指南 04/05 的通用 builder 写法直接定性为全平台必现故障。
- 未委派 `getOptions()` 的 ChatModel 装饰器可复现 model cannot be null or empty；这是已证明的一条失败路径，尚不足以认定 Gemini 原失败原因。需要原始失败 harness、堆栈、依赖版本和消融对照。
- `defaults.mutate().maxTokens(n)` 可用于显式派生原生 options，但公共 helper 应按接入收益判断，不能以未证实的“全仓暗雷”作为强制迁移依据。
- 请求级 `prepare().options(...)` 还有独立快照契约：一参数路径不支持 Ollama，已有 `options(value, copier)` 可显式支持。不能为新 helper 移除同类型、独立复制与工具隔离检查，详见第 5.1 节。

### 1.2 通用缺陷 B：存储无关的向量入库治理缺失

- **维度漂移风险**：`EmbeddingModel` 实际返回向量长度与向量表声明维度不符时，若仅依赖模型名标签可能延迟暴露。维度校验仅依赖 Spring AI 原生 `EmbeddingModel` 接口，与具体向量库无关。
- **大批量入库超时风险**：真实 4.4 MB `.docx` 切出 911 个切片，一次性调用 `VectorStore.add(documents)` 触发本地 Ollama `/api/embed` 10 秒 `ReadTimeoutException`；按 16 条分批后 911 切片零超时完成，但同时暴露了**将 367 秒慢速远程 Embedding 推理包在 PostgreSQL 数据库事务内**的长事务连接占用问题（见第 4 节重点讨论）。 留存验证器的 read timeout 为 90 秒，与原失败的 10 秒不同；后续需固定 timeout 做分批对照，不能把成功单独归因于 batch 调整。

### 1.3 样板重复 C：PG/pgvector 安全发布仓库已在两处高度重复

仓库内目前已有两套几乎同构的 pgvector 知识库实现：
- [PgKnowledgeLibrary.java](../../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java)（276 行）
- [PgMdsKnowledgeStore.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/PgMdsKnowledgeStore.java)（370 行）

两者共同承载了**同事务暂存、SHA-256 不可变指纹、检索探针、乐观锁切版、embeddingProfile 校验、编码过滤键与显式 OR 分组**。HNSW 会话调优、外层 16 条批写与维度包装器属于 MDS 增强；当前 context-rag 使用 `PgIndexType.NONE` 与单次 `vectors.add`，不能计为两处已经重复实现。若后续多个业务继续按复制粘贴方式接入，任何一处漏掉安全细节都会演变为越权或生产故障。

---

## 2. 总体分层方案（对齐仓库现有模块边界）

参考仓库已有的模块划分范式（[architecture.md](../architecture.md#L27-L37) 中 `agent-platform-conversation` 与 `agent-platform-task-state` 均作为独立可选模块，以显式接口 + JDBC 实现提供类 Repository 能力），建议分三层收口：

~~~mermaid
flowchart TB
    App["业务应用（mds-assistant / context-rag / 未来业务）<br/>文档解析、OIDC 鉴权、业务拒答、厂商专属参数"]
    App --> SAI["agent-platform-spring-ai（不新增数据库或厂商依赖）<br/>可选模型选项派生<br/>透明维度校验包装器"]
    App -.->|按需引入| PG["agent-platform-knowledge-pgvector（独立可选模块）<br/>KnowledgeReleaseRepository / PgVectorKnowledgeRepository"]
    PG --> SAI
    SAI --> Core["agent-platform-core（无 Spring AI 依赖）"]
~~~

### 2.1 第一层：`agent-platform-spring-ai`（不新增存储/厂商耦合）

#### (1) 可选 `AgentContextSupport` 显式派生选项

在 [AgentContextSupport.java](../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/context/AgentContextSupport.java) 新增无厂商依赖的选项派生入口：

~~~java
public static ChatOptions.Builder<?> maxTokensOptions(ChatModel model, int maxTokens) {
    Objects.requireNonNull(model, "model");
    if (maxTokens < 1) {
        throw new IllegalArgumentException("maxTokens must be positive");
    }
    ChatOptions defaults = model.getOptions();
    if (defaults != null) {
        return defaults.mutate().maxTokens(maxTokens);
    }
    return ToolCallingChatOptions.builder().maxTokens(maxTokens);
}
~~~

- **调用边界**：返回值静态类型为 `ChatOptions.Builder<?>`，不能直接调用 `numCtx()` / `disableThinking()`。业务应显式持有原生 builder 配置厂商参数后传给 ChatClient，或使用已配置模型默认值；不加 unchecked cast，不修改共享默认对象。null 分支也不代表 ChatClient 全路径支持返回 null options 的模型实现。
- **先证实收益再迁移**：保留当前可用样例。若最终引入 helper，应验证原生选项派生、默认值不变、请求覆盖与工具第二轮行为；不把重复原生合并机制的封装当成已证明的缺陷修复。

#### (2) 存储无关的 RAG 入库治理组件（`quick.start.boot.agentplatform.springai.rag`）

> 公共化前先修正透明委派：现有内部包装器未委派 `getEmbeddingContent(Document)`，会改变部分 delegate 的批量嵌入输入。不能原样搬入公共包并宣称兼容任何 EmbeddingModel。

- **`DimensionValidatingEmbeddingModel`**（实现 `EmbeddingModel`）：
  - 构造参数：`(EmbeddingModel delegate, int expectedDimensions)`。
  - 在 `embed(Document)` 与 `call(EmbeddingRequest)` 返回时校验每个向量长度 `== expectedDimensions`，不符即抛 `IllegalStateException`，并支持与任何 `VectorStore` 组合。
- **可控分批写入（待审核是否独立为类）**：
  - 方案 1：提供轻量的 `VectorStoreBatchWriter`（或静态方法），按正整数 `batchSize` 将 `List<Document>` 切片调用 `VectorStore.add(subList)`，适用于 PG、Milvus、Qdrant 等所有 Spring AI `VectorStore`。
  - 方案 2（更克制）：若仅 pgvector 仓库使用，也可不单独暴露公共类，留在 `PgVectorKnowledgeRepository` 内部，待第二个 `VectorStore` 写入场景出现再抽出。

---

### 2.2 第二层：独立可选模块 `agent-platform-knowledge-pgvector`（类 Spring Repository 抽象）

定位类比 [agent-platform-conversation](../../agent-platform-conversation)：**不污染 `agent-platform-core` 或 `agent-platform-spring-ai` 的依赖树**，仅由选择 PostgreSQL + pgvector 版本快照模式的业务按需引入。

- **Maven 坐标**：`org.dw:quick-start-boot-agent-knowledge-pgvector`（目录 `agent-platform-knowledge-pgvector`，包名 `quick.start.boot.agentplatform.knowledge.pgvector`）。
- **核心依赖**：`quick-start-boot-spring-ai`、`spring-ai-rag`、`spring-ai-pgvector-store`、`spring-jdbc`（`postgresql` 设为 `provided` 或由应用声明 `runtime`）。
- **显式契约边界**：接口坦诚面向**支持原子版本快照发布与授权检索的知识仓库**，不假装屏蔽 Elasticsearch / Milvus 的异步最终一致差异，也不引入 Spring Data 动态代理魔术注解。

#### 核心领域类型与接口草案

~~~java
public interface KnowledgeReleaseRepository {

    StageResult stage(Release release, List<KnowledgeSource> sources);

    void publish(Release release, String expectedVersion);

    Optional<String> activeVersion(String tenant);

    List<Document> retrieve(Reader reader, String question);

    default DocumentRetriever asDocumentRetriever(Function<Map<String, Object>, Reader> readerResolver) { ... }

    record Release(String tenant, String version) {}
    record Reader(String tenant, String subject) {}
    record KnowledgeChunk(String content, String headingPath, Map<String, Object> metadata) {}
    record KnowledgeSource(String sourceId, String subject, String probe, List<KnowledgeChunk> chunks) {}
    record StageResult(int chunkCount, boolean newlyStaged, String fingerprint) {}
}
~~~

#### `PgVectorKnowledgeRepository` 内部收口的必选机制

1. **格式解析彻底解耦**：仓库只接收已分块的 `KnowledgeSource`（业务用 `DocxBlockParser`、`KnowledgeFiles` 或 `StructuredChunker` 产出），框架不捆绑任何文档解析库。
2. **安全与一致性默认开启（不可绕过）**：
   - `DimensionValidatingEmbeddingModel` 自动包装；
   - `tenant / version / audience` 统一 Base64URL 编码防 JSONPath 注入；
   - `filter.group(filter.or(tenantPublic, subject))` 强制显式分组防 OR 优先级越权；
   - `embeddingProfile`（`model:dimensions`）在 `stage / publish / retrieve` 三处强校验；
   - 乐观锁 `publish(release, expectedVersion)` 原子切换生效版本。
3. **可配项显式化**：
   - 表名与 schema 可配（如 `tablePrefix` 区分不同业务库，默认使用独立表名，并提供配套建表 SQL 脚本供应用显式执行或按开关初始化，与 `agent-platform-conversation` 保持一致）；
   - `PgIndexType`、`topK`、`similarityThreshold`、`writeBatchSize`（默认 16）、`hnswEfSearch`、`relaxedIterativeScan` 统一通过不可变 `Options` 配置。

#### 关键工程难点：消除 `stage()` 中的长事务风险（必须优先定夺）

> 以下方案 A 为原始讨论草案，尚不满足并发恢复安全要求；不得按“同指纹 STAGING 即可整版清理”的流程直接实施。第 5.4 节的所有权与 attempt 隔离契约须先补齐。

第 14 节真实压测揭示：**911 个切片在本地 CPU Ollama 上向量化耗时 367.6 秒**。当前 `PgMdsKnowledgeStore.stageDocx` 在同一个 PostgreSQL 事务内循环调用 `vectors.add(batch)`，导致数据库连接与行锁被持续占用 6 分钟以上——大文档或并发发版时极易拖垮连接池。

设计上建议比较两种方案：
- **方案 A（推荐：无长事务的两阶段状态机）**：
  - `release` 表增加状态列 `status`（`STAGING` → `READY`），`active` 表外键或发布逻辑仅允许发布 `status = 'READY'` 的版本。
  - `stage(...)` 流程：
    1. 短事务 1：插入 `(tenant, version, fingerprint, embedding_profile, status='STAGING')`（若已存在且指纹一致且为 `READY` 直接幂等返回；若指纹冲突抛不可变异常；若为上次崩溃残留的同指纹 `STAGING`，先清理该版本残留向量再重跑，保证幂等可恢复！）。
    2. **事务外**：按 `writeBatchSize = 16` 分批向量化并写入 `vectors`（此时该版本未进入 `active` 且 `status='STAGING'`，在线检索完全不可见，也不长时间锁事务！）。
    3. 探针校验：对当前 `STAGING` 版本执行 `verifyProbe`；若探针失败，清理该 `STAGING` 版本向量及记录并抛异常。
    4. 短事务 2：原子更新 `status = 'READY'`。
  - **目标（尚未证明）**：避免远程推理占用长事务；同时维持未验证版本不可发布、在线检索隔离与可恢复幂等。仅有 STAGING/READY 两个状态不足以证明这些目标。
- **方案 B（维持单事务）**：仅适合几十篇极小文档或高速 GPU 集群，需在文档与配置里硬性限定单次 `stage` 最大切片数。

---

### 2.3 第三层：业务层边界（明确什么留在应用）

以下职责继续明确留在 `samples/mds-assistant` 等具体业务应用，不进入框架：
- 具体文件格式解析器（如 `DocxBlockParser`、`KnowledgeFiles`）与外部内部文档路径配置；
- MaxKey OIDC 认证与 `OidcUser → Reader` 映射、业务角色/权限策略；
- 具体厂商调优参数（如 Ollama `disableThinking()` / `numCtx()`）；
- 知识问答拒答文案、审计/指标上报、会话历史写入策略、SSE 协议与前端展示；
- 领域黄金评测集与离线/线上质量门禁。

---

## 3. 分阶段落地计划

1. **Phase 0（证据与契约）**：保存原始失败复现；纠正默认 options 合并与测试红绿的归因，明确 prepare 快照契约、并发所有权、元数据与持久化兼容范围。
2. **Phase 1（小步、可独立验证）**：先为维度包装器内容策略等委派行为补回归，再决定公共化；分批 writer 保持仓库私有。模型 helper 仅在证明独立价值后引入，不强制全仓批量迁移。
3. **Phase 2（有条件同意独立可选 PG 模块）**：第 5 节契约审定后逐个迁移样例；真实 PG 测试必须覆盖双 worker 竞争、接管与迟到写入、失败清理、崩溃恢复、切版 CAS、租户/主体隔离、保留元数据及 HNSW 检索。不得以当前单事务测试通过替代新协议验证。

---

## 4. 提交 Codex 重点审核的 6 个决策问题

请按 `/ub-mode` 与仓库架构约束逐条评审，给出“同意 / 调整建议 / 反对”及最小替代方案：

1. **`AgentContextSupport.maxTokensOptions` 的完备性**：
   - 经 `ChatClient.builder(model).defaultOptions(AgentContextSupport.maxTokensOptions(model, maxTokens))` + `ManagedToolsAdvisor` + `ContextBudgetAdvisor` 全链路流转后，是否能对 `OllamaChatOptions`、`OpenAiChatOptions` 等厂商子类均保持具体类型和 `model` 不丢失？
   - `AgentRequest.prepare(...)` 覆盖 `options` 时是否也存在同类陷阱，是否只需文档约定还是需要在框架层加护栏？
2. **分批写入工具的粒度取舍**：
   - `VectorStoreBatchWriter`（仅按 `batchSize` 切分调用 `VectorStore.add`）是否应下沉到 `agent-platform-spring-ai/rag`，还是按 `ub-mode` 的克制原则留在 `PgVectorKnowledgeRepository` 内部（仅将 `DimensionValidatingEmbeddingModel` 下沉到 `spring-ai/rag`）？
3. **现在抽取 `agent-platform-knowledge-pgvector` 模块的时机**：
   - 当前已有 `samples/context-rag` 与 `samples/mds-assistant` 两份高度重合的 pgvector 实现，且用户计划在后续多业务复用类似 Spring Repository 的调用体验。是否同意按 Phase 1 → Phase 2 分步抽出独立可选模块？
4. **消除 `stage()` 长事务的两阶段方案（`STAGING → READY`）**：
   - 方案 A 用两段短事务 + 事务外分批向量化 + 崩溃同指纹重入清理替代单次 367 秒长事务，在并发 `stage` 同一 `(tenant, version)` 时（例如两个进程同时 stage 同版本）如何防止交错写入与误清理？是否需要加 `staging_token` 或利用 PG 行锁/唯一约束防并发撞车？
5. **模块命名、表名与 Schema 管理风格**：
   - 模块命名为 `agent-platform-knowledge-pgvector` 还是 `agent-platform-knowledge` 更贴合现有 `agent-platform-conversation` / `agent-platform-task-state`？
   - Schema 初始化应默认提供独立 SQL 文件由调用方显式初始化（如 `agent-conversation-schema.sql`），还是保留 `initializeSchema` 开关？
6. **对现有 `samples/context-rag` 的迁移范围**：
   - 迁移 `samples/context-rag` 复用新模块时，是否保留其现有 CLI 命令和外部测试行为完全兼容，不顺手扩展无关功能？

---

## 5. Codex 审核结论（2026-11-30）

**结论：同意小步收敛重复机制；当前提案需调整后才能实施。** 本轮只更新文档，没有新增框架模块或修改产品源码。测试及复现证据详见[主报告第 15 节](../rag-production-gap-analysis-2026-11-30.md)。

### 5.1 决策 1：模型选项 helper——调整

- `getOptions().mutate().maxTokens(...)` 对本次 Ollama / OpenAI 配置保留原生类型；平台工具第二轮也保型。但原通用 defaultOptions 同样通过，因为 ChatClient 已合并模型默认值。helper 不是全平台故障修复的充分依据，先暂停强制迁移五个样例与两份指南。
- `ChatOptions.Builder<?>` 不暴露厂商方法。厂商参数留在业务原生 builder，不用强转伪造静态类型，不修改模型共享默认对象。
- prepare 的一参数 options 目前仅接受已知快照类型；Ollama 按现有 `options(value, copier)` 明确提供保持具体类型、独立且隔离嵌套可变值的复制器。OpenAI 已有专用快照实现。不可把任意 provider 的 mutate/build 视为深复制，也不移除工具与 toolContext 隔离。
- 本轮原生默认值、通用配置、请求覆盖与工具循环均有探针；未证明需要额外通用 runtime merge/厂商识别护栏。ChatModel 装饰器须正确委派 getOptions，保留 ContextBudgetAdvisor 的最终输出上限校验。

### 5.2 决策 2：分批 writer——同意保持内部

仅 PG 仓库实际复用时，先使用私有方法和正整数配置，不新增公共 VectorStoreBatchWriter。默认 16 是现有环境的经验值，不是任意模型的超时保证。以后出现第二种实际向量存储写入需求再抽取。

维度校验可独立公共化，但必须先证明透明委派：当前内部类包装后将自定义 `metadata-prefix:body` 嵌入输入变成 `body`。至少覆盖 getEmbeddingContent、单条/批量调用、维度异常与 delegate 的默认选项、响应元数据、异常语义，不能只校验长度后原样搬迁。

### 5.3 决策 3：独立 PG 模块——有条件同意

两套样例的共同发布与授权机制足以支持一个显式可选模块，推荐 `agent-platform-knowledge-pgvector`，不再同时引入无实际后端的通用 Knowledge 接口模块、代理或自动扫描。先完成本节契约再实现；复用已有 Spring AI DocumentRetriever，不重新发明检索 SPI。HNSW、批写和维度校验是从 MDS 带来的增强，不能冒称已有两处重复。

公共输入边界必须明确：

- Release / Reader / source ID / probe 非空、subject 空值的租户公开语义、重复 source ID、正整数与阈值范围；List/Map 做独立不可变快照，限制或规范化元数据值类型。
- tenant/version/audience、其编码键、source、headingPath、embeddingProfile、attempt 等治理键为保留字段；拒绝业务覆盖，不能先写系统字段再让业务 putAll 覆盖。
- fingerprint 采用确定序列化，包含内容、顺序、标题、可见性、probe、profile 及所有影响检索/公开结果的元数据；不能只 hash 正文后允许同版本改变权限或引用定位。
- 固定授权 pre-filter 不能被 readerResolver、Query 上下文或 post-filter 覆盖；probe 绑定当前 release/attempt 与该 source 可见性。定义首次 publish、陈旧 expectedVersion、重复 publish 与 profile 不一致时的行为。

### 5.4 决策 4：两阶段状态机——调整；原流程不能直接实施

同指纹 STAGING 可能仍有活跃 worker，不能直接认定为崩溃残留。唯一约束只防重复插入，行锁若贯穿远程推理又回到长事务；只在 READY 更新时校验 token，也挡不住旧 worker 的迟到写入或整版清理。

建议先约定以下最小不变量，再写实现：

1. 同一 release 只允许一个活跃 owner；短事务 CAS 获取或接管 lease/attempt。租约未过期的竞争请求明确返回进行中/冲突，不清理其他 worker。
2. 每个 attempt 有不可混淆的 token/generation。向量 ID、过滤与清理按 attempt 隔离；旧 worker 即使迟到写入，也不能进入新 attempt 或删除其数据。终态 CAS 失败后不得发布。
3. READY 原子绑定获胜 attempt，在完整写入计数与探针通过后才可提交；在线检索由 active release 解析到该 attempt。READY 版本不可继续追加或被重入清理。
4. publish 在短事务中检查 READY、profile 与 expectedVersion，切换到确定的不可变快照。普通 active→release 外键本身不能表达 status=READY，需明确事务内检查/约束方案。
5. 清理只作用于已失去所有权的具体 attempt，且可幂等重试；定义 lease 过期、续约失败、embedding 中断、写到一半崩溃、READY 后发布前崩溃的恢复行为。

验收必须用真实 PG 和受控 latch 制造 A/B 同时 stage、A 超时后 B 接管、A 迟到写与迟到清理、探针失败、READY 前 publish、同/异指纹重试及并发切版。当前代码没有这套状态机，本轮未将推演冒充已实现漏洞或并发测试通过。若近期无这类需求，保持样例单事务并明确规模、耗时、并发上限，比仓促发布错误的通用恢复协议更合适。

### 5.5 决策 5：命名和 schema——同意显式 PG 命名，调整初始化默认值

- 使用 `agent-platform-knowledge-pgvector` 及提议坐标，体现后端特性；依赖保持可选，不向 core / spring-ai 引入 JDBC、PG 或厂商 starter。PG driver 由使用应用声明 runtime。
- 生产默认显式执行单一权威 SQL/迁移资源；initializeSchema 如保留，仅供显式开发/测试启用，默认 false。不要同时维护两套会漂移的 DDL，也不在每次 open 静默建表/升级。
- table/schema 配置是 SQL 标识符边界，需校验并安全引用；向量表、release、active、attempt 表及索引命名保持一致。数据库 schema 演进与存量数据迁移应有独立说明，不把建表成功当成迁移成功。

### 5.6 决策 6：context-rag 迁移——同意保留外部行为

保留现有 CLI、参数/默认值、错误行为、来源与引用元数据及测试契约，逐个样例迁移，不顺手扩展功能。迁移前钉住原有行为；表名、过滤键、profile、ID 或返回值变化涉及持久数据时，显式说明兼容范围与迁移/重建方案，不默认覆盖已有库。当前未实施迁移，本轮相关 Maven Reactor 也未包含 context-rag，不能宣称新模块及迁移已验证。

---

## 6. 修订后极简实施契约（回应第 5 节，提交 Codex 复核定稿）

> 本节基于本机 `D:\m2` Spring AI 2.0.2 字节码（`DefaultChatClientUtils`、`EmbeddingModel`、`PgVectorStore`）及 `PgKnowledgeLibrary` / `PgMdsKnowledgeStore` 现有测试逐条核实后起草，**完全采纳第 5 节全部 6 项审定与主报告第 15 节 `REVIEW-01`–`REVIEW-04`**。用户已拍板选择**极简架构**：保留 `KnowledgeReleaseRepository` 抽象，将远程向量计算移出数据库事务；不引入分布式 Lease/Attempt 恢复状态机，采用**事务外分批预计算向量 + 单事务原子落库**。这能移除事务中的远程 Embedding 等待，但数据库阶段仍受写入量、索引、探针、锁等待与提交耗时影响，不承诺毫秒级完成。当前仍**未修改任何产品源码**。

### 6.1 范围收敛（回应决策 1 与决策 2）

1. **取消模型选项公共 helper 与全仓批量迁移**：
   - 已复核 `DefaultChatClientUtils.toChatClientRequest` 字节码：Spring AI 2.0.2 在 `ChatClient` 路径本身会先执行 `chatModel.getOptions().mutate()` 再 `combineWith(optionsCustomizer)`；未委派 `getOptions()` 的 Lambda 装饰器已被独立探针证明能触发 `model cannot be null or empty`，但留存材料未补齐首轮原始失败脚本、堆栈及消融对照，故第 14 节历史故障的实际根因仍待核实。
   - **不新增** `AgentContextSupport.maxTokensOptions`，**不批量迁移** 5 个样例与指南 `04/05`；保留 `PreparationSnapshots` 快照隔离与 `ContextBudgetAdvisor` 最终校验不变。
2. **分批向量化保持仓库私有**：
   - 不在 `agent-platform-spring-ai/rag` 新增公共 `VectorStoreBatchWriter`；分批预计算保持为 `PgVectorKnowledgeRepository` 内部私有方法（正整数配置 `embeddingBatchSize`，默认 `16` 注明为现有环境经验值，不作为任意模型超时保证）。
3. **Phase 1 唯一公共下沉组件：`DimensionValidatingEmbeddingModel`（全方法透明委派）**：
   - 包路径：`quick.start.boot.agentplatform.springai.rag.DimensionValidatingEmbeddingModel`。
   - 构造校验：`delegate != null`，`expectedDimensions > 0`。
   - **必须显式覆写并委派 `EmbeddingModel` 全部 8 个方法**，禁止因落入接口 `default` 方法而绕过 `delegate` 的自定义策略（已通过字节码确认 `EmbeddingModel.embed(List<Document>, ...)` 默认实现会调用 `this::getEmbeddingContent`）：
     - `call(EmbeddingRequest)` → `delegate.call(request)`：校验 `response != null && response.getResults() != null`（缺失抛 `IllegalStateException`），若 `request.getInstructions()` 非空则校验结果数非空，且每条 `Embedding.getOutput()` 非空且长度 `== expectedDimensions`；原样返回 `response`（完整保留 `EmbeddingResponseMetadata`、结果顺序与索引）。
     - `embed(Document)` → `delegate.embed(document)`：校验返回向量长度 `== expectedDimensions`。
     - `getEmbeddingContent(Document)` → 直接委派 `delegate.getEmbeddingContent(document)`。
     - `embed(String)` → `delegate.embed(text)`：校验返回向量长度 `== expectedDimensions`。
     - `embed(List<String>)` → `delegate.embed(texts)`：逐条校验长度 `== expectedDimensions`。
     - `embed(List<Document>, EmbeddingOptions, BatchingStrategy)` → 直接委派 `delegate.embed(documents, options, batchingStrategy)`，逐条校验返回向量长度 `== expectedDimensions`（同时保留自定义 `getEmbeddingContent` 与自定义批量逻辑）。
     - `embedForResponse(List<String>)` → `delegate.embedForResponse(texts)`：校验每条结果向量长度，原样返回 `EmbeddingResponse`。
     - `dimensions()` → `int actual = delegate.dimensions()`，校验 `actual == expectedDimensions`（不符抛 `IllegalStateException`）后返回。
   - **异常语义与批量完整性**：`delegate` 自身抛出的异常原样透传，不做吞并或包装。返回集合/响应必须非空引用、无缺失元素，结果数须与对应输入数相等（空输入的行为遵从原接口），且每条向量维度正确；否则抛 `IllegalStateException`，不得静默截断、补向量或按错误位置关联。

---

### 6.2 模块边界、SQL 标识符与单一权威 Schema（回应决策 3 与决策 5）

- **模块与依赖**：
  - 目录 `agent-platform-knowledge-pgvector`，坐标 `org.dw:quick-start-boot-agent-knowledge-pgvector`，包名 `quick.start.boot.agentplatform.knowledge.pgvector`。
  - 依赖 `quick-start-boot-spring-ai`、`spring-ai-rag`、`spring-ai-pgvector-store`、`spring-jdbc`；`org.postgresql:postgresql` 设为 `optional`（`test` 范围验证），由业务应用声明 `runtime`。不向 `agent-platform-core` 或 `agent-platform-spring-ai` 引入 JDBC/PG 依赖，不引入 Spring Data 代理或自动扫描。
- **SQL 标识符安全校验与统一命名**：
  - `schemaName`（默认 `"public"`）与 `tablePrefix`（默认 `"agent_knowledge"`）必须严格匹配 `^[a-z_][a-z0-9_]{0,39}$`（拒绝大写、空格、引号、分号、点号及超长前缀，确保追加最长后缀 `_vectors_index` 仍远低于 PostgreSQL 63 字节限制）。
  - 所有手写 JDBC SQL 对 schema 与表名均使用双引号安全引用（`"<schema>"."<table>"`）。
  - 仅需 **3 张精简表**（与现有 `mds_knowledge_*` / `sample_knowledge_*` 同构，无额外状态机/attempt 表）：
    - 向量表：`<prefix>_vectors`（索引 `<prefix>_vectors_index`，符合 Spring AI 2.0.2 `PgVectorStore` 默认列定义：`id uuid PRIMARY KEY, content text, metadata json, embedding vector(<D>)`）
    - 版本主表：`<prefix>_release`
    - 生效指针表：`<prefix>_active`
- **单一权威 Schema 与初始化默认值**：
  - 仓库内仅维护一份权威 DDL 模板（`agent-knowledge-pgvector-schema.sql`）与纯函数渲染器 `PgVectorKnowledgeSchema.renderSql(schemaName, tablePrefix, dimensions, indexType)`，供生产迁移工具（Flyway/Liquibase/DBA）显式执行。
  - `Options.initializeSchema` **默认 `false`**（生产环境打开仓库不执行任何隐式 DDL，并令 `PgVectorStore.initializeSchema(false)`）；仅当开发/测试显式开启 `initializeSchema = true` 时，由同一份权威 DDL 渲染器建表，**杜绝维护两套会漂移的 DDL**。

~~~sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS "<schema>"."<prefix>_vectors" (
    id uuid PRIMARY KEY,
    content text,
    metadata json,
    embedding vector(<D>)
);
-- 当 indexType 为 HNSW 或 IVFFLAT 时按配置渲染对应 "<prefix>_vectors_index" 索引 DDL

CREATE TABLE IF NOT EXISTS "<schema>"."<prefix>_release" (
    tenant text NOT NULL,
    version text NOT NULL,
    fingerprint text NOT NULL,
    embedding_profile text NOT NULL,
    PRIMARY KEY (tenant, version)
);

CREATE TABLE IF NOT EXISTS "<schema>"."<prefix>_active" (
    tenant text PRIMARY KEY,
    version text NOT NULL,
    FOREIGN KEY (tenant, version)
        REFERENCES "<schema>"."<prefix>_release" (tenant, version)
);
~~~

---

### 6.3 公共输入边界、保留元数据键、确定性指纹与授权检索（回应决策 3）

> **本轮补正的事务入口契约（待实现）**：`stage`、`publish`、`retrieve` 由仓库管理自己的数据库事务；在任何数据库预检或模型调用之前，若当前线程 `isActualTransactionActive()` 或 `isSynchronizationActive()` 为真，则明确拒绝调用。拒绝外层同步作用域也包括可能保留 JDBC 连接的 `PROPAGATION_SUPPORTS`。业务需在这些作用域之外调用；不要用 `REQUIRES_NEW` / `NOT_SUPPORTED` 的挂起行为冒充释放外层已占用连接。数据库阶段显式采用 `READ_COMMITTED`，不依赖连接池默认值。此契约只约束本仓库管理的线程绑定资源，不能承诺释放业务自行持有的连接。理由与隔离探针见第 7.2 节。

#### 1. 公共接口与不可变值对象校验

~~~java
public interface KnowledgeReleaseRepository {

    StageResult stage(Release release, List<KnowledgeSource> sources);

    void publish(Release release, String expectedVersion);

    Optional<String> activeVersion(String tenant);

    List<Document> retrieve(Reader reader, String question);

    default DocumentRetriever asDocumentRetriever(Function<Map<String, Object>, Reader> readerResolver) { ... }

    record Release(String tenant, String version) {}
    record Reader(String tenant, String subject) {}
    record KnowledgeChunk(String content, String headingPath, Map<String, Object> metadata) {}
    record KnowledgeSource(String sourceId, String subject, String probe, List<KnowledgeChunk> chunks) {}
    record StageResult(int chunkCount, boolean newlyStaged, String fingerprint) {}
}
~~~

- **字段校验与快照**：
  - `Release`：`tenant`、`version` 均非 `null` 且非空白（`isBlank()` 抛 `IllegalArgumentException`）。
  - `Reader`：`tenant` 非 `null` 且非空白；`subject` 为 `null` 表示仅检索租户公开文档，非 `null` 时不得空白（兼容现有 `Reader(tenant, "alice")`）。
  - `KnowledgeSource`：`sourceId`、`probe` 非空白；`subject` 为 `null` 表示租户公开文档，非 `null` 时不得空白；`chunks` 非空列表且无 `null` 元素，构造时做 `List.copyOf` 不可变快照；同一次 `stage` 调用中 `sourceId` 不允许重复（抛 `IllegalArgumentException`），`sources` 不能为空列表。
  - `KnowledgeChunk`：`content` 非空白；`headingPath` 允许 `null`（不写入多余元数据，兼容 `context-rag`；非 `null` 时不得空白并写入 `headingPath`）；`metadata` 允许 `null`（规范化为 `Map.of()`），非空时做独立不可变快照，**仅接受安全标量值**（`String`、`Boolean`、`Integer`、`Long`、有限 `Double`——拒绝 `NaN`/`Infinity`、`null` key、`null` value 及嵌套/可变集合对象）。
  - `Options` 数值范围：`dimensions > 0`、`topK > 0`、`0.0 <= similarityThreshold <= 1.0`、`embeddingBatchSize > 0`（默认 `16`）、`maxChunksPerRelease > 0`（默认 `10_000`）、`hnswEfSearch >= 0`、`initializeSchema` 默认 `false`。

#### 2. 保留治理元数据键（禁止业务覆盖）

- 保留键集合（固定常量）：`tenant`、`tenant_key`、`version`、`version_key`、`audience`、`audience_key`、`source`、`headingPath`、`embeddingProfile`、`embedding_profile`、`chunk_index`。
- 在 `KnowledgeChunk` 构造时即检查 `metadata.keySet()`，命中任一保留键立即抛 `IllegalArgumentException`。
- 写入 `Document` 元数据时，先拷贝已校验的业务元数据，再写入系统治理字段并封装为不可变 `Map`（系统键：`tenant_key`、`version_key`、`version`、`audience_key`、`source`、`chunk_index`，以及非空时的 `headingPath`），杜绝先写系统键再被业务 `putAll` 覆盖。

#### 3. 确定性指纹（SHA-256）

- 不依赖无序 Map 或 `ObjectMapper` 默认配置；使用显式长度前缀（4 字节大端字节数 + UTF-8 字节）确定序列化后计算 SHA-256：
  1. 协议版本标签 `"knowledge-release-fp-v2"` + `embeddingProfile`（`model:dimensions`）；
  2. 按 `sourceId` 字典序升序排序的每个 `KnowledgeSource`：`sourceId`、`audience`（`"tenant"` 或 `"subject:" + subject`）、`probe`；
  3. 每个 `KnowledgeSource` 内按原始顺序排列的每个 `KnowledgeChunk`：`content`、`headingPath` 存在标志与文本（明确区分 `null` 与非空）、以及按 key 字典序排列的业务 `metadata` 条目（含类型标签 `S:`/`B:`/`I:`/`L:`/`D:` 与规范值字符串，其中 `-0.0` 规范化为 `0.0`）。
- 保证：同一版本下改变内容、切片顺序、标题、权限可见性、probe、`embeddingProfile` 或任意影响检索/引用的业务元数据，均会产生不同指纹并在版本已暂存后被不可变约束拒绝。

#### 4. 固定授权 Pre-filter 与 `publish` 完整语义

- **授权 Pre-filter 不可绕过**：
  - `retrieve(Reader, String)`：
    1. 短查询 `<prefix>_active` 关联 `<prefix>_release` 获取 `(version, embedding_profile)`；无生效版本返回 `List.of()`；`embedding_profile` 不符抛 `IllegalStateException`。
    2. **事务外**调用 `validatedEmbeddings.embed(question)` 计算单条 query 向量（前置只读查询已释放本仓库连接，入口符合上述事务契约）。
    3. 在短事务内（若启用 HNSW 调优则执行 `SET LOCAL hnsw.ef_search` / `SET LOCAL hnsw.iterative_scan = relaxed_order`），使用局部预计算 `PgVectorStore` 执行检索，强制绑定固定 `Filter.Expression`：
       `tenant_key == enc(tenant) AND version_key == enc(version)` 且 `AND` 可见性条件（`subject == null` 仅 `audience_key == enc("tenant")`；`subject != null` 强制 `filter.group(filter.or(tenantPublic, audience_key == enc("subject:" + subject)))`）。
  - `asDocumentRetriever(readerResolver)` 仅解析可信 `Reader`（返回 `null` 抛 `IllegalStateException`），直接调用 `this.retrieve(reader, query.text())`，**完全忽略 `Query.context()` 中任何外部 filter 参数**。
- **`publish(Release, String expectedVersion)`**：
  - 在单个短事务内：
    1. 查 `<prefix>_release`：不存在抛 `IllegalStateException("release not staged: ...")`；`embedding_profile` 不匹配抛 `IllegalStateException("embedding profile differs from the staged release")`。
    2. `expectedVersion == null` 执行 `INSERT INTO <prefix>_active (tenant, version) VALUES (?, ?) ON CONFLICT (tenant) DO NOTHING`；`expectedVersion != null`（不得空白）执行 `UPDATE <prefix>_active SET version = ? WHERE tenant = ? AND version = ?`。
    3. 若影响行数为 0：查询当前 `<prefix>_active.version`；若已等于目标 `version` 则幂等成功，否则抛 `ConcurrentModificationException`。

---

### 6.4 缩短事务持有时间的极简方案：事务外分批预计算向量 + 单事务原子落库（回应决策 4）

> **核心权衡**：第 14 节保留了 Gemini 的 911 切片 / 367.6 秒历史运行记录，但未留存可独立核对的数据库阶段分项计时，不能据此认定批写仅需 `< 0.2s` 或事务必然毫秒级完成。911 × 1024 维 `float[]` 的原始元素为约 3.73 MB，10,000 × 1536 维为约 61.44 MB（58.59 MiB）；这些都不包括正文、元数据、对象、Map、JSON/JDBC 转换或临时副本。采用事务外预计算的收益是移除事务中的远程模型等待，同时保留单事务原子回滚；实际数据库时长和进程峰值内存必须单独测量。

#### 1. `stage(Release, List<KnowledgeSource>)` 四步执行流

1. **Step 0：先执行事务入口检查，再输入校验、规模护栏与只读预检（不承诺固定耗时）**
   - 校验所有 `Release` / `KnowledgeSource` / `KnowledgeChunk` 约束、去重 `sourceId`、统计总切片数 `totalChunks`；若 `totalChunks > options.maxChunksPerRelease()` 立即抛 `IllegalArgumentException`。
   - 计算确定性 SHA-256 `fingerprint`。
   - 只读查询 `<prefix>_release` 是否已有 `(tenant, version)`：
     - 已存在且 `embedding_profile` 不符 → 立即抛 `IllegalStateException`（0 次远程 Embedding）；
     - 已存在且 `fingerprint` 不符 → 立即抛 `IllegalStateException("staged release is immutable; choose a new version")`（0 次远程 Embedding）；
     - 已存在且两者一致 → 直接幂等返回 `StageResult(totalChunks, newlyStaged=false, fingerprint)`（0 次远程 Embedding）。
2. **Step 1：事务外分批预计算全部切片与探针向量（本仓库不持有数据库连接）**
   - 为每条切片构造携带唯一随机 UUID 的 `Document`（确保即使两条切片正文相同也具备唯一 ID）。
   - 按 `options.embeddingBatchSize()`（默认 `16`）分批调用 `validatedEmbeddings.embed(batch, EmbeddingOptions.builder().build(), docs -> List.of(docs))`（透明复用 `delegate` 的 `getEmbeddingContent` 与批量能力，同时逐条校验维度），建立本次调用局部不可变映射 `docVectorsById`。
   - 对全部 `sources` 去重后的 `probe` 文本逐一调用 `validatedEmbeddings.embed(probe)`，建立局部不可变映射 `probeVectorsByText`。
   - **任一批次超时、网络异常或维度不符**：此时尚未开启任何 DB 事务，数据库一字节未写，原样抛异常退出，零脏数据。
3. **Step 2：构造本次调用局部的 `PrecomputedEmbeddingModel` 与无状态 `PgVectorStore`**
   - `PrecomputedEmbeddingModel` 仅从本次调用的局部只读 Map 查找向量（`embed(List<Document>, ...)` 按 `doc.getId()` 取预计算向量；`embed(String)` 按 `probe` 文本取预计算向量）；遇到未预计算的键直接抛 `IllegalStateException`（**fail-closed，不得回退到远程 Embedding**）。
   - 缓存模型显式实现 `dimensions()` 返回已校验的配置维度；局部 `PgVectorStore` 同时显式设置 `.dimensions(options.dimensions())`、`initializeSchema(false)`、`vectorTableValidationsEnabled(false)`。独立探针已确认构造及 `afterPropertiesSet()` 的这条路径不执行 SQL；显式维度还避免观测代码调用默认 `embed("Test String")` 后吞异常回退至 1536。缓存及 store 均局限于本次调用。
4. **Step 3：PostgreSQL 单事务原子落库与探针验证（零远程 Embedding 调用）**
   - 在已拒绝外层事务/同步作用域的前提下，以显式 `READ_COMMITTED` 的 `TransactionTemplate` 开启仓库自有事务；事务及锁等待超时须由实现/部署配置明确并验收，不能依赖“预计很快”：
     1. 执行 `INSERT INTO "<schema>"."<prefix>_release" (tenant, version, fingerprint, embedding_profile) VALUES (?, ?, ?, ?) ON CONFLICT (tenant, version) DO NOTHING`；
     2. 若返回 `0`（说明并发请求在 Step 1 算向量期间抢先提交了同一版本）：同事务查询已提交的 `(fingerprint, embedding_profile)`——均一致则幂等返回 `newlyStaged = false`（不写任何向量），不一致则抛 `IllegalStateException`；
     3. 若返回 `1`：调用局部预计算 `PgVectorStore.add(documents)` 批量落库；若启用 HNSW 调优则在同事务执行 `SET LOCAL`；逐一执行 `verifyProbe`（同样仅走本地预计算向量，零远程 Embedding 请求）；
     4. 任意异常（含探针失败）→ **PostgreSQL 原生事务原子回滚**，`<prefix>_release` 与 `<prefix>_vectors` 自动全部撤销，无任何残留或孤儿向量。

#### 2. 明确承认的适用边界与并发语义

- **规模上限**：`options.maxChunksPerRelease()`（默认 `10_000`）只限制切片数量，不是 40–60 MB 的堆内存硬上限；正文/元数据长度、向量维度和转换副本仍影响峰值。当前有界发版方案须按目标数据做容量验收；若需要硬内存预算，应另行限定字节数与维度，不能用切片计数代替。未来超大规模需求再按实际约束选择分片或租约协议。
- **并发 `stage` 同版本语义**：
  - 在显式 `READ_COMMITTED` 下，两个进程同时 `stage` 同版本且同指纹时，`ON CONFLICT DO NOTHING` 等待获胜事务结束；正常完成时**仅一方写入向量，另一方读到获胜版本并幂等返回 `newlyStaged = false`**。锁等待/事务超时应明确报错并允许重试，不承诺等待数百毫秒；
  - 两个进程同时 `stage` 同版本但异指纹时，先提交者胜出，后提交者抛 `immutable` 且写入 0 条向量；
  - 并发撞车时可能重复计算向量；此方案用这一代价换取单事务原子性，无需分布式状态机或孤儿清理。并发频率、写入及探针耗时需实测。
- **崩溃语义**：Step 1 未写入数据库；Step 3 提交前崩溃，待 PostgreSQL 检测断连并中止事务后，不留下已提交的半成品，可用同一版本重试。提交后、`publish` 前崩溃，重复 `stage` 经只读预检幂等返回，再 `publish` 切版。断连检测、锁等待与事务提交不承诺固定毫秒数。

---

### 6.5 样例迁移与持久化兼容边界（回应决策 6）

1. **逐个迁移顺序**：
   - Step 1：先在 `agent-platform-spring-ai/rag` 落地全透明 `DimensionValidatingEmbeddingModel` 与回归测试，令 `PgMdsKnowledgeStore` 复用；
   - Step 2：落地 `agent-platform-knowledge-pgvector` 模块并完成真实 PG 集成与并发验收；
   - Step 3：迁移 `samples/mds-assistant`（`PgMdsKnowledgeStore` 收敛为 `DocxBlockParser + StructuredChunker + KnowledgeReleaseRepository` 薄门面，`tablePrefix = "mds_knowledge"`，不改外部 HTTP/SSE/前端与现有单测行为）；
   - Step 4：迁移 `samples/context-rag`（`PgKnowledgeLibrary` 收敛为 `KnowledgeFiles + KnowledgeReleaseRepository` 薄门面，`tablePrefix = "sample_knowledge"`、`PgIndexType.NONE`、`topK = 4`、`similarityThreshold = 0.35`；严格保留全部 CLI `--sample.mode=help|memory|rag|handoff|stage|publish|search`、配置项、异常文案、`RagAnswerService.Citation(chunkId, sourceId, version)` 及 `PgKnowledgeLibraryTest` 契约，不顺手扩展无关功能）。
2. **存量持久化兼容声明**：
   - 3 张表结构（`<prefix>_vectors`、`<prefix>_release`、`<prefix>_active`）与现有 `mds_knowledge_*` / `sample_knowledge_*` 保持一致；
   - 指纹算法升级为确定性长度前缀 SHA-256（`knowledge-release-fp-v2`）：已发布的存量版本仍可正常按 `embedding_profile` 检索，新版本直接按新指纹 `stage + publish`；对旧版已暂存版本号重复 `stage` 会因新旧指纹格式不同触发不可变保护（预期安全行为，需用新版本号或重建表），该兼容边界将在模块与样例 README 中显式标注。

---

### 6.6 真实 PG 验收清单（含 `REVIEW-04` 固定变量要求）

在本地 Docker `pgvector/pgvector:0.8.1-pg17` 上执行以下必选验收项：

1. **Phase 1 透明委派回归**：覆盖自定义 `getEmbeddingContent`（`metadata-prefix:body`）、`embed(Document)`、`embed(String)`、`embed(List<String>)`、`embed(List<Document>, options, batchingStrategy)`、`embedForResponse`、`call(EmbeddingRequest)`、`dimensions()`、响应元数据透传、delegate 异常原样透传与维度不匹配抛 `IllegalStateException`。
2. **Phase 2 真实 PG 验收矩阵**：
   - **事务外预计算与事务内零远程调用断言**：分别从普通入口、外层 `@Transactional`、`PROPAGATION_SUPPORTS` 同步作用域调用；后两者须在任何 SQL/模型调用之前被拒绝。普通入口的受控模型钩子同时断言无实际事务、无事务同步作用域、目标 DataSource 无线程绑定连接；事务内缓存缺键不得访问远程模型。
   - **分批与规模护栏**：验证 `embeddingBatchSize` 整批/非整批切分、最大单批尺寸不超过配置值，以及超过 `maxChunksPerRelease` 快速拒绝且 0 次模型调用；
   - **并发 `stage` 同版本**（`CountDownLatch` 双线程、真实 PG）：明确断言数据库事务隔离级别为 `READ_COMMITTED`；同指纹并发仅一方写库且另一方幂等，异指纹一方成功另一方抛 `immutable`，均无多余向量。增加锁等待/事务超时的失败与重试用例。
   - **原子回滚与重入**：批计算中异常（0 行入库）、探针失败（`release` 与 `vectors` 原子回滚，随后 `publish` 抛 `not staged`，同版本换正确内容可重新 `stage`）；
   - **幂等预检与不可变保护**：已暂存版本同指纹重入 0 次模型调用；异指纹 / 改变 metadata / 改变切片顺序 / 改变 headingPath / 改变可见性均 0 次模型调用即抛 `immutable`；异 `embeddingProfile` 抛 profile 不匹配；
   - **并发 `publish` CAS**：首次 `null`、陈旧 `expectedVersion` 抛 `ConcurrentModificationException`、重复 `publish` 已生效版本幂等；
   - **安全与 Schema 边界**：跨租户/跨主体/仅租户公开（`subject=null`）隔离、JSONPath 注入字符、保留元数据键拒绝、`asDocumentRetriever` 忽略外部污染 filter、SQL 非法标识符拒绝、`initializeSchema = false`（显式执行权威渲染 SQL 建表）与 HNSW `ef_search` + `relaxed_order` 检索。
3. **验证器严谨性（回应 `REVIEW-04`）**：若执行大文档批写超时对照，固定相同 `readTimeout`、模型、输入与环境，仅改变 `embeddingBatchSize`；验证器所有失败分支必须以非零退出码终止并留存脱敏参数与完整 stdout 日志。

## 7. Codex 对第 6 节的继续复核（2026-11-30）

### 7.1 审定范围与结论

- 对照上轮交付哈希与本轮快照，13 个受检文件中仅本提案更新；11 份源码/配置/测试未变，主报告原文未变。当前没有 `agent-platform-knowledge-pgvector` 模块，也没有公共 `DimensionValidatingEmbeddingModel` 的新增实现。本轮只改两份文档及 `target/` 内审核产物。
- **主方案方向通过**：预计算所有切片及 probe 向量后，再在一个数据库事务中插入 release、写向量并验证 probe，可以保留原子回滚，同时移除事务内远程推理等待。原 STAGING 清理交错的前提已消失，`REVIEW-02` 不再阻挡该替代方案，也不要求为此补租约/attempt 状态机。
- 取消公共模型选项 helper 与全仓迁移、私有批处理、单一 DDL 权威来源、固定授权过滤、两个样例分步迁移，均符合本轮收敛方向。`source` 与现有 `KnowledgeIndex.SOURCE` / 引用字段一致；存量指纹不兼容已被第 6.5 节显式声明。
- 本轮已将下列边界补入第 6 节，作为**待实现、待模块级验收的契约**。不能将文档清单、隔离 API 探针或上轮测试写成新模块已交付。

### 7.2 新增问题与最小补正

| 编号 / 优先级 | 核实结果 | 本轮文档补正 / 下一步实现要求 |
| --- | --- | --- |
| REVIEW-05 / P1（实施前）：事务外计算缺少入口边界 | 普通 `TransactionTemplate` 默认 REQUIRED；外层事务中的预计算仍处于该事务并持有连接，内部模板也加入外层，正常返回后仍可被外层回滚。另一个 `SUPPORTS` 反例中，`isActualTransactionActive()==false`，只读预检却在线程上保留了连接，原第 6.6 节单一断言会漏检。 | 在任何 SQL/模型调用前拒绝已有实际事务或 Spring 事务同步作用域，明确由仓库拥有事务；验收普通入口与两类外层作用域。挂起外层事务不会释放其已持有连接，不能用挂起来宣称零占用。 |
| REVIEW-06 / P2：并发幂等依赖隔离级别 | 真实 PG 双连接交错：READ_COMMITTED 的冲突 INSERT 返回 0，后续 SELECT 可读获胜指纹；REPEATABLE_READ 相同交错得到 SQLSTATE 40001。默认 TransactionTemplate 的 ISOLATION_DEFAULT 会把结果交给部署配置。 | 明确设置并验收 READ_COMMITTED；不承诺任意默认隔离级别下均直接幂等成功。锁等待/事务超时明确报错并可重试，不吞异常伪造成功。 |
| REVIEW-07 / P2：时间与内存保证超出证据 | 未留存可核对的“911 条 DB 批写 <0.2s”分项计时；去掉 HTTP 仍有 JDBC、索引、每源 probe、锁和提交耗时。10,000 × 1536 × 4 = 61.44 MB 仅为原始 float 元素，切片数量也不限制正文/元数据字节数。 | 删除“毫秒级”“等待数百毫秒”“40–60 MB 堆上限”等保证；分别测 DB 阶段耗时、锁等待、probe 总数及峰值内存，再确定适用规模和超时。 |
| REVIEW-01 / P2（证据项继续保留） | 第 6.1 节曾将已复现的缺失 getOptions 装饰器失败路径写成历史首轮唯一原因，与第 1.1 / 5 节及主报告第 15 节证据边界冲突。留存 live verifier 当前已委派 getOptions，不能重建初始失败状态。 | 改回“已证明的失败路径，历史实际根因待原始材料核实”；不重新要求已经取消的公共 helper 或样例批量迁移。 |

### 7.3 Spring AI 2.0.2 实施细节核验

1. 本机对应 sources JAR 确认 EmbeddingModel 的确有第 6.1 节列出的 8 个方法；默认文档批处理经 `this::getEmbeddingContent`，显式委派整个批量入口可保留 delegate 的自定义策略。`REVIEW-03` 的设计响应可接受，现有私有包装器未因文档变动而自动修复。
2. `PgVectorStore` 关闭 schema 初始化及校验时，构造和 `afterPropertiesSet()` 可以不执行 SQL，隔离探针已验证。需另显式给出维度：默认 `EmbeddingModel.dimensions()` 调用 `embed("Test String")`，缓存模型找不到该键；PgVectorStore 的观测维度路径会捕获这个异常并回退 1536。此处已改为缓存模型返回配置维度、builder 显式传维度，避免误导性回退；未认定该回退已造成现有数据损坏。
3. 批量预计算必须校验返回数量恰等于输入数量，且无缺失向量，再建立 ID 映射；仅“逐条检查已有向量长度”不足以保证完整关联。指纹中 sources 排序是规范化，影响指纹的顺序指切片顺序；实现还须明确 source/chunk/metadata 的集合计数或结构标记，并用行为测试固定编码协议，不能只写“长度前缀”而省略结构。

### 7.4 本轮执行、产物与未执行范围

| 验证 | 实际结果 |
| --- | --- |
| Spring/JDBC/H2 与 Spring AI API 隔离探针 | JDK 25、Spring 7.0.10、Spring AI 2.0.2，**12 项断言通过**；覆盖外层事务、外层回滚、SUPPORTS 保留连接、入口拒绝策略、无 SQL 构造与显式维度。是契约可行性/反例探针，没有调用尚不存在的新模块。 |
| PostgreSQL 并发隔离探针 | 专属 `pgvector/pgvector:0.8.1-pg17`、两种隔离级别均按预期通过；通过 pg_stat_activity 确认冲突方等待锁后才提交获胜事务，READ_COMMITTED 得到幂等结果，REPEATABLE_READ 得到 40001。只测 SQL 交错，没有冒充新仓库并发测试。 |
| 文档及源码完整性 | 对两文档执行 UTF-8、链接、围栏、空白与读回检查，并核对本轮快照中的 11 份源码/配置/测试未变；最终机器可读结果见本轮 qa-summary.json。 |

行动日志及脚本/原始输出：`target/rag-followup-review-20261130-1796050249352/`（`actions.json`、`FollowupContractProbe.java`、`contract-probe.log`、`PgConflictIsolationProbe.java`、`pg-isolation-probe.log`、`qa-summary.json`）。专属容器 `codex-rag-followup-1796050249352` 已停止并自动删除，未启停用户已有容器。

本轮未重跑上轮 345 项相关 Maven 测试、前端、Crapper/Dryer/Mutator，因受检实现未变；第 15 节保留其历史执行结果。未执行真实 Ollama 推理、超时 A/B、生产规模/内存基准或第 6.6 节完整新模块验收；不将旧结果累计为本轮通过项。原 `REVIEW-04` 的真实模型证据补齐仍待实际执行，`RAG-NEW-01`–`RAG-NEW-05` 维持关闭。
