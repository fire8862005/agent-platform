# RAG 知识发布仓库首版实施方案（2026-11-30）

> **现行方案**：首版只让 MDS 与 context-rag 共用一套安全的 PostgreSQL 知识发布实现。先跑通一个样例，再抽取、验证第二个调用方。本文取代此前分阶段草案；原第 1–7 节全文与复核证据保存在[历史快照](session/2026-11-30-rag-framework-design-history.md)，历史取消项不再构成交付要求。
>
> **状态（2026-12-01）**：共享模块及 MDS/context-rag 薄门面已实现，REVIEW-08 / P2 的 hnswEfSearch 上界遗漏已修复并通过本轮质量门禁，详见[主报告第 18 节](rag-production-gap-analysis-2026-11-30.md#18-review-08-修复与交付闭环2026-12-01codex--ub-mode)。相关 Maven verify 360 项中 358 成功、2 项外部条件跳过；真实模型与生产容量仍按证据边界单列。

## 1. 首版目标与范围

- 保留版本不可变、先暂存后发布、发布 CAS、租户/主体过滤与原子回滚；把远程向量计算移出数据库事务。
- 只建设一个可选 PG 模块、一个仓库实现、三张表；分批计算、维度/数量检查、预计算缓存适配器全部私有。
- 暂缓公共 `DimensionValidatingEmbeddingModel`、公共批写器和模型选项 helper；不为其他存储、任意 EmbeddingModel 入口或未来业务设计 SPI。
- 首版仅支持现有样例需要的 `PgIndexType.NONE` 与 `HNSW`；暂不支持 `IVFFLAT`、租约/attempt 状态机、流式超大版本入库或后台恢复调度。
- 不修改聊天选项、HTTP/SSE、前端、DOCX 解析和分块规则；这些仍归现有组件或样例负责。

## 2. 最小公共边界

模块为 `agent-platform-knowledge-pgvector`，坐标 `org.dw:quick-start-boot-agent-knowledge-pgvector`，包名 `quick.start.boot.agentplatform.knowledge.pgvector`。实现类为 `PgVectorKnowledgeRepository`；允许保留下列领域接口，首版只有这一个 PG 实现，不增加仓库工厂、注册器或多后端适配层。

~~~java
public interface KnowledgeReleaseRepository {
    StageResult stage(Release release, List<KnowledgeSource> sources);
    void publish(Release release, String expectedVersion);
    Optional<String> activeVersion(String tenant);
    List<Document> retrieve(Reader reader, String question);
}
~~~

参数和结果保持类型明确，避免用裸 Map 代替领域值；只保留两个样例实际需要的字段：

| 值对象 | 字段与约束 |
| --- | --- |
| `Release` | `tenant, version`，均非空白 |
| `Reader` | `tenant, subject`，均非空白，由服务端可信身份构造；沿用两个样例现有契约，不增加 `subject=null` 的匿名/仅公开检索入口 |
| `KnowledgeSource` | `sourceId, subject, probe, chunks`；ID/probe 非空白；source 的 `subject=null` 仍表示租户公开资料，非 null 时不得空白 |
| `KnowledgeChunk` | `content, headingPath, metadata`；正文非空白；标题路径可为 null，非 null 时不得空白；metadata 缺省为空 |
| `StageResult` | `chunkCount, newlyStaged, fingerprint` |

列表须非空、无 null 项并做不可变快照；同次 stage 的 sourceId 不重复。metadata 只接受 String、Boolean、Integer、Long、有限 Double；拒绝 null 键/值、嵌套或可变对象，并独立复制。

模块依赖 `spring-ai-pgvector-store` 与 `spring-jdbc`，所需 Spring AI 模型类型随实际依赖显式声明；不依赖平台 RAG 治理包或 `spring-ai-rag`。生产 PG 驱动由应用声明 runtime，模块为测试声明 test 依赖，不向平台 core/spring-ai 反向引入 JDBC。

`DocumentRetriever` 的一行接线留在样例，仓库不公开 `asDocumentRetriever(readerResolver)`。身份只能从服务端可信会话/执行上下文取得，不接受用户提供的 tenant、subject 或 filter 覆盖授权条件。

## 3. 必须保留的数据与安全约束

### 3.1 三表与唯一 DDL 来源

| 表 | 保留的结构 |
| --- | --- |
| `<prefix>_vectors` | `id uuid PRIMARY KEY, content text, metadata json, embedding vector(D)` |
| `<prefix>_release` | `tenant, version, fingerprint, embedding_profile` 非空，主键 `(tenant, version)` |
| `<prefix>_active` | `tenant` 主键，version 非空，外键 `(tenant, version)` 指向 release |

- schema/prefix 只接受 `^[a-z_][a-z0-9_]{0,39}$`，手写 SQL 统一引用标识符；租户、版本等数据使用绑定参数。
- 共享模块只维护一份 DDL 模板及一个纯渲染入口，覆盖表、约束和 NONE/HNSW 索引。生产通过迁移工具显式执行，不引入 SchemaManager SPI。
- 仓库构造不执行 DDL；其内部 PgVectorStore 固定 `initializeSchema(false)`、`vectorTableValidationsEnabled(false)`。样例原有初始化开关由薄门面显式执行同一份渲染 SQL 保留，不把初始化开关扩成仓库 Options 分支。
- 已有三表和 metadata 治理键保持兼容；样例迁移后不另维护一套可独立演进的 DDL。

### 3.2 元数据、指纹与权限

- 保留键：`tenant, tenant_key, version, version_key, audience, audience_key, source, headingPath, embeddingProfile, embedding_profile, chunk_index`；输入命中立即拒绝。先复制业务 metadata，再写系统字段，禁止覆盖。
- 系统字段沿用 `tenant_key, version_key, version, audience_key, source`，并增加切片索引、按需写 headingPath。过滤键沿用 UTF-8 + Base64 URL 编码且无 padding；租户公开 audience 为 `tenant`，主体 audience 为 `subject:<subject>`。
- 指纹只做一个私有确定性 SHA-256 实现：带 `knowledge-release-fp-v2` 与 embeddingProfile；sources 按 ID 排序，chunks 保留顺序，metadata 按 key 排序。显式写集合数量、字段字节长度、标题存在标志和标量类型/规范值；Double 拒绝非有限值，-0.0 规范为 0.0。不建可扩展序列化协议框架。
- 内容、切片顺序、标题、可见性、probe、profile、业务 metadata 均纳入指纹；source 列表和 metadata 插入顺序的置换应保持相同指纹。
- 检索始终绑定 `tenant_key AND version_key AND (tenantPublic OR ownSubject)`。OR 必须显式分组；任何外部 filter 都不能替换或放宽此条件。

## 4. 一条发布路径、两处向量入口

### 4.1 事务边界

`stage / publish / retrieve` 在任何 SQL/模型调用前拒绝当前线程已有的实际事务或 Spring 事务同步作用域；这也覆盖可能保留 JDBC 连接的 SUPPORTS。仓库自己开启数据库事务并显式采用 `READ_COMMITTED`，不通过挂起外层事务承诺释放其连接。`activeVersion` 保持普通只读查询。

只保证本仓库不在远程计算时持有自己的连接，不承诺释放业务自行持有的连接。事务/锁等待超时需明确配置并做失败验证；不以“通常很快”代替边界，也不内置通用重试框架。

### 4.2 私有向量预计算

只保留 `embedDocuments`、`embedText` 两个实际消费入口及共同校验函数，不包装整个公共 EmbeddingModel 接口：

- 文档按 embeddingBatchSize 分批调用原 delegate 的 `embed(documents, options, batchingStrategy)`，保留自定义 `getEmbeddingContent` 和批量行为；文本调用原 delegate 的 `embed(text)`。
- 检查返回数量与输入一致、无缺失向量、每条长度等于配置 D；helper 自己发现不完整/维度不符时明确失败，delegate 异常原样透传。校验发生在写库前，不对未消费的模型方法承诺通用透明代理。
- 本次调用私有缓存适配器按随机 UUID 查切片向量、按文本查 query/probe 向量；缺键即失败，绝不回退远程模型。`dimensions()` 返回已知 D，PgVectorStore builder 也显式设置 D，避免隐式 `embed("Test String")` 及观测维度回退。
- 不共享调用间可变缓存，不新增公共批写器或缓存 SPI。

### 4.3 stage

1. 检查入口、校验输入和切片数上限、计算指纹。短查询 release 后释放连接：profile 不符或指纹不同立即拒绝；均相同直接幂等返回，0 次模型调用。
2. 事务外为切片构造 UUID Document，分批算向量；对去重的 probe 文本算向量。任一批失败，尚未写库。
3. 进入仓库自有 READ_COMMITTED 事务，`INSERT release ... ON CONFLICT DO NOTHING`。
4. 插入数为 0 时读取获胜指纹/profile，相同则幂等返回，不同则拒绝；插入数为 1 时，用本次缓存 PgVectorStore 写全部切片并沿用现有 probe 判定。HNSW 设置仅在需要时用 SET LOCAL；探针仍只取预计算向量。
5. 写入或探针失败，release 和 vectors 一起回滚。并发重复计算可以接受；不做整版清理或崩溃接管。崩溃重试依靠原子事务和指纹幂等，等待/超时明确报错。

### 4.4 publish 与 retrieve

- `publish`：事务内确认 release 存在且 profile 一致；expectedVersion=null 时仅首次插入 active，否则按期望旧版本 CAS 更新。影响 0 行且当前已为目标版本视为幂等，其余抛 ConcurrentModificationException；保留 not staged、profile mismatch 等既有业务错误语义。
- `retrieve`：短查询 active 联结 release，缺失返回空、profile 不符拒绝；释放连接后算 question 向量，再用本次缓存 store 在短事务内按固定权限过滤搜索。读取到的版本在整个调用中保持固定。
- 不因本次抽取增加 LLM、改写器、重排器、混合检索或新的发布状态。

## 5. 配置与兼容范围

- 只保留实际需要的配置：schema/prefix、embeddingProfile/D、topK/threshold、embeddingBatchSize、maxChunksPerRelease，以及现有 HNSW 调优值。构造参数或单个 Options record 即可，不增加多级 builder/配置继承体系。
- 样例的 embeddingProfile 与 D 必须和实际 EmbeddingModel 来自同一份配置，不再手填另一组模型声明；沿用现有 profile 表示以保持旧版本检索兼容。
- D、topK、batch、maxChunks 为正；threshold 有限且在 [0,1]；HNSW 参数沿用现有合法范围。batch 默认 16 是现有环境经验值，maxChunks 默认 10,000 只限制数量，二者都不是模型超时或峰值内存保证。
- 只接受 NONE/HNSW，其他索引值立即拒绝；不先铺设额外索引、距离度量、存储后端的配置矩阵。
- MDS 继续使用 `mds_knowledge` 前缀及现有配置、错误文案、引用投影和 HTTP/SSE 行为；DOCX 解析/分块留在样例和已有组件。
- context-rag 继续使用 `sample_knowledge`、NONE、topK=4、threshold=0.35；保留全部 CLI 模式、配置、异常文案及 `Citation(chunkId, sourceId, version)`。
- 新指纹与旧序列化指纹不兼容：已有发布版本保持可读；旧版本号重新 stage 应按不可变约束拒绝，新增发版使用新版本号。生产迁移不默认清库或重建表，README 明确此边界。
- 不承诺毫秒级事务、固定锁等待或硬堆上限。外部模型超时 A/B 和生产容量评估按实际部署需求执行，不把未测结果写成组件保证。

## 6. 分三次交付

| 顺序 | 本次只做什么 | 进入下一步的条件 |
| --- | --- | --- |
| A：MDS 内跑通 | 在现有 PgMdsKnowledgeStore 内落实私有预计算、缓存适配器和事务边界；向量检查覆盖两个消费入口，不再套用旧的不透明包装器。暂不创建公共维度组件或迁移其他样例 | 当前 MDS 行为回归及真实 PG 原子性/权限/批次/事务入口测试通过，确认失败不会发布或留下半成品 |
| B：抽取共享实现 | 把 A 已验证的领域数据与 PG 逻辑移入可选模块，保持四个仓库操作；MDS 改为解析/分块加仓库调用的薄门面，同时形成单一 DDL 来源 | 新模块测试及 MDS 原入口回归通过；没有顺手修改 ChatClient、SSE 或前端 |
| C：验证第二个调用方 | 将 PgKnowledgeLibrary 接到共享实现；只增加已经被第二个样例证明需要的参数，不提前加入其他后端/插件机制 | context-rag CLI、引用、PG 测试与 MDS 回归同时通过，确认表/配置/错误语义兼容 |

每步完成一组可独立验证的本地变更，再进入下一步。测试应在对应实现前暴露目标问题；不为未实现的未来组件写占位测试，不把“已列清单”视作通过。

## 7. 首版必需验收

| 范围 | 行为断言 |
| --- | --- |
| 向量入口 | 自定义内容提取保留；文档/文本维度或批量数量错误在写库前失败；delegate 异常保留；缓存缺键不触发远程调用 |
| 分批与上限 | 整批/尾批正确，单次不超过配置；超出 maxChunks 时 0 次模型调用；幂等重入 0 次模型调用 |
| 事务边界 | 普通调用的模型钩子无实际事务、无同步作用域、无目标 DataSource 线程绑定连接；外层事务及 SUPPORTS 在 SQL/模型调用前被拒绝；数据库阶段断言 READ_COMMITTED |
| 原子性 | 预计算失败不写库，写入/probe 失败同时回滚 release/vectors；旧 active 不受影响，失败后可重试 |
| 版本与并发 | 指纹的规范化/敏感字段覆盖；同版本同指纹并发仅写一份，异指纹只能一方成功；首次发布、陈旧 CAS、重复发布、profile mismatch 正确 |
| 权限 | 跨租户/跨主体隔离、公开资料可见性、OR 分组、注入字符、保留键拒绝；样例不得信任用户提供的身份/filter |
| Schema/索引 | 仓库构造无 SQL；同一渲染 DDL 可建表；非法标识符/不支持索引拒绝；hnswEfSearch 限制为 0..1000，0 表示不设置；NONE 与现有 HNSW + SET LOCAL 路径可用 |
| 迁移 | 两个样例的既有公开行为、引用、CLI 和持久表兼容；旧指纹重入明确拒绝，旧发布版本仍可读 |

只验收两个消费入口，无需再满足公共维度包装器全部 8 个方法的代理矩阵。真实 PG 用例须断言最终行数、权限结果、错误和回滚，不只打印步骤；失败返回非零并保留脱敏日志。

## 8. 当前状态与证据边界（2026-12-01）

11 月 30 日的设计收敛完成后，共享模块、唯一 DDL 及两个样例薄门面已落地。12 月 1 日完成 REVIEW-08 修复：Options 在构造时限制 hnswEfSearch 为 0..1000，0 继续表示不设置；0/1/1000 接受、-1/1001 拒绝，非法值不再进入 SQL 或模型调用。范围决策集中在 record 内一个私有方法，不新增公共 API、配置层或通用校验组件。

最终相关 Maven verify：360 项中 358 成功、0 失败/错误、2 项外部 DOCX/MySQL 条件跳过，相关真实 PG 测试均启用；前端 6/6 通过。Crapper 已计分方法最高 7.1，补查真实 JaCoCo 后含 record 紧凑构造器的最高 CRAP 为 9，边界条件 4/4 分支覆盖。Dryer 在本次受检生产类内无 ≥0.8 的重复候选；本次选定边界行的 4 个原生 Mutator 变异全部编译成功、均被行为测试检出，0 存活。模块 README 的原文示例已编译并在隔离真实 PG 上执行四操作。具体命令、工具限制与证据见[主报告第 18 节](rag-production-gap-analysis-2026-11-30.md#18-review-08-修复与交付闭环2026-12-01codex--ub-mode)。

第 6 节保留原计划的交付顺序；本轮不追认 Gemini 在 A/B/C 各步的历史先后证据。原设计及历史审核见[历史快照](session/2026-11-30-rag-framework-design-history.md)，修复前的 355 项回归、20 项独立探针及 16 个变异见主报告第 17 节，不计成本轮重跑。架构、API 快速开始、RAG 场景与模块 README 已同步真实入口和约束。

历史模型故障的唯一根因、真实模型超时 A/B、生产耗时/内存基准仍未在本轮补齐；不恢复已取消的公共 helper/包装器证明工作，也不把缺失证据写成已验证结论。
