# agent-platform-knowledge-pgvector

基于 PostgreSQL + pgvector 的可选版本化知识发布仓库模块（`org.dw:quick-start-boot-agent-knowledge-pgvector`），为业务样例与服务提供统一的 `KnowledgeReleaseRepository` 接口与 `PgVectorKnowledgeRepository` 实现。

## 核心能力与边界

- **四个核心操作**：`stage(release, sources)`、`publish(release, expectedVersion)`、`activeVersion(tenant)`、`retrieve(reader, question)`。
- **事务外预计算与原子回滚**：远程向量计算在数据库事务外按批预计算并校验数量与维度；stage 的版本登记、向量写入与探针验证在一个自有 `READ_COMMITTED` 事务中提交或回滚，publish 在另一个事务中切版，两阶段独立提交。`stage / publish / retrieve` 入口会拒绝已存在的外层事务、Spring 事务同步作用域或线程绑定连接。数据库阶段配置超时与锁等待限制，不承诺固定执行耗时。
- **唯一权威 DDL**：仓库构造不执行任何 SQL/DDL。生产环境请通过迁移工具显式执行 `PgVectorKnowledgeSchema.renderSql(schema, prefix, dimensions, indexType)` 渲染的唯一 DDL（仅支持 `NONE` 与 `HNSW`）；开发/测试薄门面可显式执行同一份渲染结果。
- **权限与安全约束**：检索始终绑定 `tenant_key AND version_key AND (tenantPublic OR ownSubject)`（显式 `OR` 分组 + Base64URL 过滤键）；拒绝业务覆盖 11 个系统治理保留元数据键；仅接受安全标量业务元数据。
- **指纹兼容边界**：使用确定性长度前缀 SHA-256 指纹（`knowledge-release-fp-v2`）。与旧版 JSON 序列化指纹不兼容：已有发布版本继续可读，对旧版本号重新 `stage` 将按不可变约束拒绝，新增发版请使用新版本号；升级不默认清库或重建表。
- **依赖边界**：PostgreSQL JDBC 驱动由使用方应用声明 `runtime` 依赖；本模块不向 `agent-platform-core` 或 `agent-platform-spring-ai` 引入 JDBC 依赖。

## 最小接入

应用声明本模块和运行时 PostgreSQL 驱动，依赖坐标见[快速开始](../docs/api-quickstart.md#可选postgresql-版本化知识发布)。EmbeddingModel、dimensions、embeddingProfile 必须来自应用同一份实际模型配置；profile 沿用 `模型名:维度` 表示时，已有相同 profile 的发布版本可继续读取。

先用 `PgVectorKnowledgeSchema.renderSql(schemaName, tablePrefix, dimensions, indexType)` 渲染 DDL，经迁移工具在目标 schema 执行（自定义 schema 须预先创建），再构造仓库。样例薄门面会显式执行相同模板；仓库无自动 DDL 或 Spring Boot 自动装配。以下代码在应用已提供 DataSource、EmbeddingModel、维度及 profile 且完成迁移后调用：

~~~java
import java.util.List;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository;
import quick.start.boot.agentplatform.knowledge.pgvector.PgVectorKnowledgeRepository;

var repository = new PgVectorKnowledgeRepository(dataSource, embeddingModel, dimensions,
        embeddingProfile, PgVectorKnowledgeRepository.Options.defaults());
var release = new KnowledgeReleaseRepository.Release("tenant-a", "v1");
var chunk = new KnowledgeReleaseRepository.KnowledgeChunk("设备复位前先断电。", "操作 > 复位");
var source = new KnowledgeReleaseRepository.KnowledgeSource("reset-guide", null,
        "设备复位前先断电", List.of(chunk));
repository.stage(release, List.of(source));
repository.publish(release, null);
var active = repository.activeVersion("tenant-a");
var hits = repository.retrieve(new KnowledgeReleaseRepository.Reader("tenant-a", "alice"),
        "设备复位前先断电");
~~~

示例 tenant/subject 仅表示可信身份的形状；实际服务从已认证的服务端上下文取得。source 的 subject=null 表示租户公开，Reader 的 tenant/subject 均须非空白。后续发布传入预期旧版本，例如 `publish(nextRelease, "v1")`；stage 成功不会自动发布，probe 只验证基本可召回性，不替代业务准确性评测。

## 配置与调用边界

| Options 字段 | 默认值 / 约束 |
| --- | --- |
| schemaName / tablePrefix | `public / agent_knowledge`；均匹配 `^[a-z_][a-z0-9_]{0,39}$` |
| indexType | HNSW；只接受 NONE/HNSW |
| topK / similarityThreshold | `5 / 0.35`；topK 为正，threshold 为有限的 `[0,1]` |
| embeddingBatchSize / maxChunksPerRelease | `16 / 10000`，均为正；数量上限不构成硬内存上限 |
| hnswEfSearch / relaxedIterativeScan | `0 / false`；efSearch 只接受 `0..1000`，0 不设置，1..1000 通过事务内 SET LOCAL 应用；越界在构造 Options 时拒绝 |
| transactionTimeoutSeconds / lockTimeoutMillis | `30 / 5000`，均为正；不保证固定数据库耗时 |

`stage / publish / retrieve` 入口拒绝已有实际事务、Spring 事务同步作用域（含 SUPPORTS）及目标 DataSource 线程绑定资源；请在这些作用域外调用。`activeVersion` 是普通只读查询。锁等待/超时与 CAS 冲突明确失败，由应用决定是否重试；仓库不自动重复模型或外部操作。

## 样例与验证

- [Context RAG CLI](../samples/context-rag/README.md#导入发布与问答)：固定 `sample_knowledge`、NONE、topK=4、threshold=0.35。
- [MDS 接线](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java)：保留 `mds_knowledge`、HNSW 和现有配置，`MDS_KNOWLEDGE_HNSW_EF_SEARCH` 默认 100；解析/分块继续留在样例。
- 不依赖外部模型或数据库的契约测试：`mvn -B -ntp -pl agent-platform-knowledge-pgvector -am test '-Dtest=KnowledgeReleaseRepositoryContractTest' '-Dsurefire.failIfNoSpecifiedTests=false'`。
- 真实 PG 测试用独立测试库；设置 `KNOWLEDGE_PG_TEST=true`，连接可由 `KNOWLEDGE_PG_URL / KNOWLEDGE_PG_USER / KNOWLEDGE_PG_PASSWORD` 覆盖。默认测试地址是 `127.0.0.1:55432/context_rag_test`，不要指向生产库；测试使用确定性向量替身，不能证明真实模型的召回或忠实度。
