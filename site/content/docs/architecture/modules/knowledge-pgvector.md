---
title: "知识发布与检索"
description: "不可变版本、发布 CAS、可信 Reader 与 PG 检索。"
weight: 60
---

用不可变知识版本、发布 CAS 与租户/主体过滤，管理 PostgreSQL 中的知识快照。

![知识发布与检索架构](/images/architecture/knowledge-pgvector.svg)
{.architecture-light}

![知识发布与检索架构](/images/architecture/knowledge-pgvector-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

离线发布和在线检索使用独立路径。资料先计算向量、暂存并验证，再显式切换活动版本；在线请求固定本次版本与可信 Reader 范围。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  subgraph OFF[离线发布]
    D[应用提供已切片资料与探针] --> V[校验输入并计算 fingerprint]
    V --> I{release 已暂存？}
    I -->|相同 fingerprint 与 profile| R[幂等返回 newlyStaged=false；跳过 embedding]
    I -->|已存在但 fingerprint/profile 不同| X[拒绝修改已暂存版本]
    I -->|尚未暂存| E[事务外批量计算资料与探针向量]
    E --> T[短写事务：预留版本并写入向量]
    T --> Q{并发预留/写入结果？}
    Q -->|预留成功| P[验证检索探针并提交暂存]
    P --> Y[返回 newlyStaged=true]
    Q -->|并发版本已存在| C{fingerprint/profile 相同？}
    C -->|是| R2[返回 newlyStaged=false]
    C -->|否| X
    R --> U[应用显式调用 publish：expectedVersion CAS]
    Y --> U
    R2 --> U
    U --> A[活动版本指针]
  end
  subgraph ON[在线检索]
    QRY[可信 Reader 与问题] --> F[读取 active release / profile]
    F -->|没有 active| N[返回空结果；不计算问题向量]
    F -->|有 active| G{profile 匹配？}
    G -->|否| Z[配置/发布不匹配错误]
    G -->|是| VQ[事务外计算问题向量]
    VQ --> H[只读事务：固定版本并按 tenant AND（公开 OR 本人）过滤检索]
    H --> O[返回可见片段与来源]
  end
~~~

### 调用时序：组件怎样交接

stage 对已暂存且 fingerprint 相同的版本幂等返回；embedding 始终在事务外计算，写库/探针与 publish CAS 使用独立短事务。在线检索无 active 版本时直接返回空结果；profile 不匹配则报错，问题向量计算在只读相似度事务之外。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 应用
  participant R as KnowledgeRepository
  participant E as EmbeddingModel
  participant D as PostgreSQL / pgvector
  A->>R: stage(release, sources)
  R->>R: 校验资料并计算 fingerprint
  R->>D: 检查同版本已暂存记录
  alt 相同 fingerprint 已存在
    D-->>R: 已暂存且一致
    R-->>A: newlyStaged=false；跳过 embedding
  else 尚未暂存
    R-->>A: 继续暂存
    R->>E: 事务外分批计算资料与探针向量
    E-->>R: 已校验向量
    R->>D: 短事务：登记版本、写向量、验证探针
    D-->>R: 提交或回滚
    R-->>A: StageResult
  end
  A->>R: publish(release, expectedVersion)（显式调用）
  R->>D: 独立短事务：CAS 切换活动指针
  D-->>R: 新活动版本或冲突
  A->>R: retrieve(reader, question)
  R->>D: 读取 active release / embedding profile
  alt 没有 active release
    D-->>R: 无活动版本
    R-->>A: 空结果（不计算问题向量）
  else active profile 匹配
    D-->>R: 固定版本与 profile
    R->>E: 事务外计算问题向量
    E-->>R: query vector
    R->>D: 只读事务：固定版本 + tenant AND（公开 OR 本人）相似度查询
    D-->>R: 可见片段
    R-->>A: 检索结果
  else active profile 不匹配
    D-->>R: 配置/发布不匹配
    R-->>A: 抛出配置错误
  end
~~~

仓库不解析文档，也不生成答案或核验引用；这些由上层接线。构造仓库不执行 DDL，迁移必须显式使用统一 Schema 模板。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **暂存并验证版本**：事务外算向量，事务内写入并探针，入口为 `stage`。
2. **切换活动版本**：使用 expectedVersion 执行 CAS，入口为 `publish`。
3. **按可信身份检索**：固定活动版本，再按 Reader 过滤，入口为 `retrieve`。

## 应用需要提供

- 可信 Reader、Release、切片、探针与权限元数据。
- PG DataSource、EmbeddingModel、维度与 embeddingProfile。

## 能力边界

资料解析和回答引用属于上层；知识发布不提供跨 Store 事务或模型超时保证。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-agent-knowledge-pgvector`。

| 依赖 | 类型 |
| --- | --- |
| `spring-ai-pgvector-store` | 外部库或业务样例 |
| `spring-jdbc` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [KnowledgeReleaseRepository](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/KnowledgeReleaseRepository.java) | 仓库公共契约 |
| [PgVectorKnowledgeSchema](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/PgVectorKnowledgeSchema.java) | 唯一 DDL 来源 |
| [PgVectorKnowledgeRepository](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/PgVectorKnowledgeRepository.java) | 向量存储实现 |

## 接入与配置

基于 PostgreSQL + pgvector 的可选版本化知识发布仓库模块（`org.dw:quick-start-boot-agent-knowledge-pgvector`），为业务样例与服务提供统一的 `KnowledgeReleaseRepository` 接口与 `PgVectorKnowledgeRepository` 实现。

### 核心能力与边界

- **四个核心操作**：`stage(release, sources)`、`publish(release, expectedVersion)`、`activeVersion(tenant)`、`retrieve(reader, question)`。
- **事务外预计算与原子回滚**：远程向量计算在数据库事务外按批预计算并校验数量与维度；stage 的版本登记、向量写入与探针验证在一个自有 `READ_COMMITTED` 事务中提交或回滚，publish 在另一个事务中切版，两阶段独立提交。`stage / publish / retrieve` 入口会拒绝已存在的外层事务、Spring 事务同步作用域或线程绑定连接。数据库阶段配置超时与锁等待限制，不承诺固定执行耗时。
- **唯一权威 DDL**：仓库构造不执行任何 SQL/DDL。生产环境请通过迁移工具显式执行 `PgVectorKnowledgeSchema.renderSql(schema, prefix, dimensions, indexType)` 渲染的唯一 DDL（仅支持 `NONE` 与 `HNSW`）；开发/测试薄门面可显式执行同一份渲染结果。
- **权限与安全约束**：检索始终绑定 `tenant_key AND version_key AND (tenantPublic OR ownSubject)`（显式 `OR` 分组 + Base64URL 过滤键）；拒绝业务覆盖 11 个系统治理保留元数据键；仅接受安全标量业务元数据。
- **指纹兼容边界**：使用确定性长度前缀 SHA-256 指纹（`knowledge-release-fp-v2`）。与旧版 JSON 序列化指纹不兼容：已有发布版本继续可读，对旧版本号重新 `stage` 将按不可变约束拒绝，新增发版请使用新版本号；升级不默认清库或重建表。
- **依赖边界**：PostgreSQL JDBC 驱动由使用方应用声明 `runtime` 依赖；本模块不向 `agent-platform-core` 或 `agent-platform-spring-ai` 引入 JDBC 依赖。

### 最小接入

应用声明本模块和运行时 PostgreSQL 驱动，依赖坐标见[快速开始](/docs/start/quickstart/#%E5%8F%AF%E9%80%89postgresql-%E7%89%88%E6%9C%AC%E5%8C%96%E7%9F%A5%E8%AF%86%E5%8F%91%E5%B8%83)。EmbeddingModel、dimensions、embeddingProfile 必须来自应用同一份实际模型配置；profile 沿用 `模型名:维度` 表示时，已有相同 profile 的发布版本可继续读取。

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

### 配置与调用边界

| Options 字段 | 默认值 / 约束 |
| --- | --- |
| schemaName / tablePrefix | `public / agent_knowledge`；均匹配 `^[a-z_][a-z0-9_]{0,39}$` |
| indexType | HNSW；只接受 NONE/HNSW |
| topK / similarityThreshold | `5 / 0.35`；topK 为正，threshold 为有限的 `[0,1]` |
| embeddingBatchSize / maxChunksPerRelease | `16 / 10000`，均为正；数量上限不构成硬内存上限 |
| hnswEfSearch / relaxedIterativeScan | `0 / false`；efSearch 只接受 `0..1000`，0 不设置，1..1000 通过事务内 SET LOCAL 应用；越界在构造 Options 时拒绝 |
| transactionTimeoutSeconds / lockTimeoutMillis | `30 / 5000`，均为正；不保证固定数据库耗时 |

`stage / publish / retrieve` 入口拒绝已有实际事务、Spring 事务同步作用域（含 SUPPORTS）及目标 DataSource 线程绑定资源；请在这些作用域外调用。`activeVersion` 是普通只读查询。锁等待/超时与 CAS 冲突明确失败，由应用决定是否重试；仓库不自动重复模型或外部操作。

### 样例与验证

- [Context RAG CLI](/docs/samples/context-rag/#%E5%AF%BC%E5%85%A5%E5%8F%91%E5%B8%83%E4%B8%8E%E9%97%AE%E7%AD%94)：固定 `sample_knowledge`、NONE、topK=4、threshold=0.35。
- [MDS 接线](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java)：保留 `mds_knowledge`、HNSW 和现有配置，`MDS_KNOWLEDGE_HNSW_EF_SEARCH` 默认 100；解析/分块继续留在样例。
- 不依赖外部模型或数据库的契约测试：`mvn -B -ntp -pl agent-platform-knowledge-pgvector -am test '-Dtest=KnowledgeReleaseRepositoryContractTest' '-Dsurefire.failIfNoSpecifiedTests=false'`。
- 真实 PG 测试用独立测试库；设置 `KNOWLEDGE_PG_TEST=true`，连接可由 `KNOWLEDGE_PG_URL / KNOWLEDGE_PG_USER / KNOWLEDGE_PG_PASSWORD` 覆盖。默认测试地址是 `127.0.0.1:55432/context_rag_test`，不要指向生产库；测试使用确定性向量替身，不能证明真实模型的召回或忠实度。


## 继续阅读

- [RAG 知识问答](/docs/scenarios/05-rag-knowledge-qa/)
- [RAG 运行与发布](/docs/concepts/rag-operations/)
- [数据库管理](/docs/reference/database/)
