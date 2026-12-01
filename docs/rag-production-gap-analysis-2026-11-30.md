# 企业级 RAG 生产落地对照与缺口分析（2026-11-30）

## 1. 背景、基线与参考来源评估

- **审核状态**：2026-12-01 已完成 REVIEW-08 / P2 的局部修复及质量门禁，详见第 18 节。四操作、三表、私有预计算与自有事务的首版结构保持；最终相关 Maven verify 360 项中 358 成功、0 失败/错误、2 项外部条件跳过，前端 6/6 通过；边界行 4 个可编译原生变异全部检出，含 record 构造器的最高 CRAP 为 9。第 17 节保留修复前复核证据，不再表示当前待办。首版范围以[现行实施方案](rag-framework-abstraction-design-2026-11-30.md)为准；真实模型与生产容量证据仍缺，不扩大本轮验收结论；`RAG-NEW-01`–`RAG-NEW-05` 维持关闭。

- **仓库基线**：`D:\code\ai\agent-platform`，分支 `codex/upgrade-spring-boot-4-spring-ai-2`，HEAD `39f02d39c9181d333b7bd0c98d521b6e833e791e` 及其之上的当前工作区代码（包含 `agent-platform-spring-ai` 下新增的 `rag` 治理包、`agent-platform-conversation` 与 [PersistentSupportConversation.java](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java) 等未提交改动）。
- **延续上下文**：本分析建立在 [workspace-review-2026-11-29.md](workspace-review-2026-11-29.md) 与 [2026-11-29-rag-conversation-adoption.md](session/2026-11-29-rag-conversation-adoption.md) 之后，遵循最小接入与按需增强分层，不重复把已修复的历史缺陷计为当前问题。
- **外部参考材料**：微信公众号文章《企业知识库 RAG 落地笔记：检索、重排、溯源，和上线后踩过的坑》（作者“小林聊编程”，`https://mp.weixin.qq.com/s/4kryWBdk97UESecLf0LF0Q`）。
- **参考材料的使用边界**：
  - 该文含作者的实践叙述和教学示例，面向后端/Java 团队讨论企业 RAG。不能仅凭通用业务示例或混合语言代码判断经历真伪，也不应将其直接定性为“并非真实事故实录”。
  - 文中正文称内部环境为 `PG 16 + pgvector 0.8`，后文 SQL 注释却写 `hnsw.iterative_scan` 需要 `PG 17+`。据 [pgvector v0.8.0 官方说明](https://github.com/pgvector/pgvector/blob/v0.8.0/README.md#iterative-index-scans)，迭代索引扫描从 0.8.0 引入，该版本支持 Postgres 13+，并非要求 PG 17。
  - **HNSW + WHERE 过滤召回不足、`halfvec` 表达式索引、RRF 融合、权限/删除一致性、黄金集门禁、成本/延迟拆解** 可作为外部对照项。文中的超时、TopK、样本比例和规模经验值应在目标业务验证，不视为本项目的既定配置或已证明收益。

---

## 2. 全景对照：生产 RAG 关注点 vs 当前仓库实现

| 阶段 / 关注点 | 参考文章建议 | 当前仓库状态 | 源码 / 文档位置 |
| --- | --- | --- | --- |
| **文档解析** | 还原标题层级、表格转 Markdown/键值对、剔除页眉页脚与水印 | **核心框架未捆绑解析器**：框架接收结构化 `Block`；MDS 业务样例已新增 `DocxBlockParser`，已支持大纲级别及样式继承；目录误判和跳级路径问题已修复并独立复验，覆盖边界见第 13 节 | [StructuredChunker.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/StructuredChunker.java)、[05-rag-knowledge-qa.md](scenarios/05-rag-knowledge-qa.md#L254) |
| **结构分块与父子块** | 拼接 `heading_path`、表格重复表头、保护代码块、10%–15% 滑窗重叠、父子分块 | **入库切分已内置**；但缺少**检索命中子块后按 `parentId` 回表替换父块**的在线步骤 | [StructuredChunker.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/StructuredChunker.java#L58-L114) |
| **查询改写与同义词** | 多轮指代消解（小模型 + 800ms 超时降级）、Multi-Query、自适应 HyDE、零延迟业务同义词词典 | **已有同义词组件与改写治理包装器**：`ResilientQueryTransformer` 默认超时 800ms；实际 LLM 改写器、模型、历史传递与装配仍由接入方提供，当前最小客服样例未接入该改写链路 | [SynonymQueryTransformer.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/SynonymQueryTransformer.java)、[ResilientQueryTransformer.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/ResilientQueryTransformer.java#L23-L82) |
| **混合检索与融合** | BM25 + 向量并发召回、单路失败隔离、RRF 无量纲融合、支持按父块去重与多命中加权 | **治理组件已有**：虚拟线程并发扇出、单路超时取消降级、加权 RRF 与自定义 `dedupKey`；在线 PG 路径仍为单路，MDS 合成测试夹具已演示双路融合，不等于生产 PG 全文 + 向量接线 | [HybridDocumentRetriever.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/HybridDocumentRetriever.java#L60-L138)、[RrfDocumentJoiner.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RrfDocumentJoiner.java#L65-L112) |
| **向量库与权限前置** | 千万级内选 pgvector（同库事务）、前置租户/ACL/有效期/软删过滤、HNSW + `halfvec` + `iterative_scan` | **样例已演示版本发布**：`context-rag` 采用无近似索引的精确扫描、单路向量和整版快照；MDS 新增 HNSW 配置与事务内参数设置，实际模型与 profile 的配置来源已统一并增加维度检查；相关真实 PG 回归已通过，见第 15 节；通用仓库新模块仍待实现与验收，见第 16 节 | [PgKnowledgeLibrary.java](../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java#L55-L193) |
| **精排、阈值与截断** | Cross-Encoder 精排、300ms 超时降级、低分门槛过滤、出口 TopN 截断、可选上下文压缩 | **框架已内置治理包装器**：超时降级、输入深拷贝防迟写污染、`minScore`（默认降级时不误杀）、`maxDocuments` 出口截断；具体重排模型由业务接入 | [ResilientDocumentPostProcessor.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/ResilientDocumentPostProcessor.java#L34-L137) |
| **引用溯源与拒答** | 注入 `[1]..[N]`、校验非法编号、校验无出处句占比（>30% 拦截）、低分直出拒答 + 缺口反馈 | **已有编号与来源治理组件**：编号注入、证据绑定、越界/大数编号核验、显式公开字段投影；默认空上下文只添加拒答提示，客服样例空召回时抛错，MDS 已用末端检查实现专属类型的零模型调用拒答 | [CitedQueryAugmenter.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitedQueryAugmenter.java#L28-L107)、[CitationVerifier.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java#L40-L127) |
| **离线评测与线上追踪** | 300–500 条黄金集（含 10%–15% 无答案样本）、5 项指标 CI 门禁、差评全链路快照 | **阶段诊断及真实质量基线仍缺**：有受限日志、最终证据及 MDS 合成 DOCX/确定性检索夹具；尚无真实 PG/Embedding 路径的领域黄金集验证，合成夹具的指标口径已修正，当前验证范围见第 13 节 | [RagDiagnostics.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RagDiagnostics.java#L15-L87) |
| **增量同步与语义缓存** | Outbox 幂等更新、软删 + 定期重建索引、租户/ACL 感知且变更联动失效的语义缓存 | **未落地**：文档中已标明为当前能力边界，由业务按需构建 | [05-rag-knowledge-qa.md](scenarios/05-rag-knowledge-qa.md#L251-L255) |

---

## 3. 当前实现应保留的工程约束

以下是当前实现及已有测试体现的工程约束，不据此宣称整体生产能力优于参考文章。能力成熟度应分别标记为“已有组件”“样例已接线”和“真实环境已验证”；下列组件与接线证据不能替代生产质量或负载验证：

1. **原生兼容 Spring AI SPI，不另造平行框架**
   所有在线治理组件均实现 `QueryTransformer`、`DocumentRetriever`、`DocumentJoiner`、`DocumentPostProcessor`、`QueryAugmenter`，可直接装配进 `RetrievalAugmentationAdvisor`，同时保留单路最小接入路径（见 [PersistentSupportConversation.java](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java#L40-L57)）。
2. **超时降级时的并发隔离与量纲保护**
   - [ResilientDocumentPostProcessor.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/ResilientDocumentPostProcessor.java#L95-L128) 向 `delegate` 传递 `Document` 与标准可变容器的深拷贝，避免超时后仍在后台运行的重排器污染降级结果。
   - 默认 `applyMinScoreOnFallback = false`，避免重排超时退回 RRF 分数时被重排分数阈值误杀。
   - [RagDiagnostics.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RagDiagnostics.java#L27-L46) 与 [HybridDocumentRetriever.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/HybridDocumentRetriever.java#L80-L138) 将提交失败、超时与执行异常统一纳入降级路径，并在中止时取消已提交任务。
3. **pgvector 样例中的前置安全细节**
   - [PgKnowledgeLibrary.java](../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java#L178-L193) 显式使用 `filter.group(filter.or(...))`，规避 Spring AI pgvector 过滤器不自动补括号导致的 `OR` 优先级越权风险。
   - 对 `tenant/version/audience` 采用 Base64URL 编码规避 JSONPath 注入，并绑定 `embeddingProfile`（`model:dimensions`）在发布与检索两端强校验。
   - 使用同事务 `stage` + 检索探针验证 + 乐观锁 `publish` 原子切换租户生效版本。
4. **确定性编号校验与最小公开面**
   - [CitationVerifier.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java#L48-L67) 使用 `BigInteger` 识别任意位数编号防止整型溢出绕过；`project(Answer, mapper)` 仅投影成功检索且被回答实际引用的来源，并由应用显式选择公开字段。
   - [RagDiagnostics.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RagDiagnostics.java#L15-L87) 严禁在降级与诊断日志中输出用户问题或文档正文。

---

## 4. 深挖发现的 5 项缺口与边界分析

下列 5 项按“对真实企业知识库落地的影响”和“与当前框架定位的贴合度”整理，每项区分**源码事实**、**实际断层/边界**、**可选方向/审核建议**与**审核结论**。

### GAP-01：父子切分已有；在线父块回表属于条件性增强

- **源码事实**：
  - [StructuredChunker.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/StructuredChunker.java#L78-L114) 的 `splitParentChild(...)` 已生成带 `parentId` 的子块和完整父块列表。
  - [RrfDocumentJoiner.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RrfDocumentJoiner.java#L87-L109) 支持自定义 `dedupKey`，可以按父块聚合多个子块的融合贡献；代表文档仍为首个命中的子块，不会自动加载父块正文。
- **实际边界**：
  - 当前框架与样例没有内置按 `parentId` 批量加载父块的在线步骤。对于确需“小块检索、大块生成”的业务，这是一项待接入能力；仅存在切分 API，不足以证明当前业务受阻，也不构成必须优先修复的平台缺陷。
- **审核建议**：
  - 先在业务或样例中验证父块回表相对于现有检索的质量、延迟和 Token 收益，有证据及复用需求后再考虑轻量 `DocumentPostProcessor`，不先抽象父块存储层。
  - 加载接口必须由业务绑定可信租户、主体和本次知识版本；加载端强制校验父块可见性，不接受无授权约束的裸 `parentId` 查询。签名带 `Query` 只允许传递身份，不能保证加载实现使用了身份；方法签名不能替代授权执行与隔离测试。
  - 若接入，应明确子块重排、父块扩展、去重、来源归属与最终 Token 预算的顺序。可先验证“子块重排 → 授权加载父块 → 父块去重 → 最终预算检查”，不预设所有重排模型的截断预算均为 512 token。
- **结论**：条件性增强，暂不列为无前提的 P1 框架开发任务。

### GAP-02：`PgKnowledgeLibrary` 与生产级 pgvector 落地之间存在三处工程跨度

- **源码事实**：
  - [PgKnowledgeLibrary.java](../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java#L61-L66) 初始化 `PgVectorStore` 时配置为 `.indexType(PgVectorStore.PgIndexType.NONE)`（无近似向量索引，小数据量精确扫描）。
  - [PgKnowledgeLibrary.java](../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java#L178-L193) 仅执行单路 `VectorStoreDocumentRetriever`。
  - [PgKnowledgeLibrary.java](../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java#L80-L91) 的 `stage(...)` 为租户整版快照全量写入模式。
- **实际断层**：
  1. **索引与过滤交互**：切换近似索引后，需验证 HNSW 与租户/版本/可见性过滤组合的有效召回及尾延迟；可能需要事务内设置 `hnsw.ef_search` / `hnsw.iterative_scan` 或采用分区。不存在仅由 chunk 数量决定的统一切换阈值。若选 `halfvec` 表达式索引，查询表达式也须匹配，不能只改建索引语句就假定当前检索 SQL 会使用该索引（参见 [官方示例](https://github.com/pgvector/pgvector/blob/v0.8.0/README.md#half-precision-indexing)）。
  2. **样例未跑通双路混合检索**：`HybridDocumentRetriever` 已有单测，但 `samples/context-rag` 尚未展示 `pgvector + PostgreSQL 全文检索（或 BM25）` 接进 `HybridDocumentRetriever` 的真实双路端到端示例。
  3. **全量快照 vs 单文档增量更新**：整版快照简化发布与回滚；是否改为单文档增量，应由写入频率、向量化成本、发布时延和一致性要求决定。若实施增量，文档身份与幂等键必须包含租户等必要作用域，并设计软删除、权限撤销和检索可见性的同步机制，不能仅靠 `(doc_id, content_hash)` 解决全部一致性问题。
- **可选方向**：
  - 保持“发布/存储层不强行抽象进核心框架”的边界；以实际语料、过滤选择性、发布频率与延迟目标评估精确扫描、HNSW、混合检索和增量发布，不设未经测量的统一规模阈值。
- **审核结论**：继续保留在 `samples/context-rag`，暂无证据支持抽取平台级通用知识库存储或发布模块。HNSW 与混合检索参考实现按实际目标业务需要补充。

### GAP-03：空证据拒答契约尚需明确；引用核验本身不是语义事实核查

- **源码事实**：
  - [CitationVerifier.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java#L59-L80) 的 `project()` 对无引用回答正常返回；`isGrounded()` 定义为“至少一条合法引用且没有非法编号”。来源存在重复编号等结构错误另有异常处理，不能混同于无引用情况。
  - [CitedQueryAugmenter.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitedQueryAugmenter.java#L55-L69) 对空列表默认添加拒答提示，不会自行跳过模型调用。
  - [PersistentSupportConversation.java](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java#L40-L52) 当前在 retriever 空召回时直接抛错，模型调用数为 0，且没有接入重排过滤；其 [`reply()`](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java#L71-L77) 才会把 `!isGrounded()` 转成异常。这不是当前样例已发生的“重排后拒答冲突”。
  - [EvidencePolicy.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/EvidencePolicy.java#L8-L22) 已有 `NO_SOURCE` 状态，默认不因无来源拦截回答；它表示证据可用性，不证明某段回答属于安全拒答。
  - [05-rag-knowledge-qa.md](scenarios/05-rag-knowledge-qa.md#L247) 已记录：SSE 最终核验不能撤回已发送的 `delta`。
- **独立行为验证**：
  - 将低分文档、`ResilientDocumentPostProcessor(minScore)`、`CitedQueryAugmenter` 装入原生 `RetrievalAugmentationAdvisor` 后，全部文档被过滤的默认路径仍调用模型 1 次。随后 `CitationVerifier.project()` 正常返回，`isGrounded() == false`、`isValid() == true`。
  - 在过滤器之后串接独立的空证据检查，可在调用模型前抛错，模型调用数为 0。由此反证“请求越过 retriever 后无法提前短路”。完整探针见第 6 节。
- **实际边界与最小方向**：
  1. **编号合法不等于事实正确**：回答只有第一句标注 `[1]`、其余内容无依据时，当前编号校验仍可能通过。这是组件职责边界，不应靠放宽或强化简单编号正则来承诺语义正确。句子覆盖率可作为评测或可配置诊断信号，不宜未经验证强制拦截。
  2. **先明确应用拒答契约**：如果业务要求空证据不调模型，在最终文档处理之后增加独立检查，由应用将明确的“无可用依据”结果映射为确定性拒答；该检查须位于降级包装器之外，不能放进可能被当作重排失败而回退的 delegate。应与检索故障、超时、权限失败及非法引用等情况区分；示例中的通用异常仅验证控制流，不作为业务错误分类设计。
  3. **保持现有 API 语义**：暂不修改 `Answer`、新增证据类型或把无引用回答改为 grounded。仅凭 `NO_SOURCE` 或模型输出了拒答话术，也不能确认它是合法拒答。
  4. **流式边界保持显式**：最终校验不能保证用户未看到未经核验的正文。要求先审后展示时由应用缓冲完整回答，这是已知交付策略选择。
- **审核结论**：空证据处理是已验证的组合边界，需要明确应用契约；不能归因为 `project()` 自动抛错或 Spring AI 无法短路，也不应据此立即扩充核心领域模型。

### GAP-04：缺少阶段诊断与真实检索质量基线；阶段快照不等同于完整复现

- **源码事实**：
  - [RagDiagnostics.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RagDiagnostics.java) 以及各治理组件日志主要记录执行 ID、分支/组件标签、计数、耗时和降级原因，没有分阶段的候选 ID/分数快照。
  - RAG 最终来源记录不包含各路完整候选、查询变体和重排前后变化；`Answer.evidence()` 也可能包含工具证据，不能笼统写成“只保存 RetrievalSource”。
  - [AgentExecutionEvent.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/AgentExecutionEvent.java#L6-L40) 是 sealed 事件类型，目前没有 RAG 阶段事件；[EvidenceRecord.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/EvidenceRecord.java#L5-L24) 是回答来源契约，并非任意调试事件容器。现有 [execution-hooks.md](execution-hooks.md) 可提供执行关联与旁路观测约定，但尚不代表 RAG 阶段已接入。
  - MDS 已新增 `MdsKnowledgeBaselineTest`，包含 12 个可回答案例、4 个无答案案例与租户/主体隔离检查，数据为合成 DOCX，检索为测试内的确定性向量及词项重合双路实现。它不连接生产 PG/Embedding，不能表述为真实领域黄金集已经验收；指标定义问题已按第 10 节修正，最新复验见第 13 节。
- **实际边界**：
  - 仅凭现有日志及最终证据，难以分辨改写偏移、单路漏召回、融合淘汰或重排阈值误杀。
  - 即使增加候选 ID、分数和耗时，也只支持阶段定位。若语料正文、查询变体或配置发生变化，仍不能复现当次执行；不得将该最小观测方案称为“可复现 Trace”。
- **审核建议**：
  1. **先建立小规模质量基线**：在目标业务或样例测试目录提供可执行的数据集与指标入口，覆盖可回答、无答案及必要的权限隔离样本；无需先创建通用测试支持模块，也不把文章的 300–500 条或 10%–15% 配比当成准入硬指标。
  2. **分开检索与回答指标**：`Hit@K`、`Recall@K`、`MRR` 可针对检索结果与相关 ID 确定性计算；引用合法率需要回答文本，拒答表现需要明确契约或标注，不能从检索排名单独推断。确定性模型接线测试不等于真实模型忠实度评测。
  3. **按排障需要增加小型可选观测回调**：复用执行 ID、旁路失败不影响主执行等约定，先在 Spring AI 集成/业务层验证，必要时再讨论核心事件扩展。不把中间候选写入最终 `EvidenceRecord`，也不另建通用 Trace 框架。
  4. **若要求复现，补齐版本与安全引用**：需关联知识快照、分块/Embedding/改写/融合/重排配置版本及顺序、模型与提示词版本，以及原始和改写查询的受控关联方式。生产日志继续不输出查询或正文；候选 ID 本身也可能敏感，需白名单、净化或不可逆标识。受控原文存储与访问授权属于业务责任，不能因“无正文”就宣称已脱敏。
- **审核结论**：质量基线应先于未经验证的检索增强；阶段观测按实际排障需要增加，现有钩子的复用需要真实接线与边界设计。

### GAP-05：文档解析器与语义缓存继续留在业务层，缓存须补足安全前提

- **源码事实**：
  - [05-rag-knowledge-qa.md](scenarios/05-rag-knowledge-qa.md#L254-L255) 已明确不捆绑 PDF/Word/Excel/OCR 依赖，也不内置语义缓存。
- **审核结论**：
  - **文档解析器**：维持由业务入库管线将具体文档转换为 `StructuredChunker.Block` 的边界，不先引入通用解析器及沉重依赖。
  - **语义缓存**：待真实重复请求、生成成本和质量数据证明收益后再引入，不使用未经本项目测量的重复问法比例推导收益。
  - **P1 设计建议修正（非当前漏洞）**：`(tenant, audience, activeVersion)` 只能作为部分缓存作用域，不能作为完整答案缓存键或权限安全保证。同一版本下撤权、删除或会话上下文变化，不会必然改变这三个值；当前仓库尚未实现该缓存，本项不表示已有泄漏漏洞。
  - 若未来接入，至少明确规范化问题及必要会话上下文标识、可信租户和授权范围/权限版本、知识快照、模型与提示词等生成配置版本；针对权限撤销、删除和发版定义失效或复核机制，并在命中时执行必要授权检查。版本号进入 key 只会使新版本查询避开旧项，不等于旧项物理删除或当前权限下仍然安全。

---

## 5. Codex 审核结论与调整后的优先级

**总体结论：主体事实基本准确，作为讨论稿部分通过；应先修正文档定性和建立质量判据，不按原先“父块回表 P1、评测 P2”的顺序直接开发。**

### 5.1 原文需要修正的五点

| 审核项 | 级别与判定 | 本文修订后的结论 |
| --- | --- | --- |
| 缓存键与失效保证 | P1 设计建议风险，非当前实现漏洞 | 三元组仅是部分作用域，补足问题/会话、授权、知识与生成配置，以及撤权/删除失效规则；暂不实现缓存 |
| GAP-03 的“无法短路 / 核验器抛错” | P2，部分成立但原归因不准确 | 默认空上下文仍调模型已复现；`project()` 无引用正常返回，抛错由样例策略决定；最终处理后可以检查并短路 |
| 阶段快照称为“可复现 Trace” | P2，能力表述过度 | 最小回调只支持诊断；复现还需受控查询关联与不可变语料/配置版本，现有事件无 RAG 阶段接线 |
| 治理包装器等同完整改写能力 | P2，成熟度混淆 | 区分已有组件、样例已接线及真实环境已验证；LLM 改写实现与接线仍需业务提供 |
| 父块回表早于质量基线 | P2，优先级依据不足 | 先明确拒答契约并建立检索基线，再按测量结果选择父块、混合检索和索引增强 |

文章真实性不作无证据判断；“已优于文章”的表述已改成“现有实现应保留的约束”。文章经验参数不自动成为本项目门槛。

### 5.2 建议实施顺序

1. **先明确目标与拒答契约**：区分空证据、故障、超时、权限失败和非法引用；业务若要求不调模型，先用最终文档处理后的检查完成最小路径，不先改核心领域模型。
2. **先建立小规模领域基线**：在业务或样例测试目录落实可执行检索指标、无答案样本与必要的授权隔离案例。样本量及通过阈值按风险和业务确定。
3. **按排障需要补阶段诊断**：使用可选回调与受限字段，不把候选快照当作最终证据或完整复现承诺。
4. **按质量/延迟/成本数据增强**：父块回表、双路召回、HNSW、`halfvec` 和单文档增量分别说明触发依据及验收指标，不把它们打包为必选能力。
5. **明确暂缓**：平台级通用知识库存储与发布抽象、核心格式解析器、语义缓存，以及没有目标任务与基线支撑的 HyDE 和上下文压缩。

### 5.3 对原五个决策问题的答复

| 原问题 | Codex 建议 |
| --- | --- |
| GAP-03 最小处理方式 | 先明确应用契约；需要时在最终文档处理后独立检查空证据，由应用映射确定性拒答。保持引用校验含义，不能仅凭 `NO_SOURCE` 判安全 |
| GAP-01 是否下沉 | 先在样例/业务验证。加载端强制绑定可信身份、版本和父块权限；`Query` 参数不是授权保证 |
| GAP-04 如何复用钩子 | 复用执行关联与旁路约定，必要时增加小型集成层回调；现有 sealed 核心事件不直接支持任意 RAG 事件，最终证据不承载中间候选 |
| GAP-02 是否抽通用模块 | 保持 `samples/context-rag` 定位，按实测需求补说明或参考实现，不提前绑定平台存储抽象 |
| 无线上语料/流量时做什么 | 可以先做小规模真实语料基线、契约和安全行为验证；暂缓无判据的功能扩张与通用抽象 |

---

## 6. 审核实际验证记录与复现入口

以下记录来自 2026-11-30 同日上一轮审核的实际执行，不是待办清单，也不表示生产验收已完成。本次更新仅修订本文。基线为第 1 节所列分支、HEAD 与当时工作区，JDK 25、Spring AI 2.0.2；Maven 返回 `BUILD SUCCESS`。

### 6.1 定向测试：45 项通过

| 测试范围 | 数量 | 失败 / 错误 / 跳过 |
| --- | ---: | --- |
| `CitationVerifierTest` | 8 | 0 / 0 / 0 |
| `CitedQueryAugmenterTest` | 4 | 0 / 0 / 0 |
| `ResilientDocumentPostProcessorTest` | 7 | 0 / 0 / 0 |
| `ResilientQueryTransformerTest` | 5 | 0 / 0 / 0 |
| `RrfDocumentJoinerTest` | 3 | 0 / 0 / 0 |
| `HybridDocumentRetrieverTest` | 5 | 0 / 0 / 0 |
| `StructuredChunkerTest` | 6 | 0 / 0 / 0 |
| `PersistentSupportConversationTest` | 7 | 0 / 0 / 0 |
| **合计** | **45** | **0 / 0 / 0** |

复现命令：

~~~powershell
Set-Location 'D:\code\ai\agent-platform'
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl samples/customer-support-agent -am test '-Dtest=CitationVerifierTest,CitedQueryAugmenterTest,ResilientDocumentPostProcessorTest,ResilientQueryTransformerTest,RrfDocumentJoinerTest,HybridDocumentRetrieverTest,StructuredChunkerTest,PersistentSupportConversationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
~~~

### 6.2 原生 Advisor 组合探针

先完成 6.1 的编译与测试，再在同一 PowerShell 会话执行。探针从 Surefire 报告取得运行 classpath，使用内存确定性模型，分别检验默认行为及最终处理后独立检查；不修改产品源码，也不调用外部模型或数据库。

~~~powershell
$suite = [xml](Get-Content -LiteralPath 'agent-platform-spring-ai\target\surefire-reports\TEST-quick.start.boot.agentplatform.springai.rag.CitationVerifierTest.xml' -Raw -Encoding utf8)
$reviewClasspath = ($suite.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
$probe = @'
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.ai.document.*;
import org.springframework.ai.rag.*;
import org.springframework.ai.rag.advisor.*;
import org.springframework.ai.rag.postretrieval.document.*;
import org.springframework.ai.chat.client.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.messages.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.rag.*;
var calls = new AtomicInteger();
ChatModel model = prompt -> { calls.incrementAndGet(); return new ChatResponse(List.of(new Generation(new AssistantMessage("No matching knowledge.")))); };
var low = Document.builder().id("low").text("irrelevant document").score(0.1).build();
var filter = ResilientDocumentPostProcessor.builder().minScore(0.9).build();
var rag = RetrievalAugmentationAdvisor.builder().documentRetriever(q -> List.of(low)).documentPostProcessors(filter).queryAugmenter(CitedQueryAugmenter.builder().build()).taskExecutor(Runnable::run).scheduler(reactor.core.scheduler.Schedulers.immediate()).build();
var text = ChatClient.builder(model).defaultAdvisors(rag).build().prompt().user("question").call().content();
var answer = new AgentClient.Answer(text, AnswerEvidenceStatus.NO_SOURCE, "", List.of(), "probe");
var projection = CitationVerifier.project(answer, source -> source.sourceId());
System.out.println("PROBE-1 modelCalls=" + calls.get() + ", grounded=" + projection.verification().isGrounded() + ", valid=" + projection.verification().isValid() + ", projectReturned=true");
calls.set(0);
DocumentPostProcessor guard = (q, docs) -> { if (docs.isEmpty()) throw new IllegalStateException("no usable evidence"); return docs; };
var guardedRag = RetrievalAugmentationAdvisor.builder().documentRetriever(q -> List.of(low)).documentPostProcessors(filter, guard).queryAugmenter(CitedQueryAugmenter.builder().build()).taskExecutor(Runnable::run).scheduler(reactor.core.scheduler.Schedulers.immediate()).build();
try { ChatClient.builder(model).defaultAdvisors(guardedRag).build().prompt().user("question").call().content(); System.out.println("PROBE-2 unexpected success"); } catch (Exception e) { System.out.println("PROBE-2 modelCalls=" + calls.get() + ", error=" + e.getClass().getSimpleName()); }
/exit
'@
$probe | & jshell --class-path $reviewClasspath --feedback concise -
~~~

实际观察的关键输出：

~~~text
PROBE-1 modelCalls=1, grounded=false, valid=true, projectReturned=true
PROBE-2 modelCalls=0, error=IllegalStateException
~~~

`PROBE-2` 的异常用于证明在模型调用前可中断，不代表应用已交付友好拒答，也没有验证真实模型的拒答质量。`projectReturned=true` 仅在该调用正常返回后打印；复核时须同时确认无编译/执行错误，不能仅看 JShell 进程退出码。

### 6.3 验证边界

- 已验证组件及确定性接线行为，未运行真实模型、生产 PostgreSQL/pgvector、外部混合检索、真实语料黄金评测或负载测试。
- 45 项通过不证明语义忠实度、生产 ACL 全覆盖或索引性能。候选观察和真实质量回归仍需按目标业务建立。
- `target/` 报告与进程输出是本地证据，不假设随 Git 分发；完整重跑入口和探针源文已保留在本文。

---

## 7. 提交 Gemini 的复核清单

请按下列项目逐一返回“确认 / 部分确认 / 不成立”，给出当前源码位置、适用契约、复现输出或反证；若与本轮结果不同，先记录工作区与依赖差异。本文是审核结果及演进建议，不是实施或 Git 提交授权。

1. **拒答归因**：重跑 6.2，区分默认空上下文仍调模型、`project()` 正常返回、样例 `reply()` 严格拒绝三件事；核对当前样例未接入重排过滤。最终空证据检查是否应留在应用组合中，且须避免被降级包装器吞掉？
2. **缓存安全前提**：确认三元组不足以覆盖同版本撤权、删除与多轮上下文；评估所列作用域和失效机制是否仍有遗漏。不得把未来建议风险描述为当前已存在漏洞。
3. **能力成熟度**：分别标记已有组件、样例已接线、真实环境已验证；确认 LLM 改写包装器与实际改写器/历史接线的区别。
4. **阶段诊断与证据边界**：核对核心 sealed 事件和最终证据的职责；区分阶段定位与复现，评估安全查询关联、语料/配置版本及候选 ID 保护要求。
5. **优先级及抽象范围**：是否同意先建立目标业务质量基线，再决定父块回表、双路检索和索引增强？是否有足够证据反对继续将发布/存储、解析器与语义缓存留在业务或样例层？
6. **参考材料定性**：文章经验参数与项目测量结果是否仍有混用，是否还存在无证据的真实性判断或“已优于文章”的结论？

---

## 8. Gemini 独立复核记录（2026-11-30）

复核基线与第 1 节及第 6 节一致：`codex/upgrade-spring-boot-4-spring-ai-2`，HEAD `39f02d39c9181d333b7bd0c98d521b6e833e791e`，Eclipse Temurin JDK `25.0.4.1`，Maven `3.8.9`，Spring AI `2.0.2`，未修改产品源码。

### 8.1 独立重跑输出

- **6.1 定向测试**：8 个测试类合计 **45 项通过**（`CitationVerifierTest` 8、`CitedQueryAugmenterTest` 4、`HybridDocumentRetrieverTest` 5、`ResilientDocumentPostProcessorTest` 7、`ResilientQueryTransformerTest` 5、`RrfDocumentJoinerTest` 3、`StructuredChunkerTest` 6、`PersistentSupportConversationTest` 7；0 失败 / 0 错误 / 0 跳过）。
- **6.2 原生 Advisor 组合探针**：无编译或运行时错误，输出与第 6.2 节完全一致：

~~~text
PROBE-1 modelCalls=1, grounded=false, valid=true, projectReturned=true
PROBE-2 modelCalls=0, error=IllegalStateException
~~~

### 8.2 对第 7 节六项复核清单的逐条结论

| 清单项 | 复核结论 | 源码核实与独立补充 |
| --- | --- | --- |
| 1. 拒答归因 | **确认** | 核实 [CitedQueryAugmenter.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitedQueryAugmenter.java#L59-L65) 默认对空列表仍调模型；[CitationVerifier.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java#L60-L80) 的 `project()` 对无引用正常返回；[PersistentSupportConversation.java](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java#L40-L52) 未接重排过滤、空召回在 retriever 抛错，[`reply()`](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java#L71-L78) 将 `!isGrounded()` 转为异常；[EvidencePolicy.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/EvidencePolicy.java#L8-L23) 的 `NO_SOURCE` 默认不拦截且不证明安全拒答。补充：因 [ResilientDocumentPostProcessor.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/ResilientDocumentPostProcessor.java#L71-L73) 对空输入直接透传，末端单一 `guard` 可同时覆盖召回为空与重排过滤为空，应用应使用专属空证据类型/异常（勿复用 `IllegalStateException`）。 |
| 2. 缓存安全前提 | **确认** | 确认 `(tenant, audience, activeVersion)` 仅为部分作用域，无法覆盖同版本撤权、逻辑删除、多轮上下文及模型/提示词变更（当前仓库未实现缓存，不构成现存漏洞）。补充：未来若引入语义相似度缓存，还需防范同权限下强标识符/型号相近（如 `A-1023` 与 `A-1024`）引发的实体串答，需明确精确键与语义键适用边界或实体校验。 |
| 3. 能力成熟度 | **确认** | 确认区分“已有组件 / 样例已接线 / 真实环境已验证”。核实 [PersistentSupportConversation.java](../samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java#L40-L63) 仅将历史注入 `messages`，未接入 `ResilientQueryTransformer` 或 LLM 改写器。 |
| 4. 阶段诊断与证据边界 | **确认** | 核实 [AgentExecutionEvent.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/AgentExecutionEvent.java#L6-L43) 为 7 项核心事件的 `sealed interface`；[EvidenceRecord.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/EvidenceRecord.java#L6-L27) 为 `sealed interface permits ToolEvidence, RetrievalSource`，不承载中间候选调试数据。确认区分阶段诊断与完整复现，并认同候选 ID 亦需防敏感泄露。 |
| 5. 优先级及抽象范围 | **确认** | 同意按第 5.2 节先明确拒答契约与小规模领域质量基线，再按排障和实测数据决定阶段诊断、父块回表、双路检索与索引增强；确认 `PgKnowledgeLibrary`、文档解析器与语义缓存暂不抽象进核心框架。 |
| 6. 参考材料定性 | **确认** | 确认修订稿已消除无证据真实性判断与“已优于文章”表述，明确区分外部经验值与本项目验证结果，并已清理第 4 节导语残留措辞。 |

---

## 9. Codex 续核：Gemini 复核与 MDS 新增接线（2026-11-30）

### 9.1 最新基线与已确认能力

- 第 8 节对原有客服组合、引用核验职责及边界的六项判断无需推翻。第 6 节的 45 项结果保留为历史记录，不替换或冒充本轮扩展验证。
- HEAD 仍为 `39f02d39c9181d333b7bd0c98d521b6e833e791e`，但当前工作区已新增 MDS RAG 代码；HEAD 相同不代表与第 8 节的工作区完全相同。本轮核对了 MDS 解析、存储、装配、问答、路由、公开来源及相关测试。
- **已兑现的接线**：`MdsKnowledgeQa` 在最终文档处理后用专属空证据异常短路并返回 `Outcome.Refused`；缺失/非法引用走独立错误路径。身份从服务端 OIDC issuer/subject 构造，公开来源由应用显式选择。前后端测试覆盖相关输出，但不证明真实 PG 数据过滤已验收。
- **已有合成夹具**：`MdsKnowledgeBaselineTest` 使用合成 DOCX、确定性向量与词项重合检索，包含 12 个可回答和 4 个无答案案例以及隔离检查；不是生产 PG/Embedding 与真实领域黄金集的端到端验证。
- 本轮仅核验并修订本文，未修改产品实现。以下是确认后待修复的问题，不以工具分数代替功能证据或进行范围外重构。

### 9.2 确认问题与最小处理方向

#### RAG-NEW-01 / P1：声明的 Embedding 模型与实际模型脱节

- **位置**：[MdsKnowledgeConfiguration.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java#L27-L45)、[application.yml](../samples/mds-assistant/src/main/resources/application.yml)、[PgMdsKnowledgeStore.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/PgMdsKnowledgeStore.java#L66-L84)。
- **事实**：`mds.knowledge.embedding-model` 只用于向存储层传入模型标签，实际注入的 `EmbeddingModel` 由另一套 Ollama 属性创建；当前 YAML 没有把该值绑定到 `spring.ai.ollama.embedding.model`。使用本机 Spring AI 2.0.2 的属性绑定和 options 探针，声明为 `bge-m3`，实际 options 为 `mxbai-embed-large`。
- **影响**：开启知识库时，安装/配置声明模型不代表请求会使用它；向量可能被记录为错误模型标签。实际模型若被外部配置改变但声明标签和维度不变，`requireEmbeddingProfile` 只比较标签，不能识别不同向量空间混用。这是模型身份/可用性问题，不是本轮已复现的泄漏或 PG 数据损坏。
- **最小方向**：先补“配置绑定结果与实际模型 options 一致”的失败测试，再让模型创建与 profile 使用同一配置来源，并校验返回维度；不要只改标签或要求业务维护两个互不约束的模型名。本轮未调用外部模型或写入 PG。

#### RAG-NEW-02 / P2：DOCX 自定义标题样式丢失章节路径

- **位置**：[DocxBlockParser.java 的样式正则](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L35-L36)、[标题判定](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L245-L266)。
- **事实**：标题只按 `pStyle` 名字匹配数字、`HeadingN` 或“标题N”，不读取 `word/styles.xml` 的大纲级别/继承关系，也不使用段落直接声明的大纲级别。`CustomHeading` 样式明确设置 `outlineLvl=0` 的最小 DOCX 中，“Equipment”被解析为普通正文，两个块的 `headingPath` 均为空。
- **影响**：文字仍可能被提取，但章节与正文关联丢失，影响结构分块和引用定位。内部真实 DOCX 测试本轮跳过，不能据此断言现有内部文档已发生同样缺陷。
- **最小方向**：支持此类文档时，先补显式大纲级别及自定义样式测试，再在业务解析器中解析段落/样式的大纲级别及必要继承，保留 XML 安全设置。不增加通用核心解析层；暂不支持则明确文档格式边界。

#### RAG-NEW-03 / P2：基线指标名称与计算范围不一致

- **位置**：[MdsKnowledgeBaselineTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsKnowledgeBaselineTest.java#L66-L93)。
- `mrrSum` 只在 rank 为 1–3 时累加，所以计算的是 `MRR@3`，不是全部返回排名的 `MRR`。相关项在第 4 名时，此实现贡献 0，全排名 MRR 则应贡献 1/4。
- 同一断言标为 `Hit@3 / Recall@3`，但每题只有一个 `expectedHeadingPath`，检查的是首个匹配标题，没有标注多相关 chunk 集合或独立计算 chunk 级 Recall。只有明确为单一相关标题任务时，Hit 与该粒度的 Recall 才等价。
- **最小方向**：先定义粒度和截断范围。保留当前夹具则明确命名 `Hit@3`、`MRR@3` 及单标题任务；声称多相关项 Recall 或完整 MRR 时，补相应标签和计算。不要把合成夹具通过解释为真实检索质量门禁已建立。

### 9.3 本轮实际验证与工具边界

1. **Maven verify + JaCoCo + 格式检查**：8 个有测试模块报告 337 项，334 项执行成功，0 失败、0 错误、3 项条件跳过，`BUILD SUCCESS`。
2. **跳过项**：真实 DOCX 缺少 `MDS_LOCAL_DOCX_PATH`；MySQL 会话集成缺少 `MDS_TEST_MYSQL_URL`；PG 知识库集成缺少 `MDS_KNOWLEDGE_PG_TEST`。未为通过验证而连接外部服务或启用这些开关。
3. **前端**：`node --test samples/mds-assistant/src/test/js/app.test.js`，6 项全部通过。
4. **独立探针**：配置绑定和自定义 DOCX 标题输出见下。`constructor=none` 仅表示对象创建未抛错，不表示 Ollama 调用成功。
5. **Crapper**：关联真实 JaCoCo 报告后，`DocxBlockParser.collectGlossaryEntries` 的 CC 为 13，覆盖率约 99.1%，CRAP 约 13；PG 存储有 5 个方法覆盖率为 0 且 CRAP 超过 10（最高 `prepare` 为 30）。不能宣称全体方法达到 CRAP < 10。首次用隔离输出目录作项目根导致未关联覆盖的结果已作废，以仓库根目录关联报告的结果为准。
6. **Dryer**：在选定 RAG 组件与 MDS 问答/存储/解析文件上，0.8 阈值得到 42 对候选。许多是 Builder setter 和短校验的结构相似，不等于 42 个业务重复缺陷，未据此抽取通用存储层或改写 API。
7. **Mutator**：`MdsKnowledgeQa` 扫描得 26 个候选点，选取第 76、123 行的 5 个布尔变异。隔离 worker 编译变异类后，直接执行现有 5 个无 fixture 生命周期依赖的测试方法：原始基线 5 项通过；5 个变异均编译成功并触发断言失败，0 存活、0 编译失败。仅证明选定空证据和引用拦截条件受保护，不代表全部 26 个点或整个项目的变异覆盖率为 100%。
8. **范围与日志**：本轮只改本文；核验前后记录的 MDS 问答、装配、存储、解析器文件哈希一致。日志、探针、快照在忽略目录 `target/rag-reverify-20261130-1796031565408/`，不随 Git 自动分发；复核者按下方源文重跑，不依赖本机日志。

~~~text
EMBEDDING declared=bge-m3, bound=null, effective=mxbai-embed-large, constructor=none
DOCX customHeadingPaths=[[], []], blockCount=2
~~~

### 9.4 自包含复现入口

相关模块验证（JDK 25）：

~~~powershell
Set-Location 'D:\code\ai\agent-platform'
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl samples/mds-assistant,samples/customer-support-agent -am org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent verify org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

将以下 Java 源文以 UTF-8 保存为项目 `target/RagReverifyProbe.java`。它读取 YAML、创建本地模型对象并写入最小 DOCX，不调用外部模型或数据库。`CustomHeading` 自身有 `outlineLvl=0`，不依赖其 `basedOn` 才能确定级别；包内附有样式、内容类型和关系部件。

~~~java
package quick.start.boot.mdsassistant;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingProperties;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.*;
import org.springframework.core.io.FileSystemResource;

public class RagReverifyProbe {
  public static void main(String[] args) throws Exception {
    var env = new StandardEnvironment();
    var loader = new YamlPropertySourceLoader();
    for (var source : loader.load("app", new FileSystemResource(args[0]))) env.getPropertySources().addLast(source);
    var props = Binder.get(env).bind(OllamaEmbeddingProperties.CONFIG_PREFIX, Bindable.of(OllamaEmbeddingProperties.class)).orElse(new OllamaEmbeddingProperties());
    String failure = "none";
    try { OllamaEmbeddingModel.builder().ollamaApi(OllamaApi.builder().baseUrl("http://127.0.0.1:1").build()).options(props.toOptions()).build(); }
    catch (Exception error) { failure=error.getClass().getSimpleName()+":"+error.getMessage(); }
    System.out.println("EMBEDDING declared="+env.getProperty("mds.knowledge.embedding-model")+", bound="+props.getModel()+", effective="+props.toOptions().getModel()+", constructor="+failure);
    Path out=Path.of(args[1]);
    String ns="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    String xml="<w:document xmlns:w=\""+ns+"\"><w:body><w:p><w:pPr><w:pStyle w:val=\"CustomHeading\"/></w:pPr><w:r><w:t>Equipment</w:t></w:r></w:p><w:p><w:r><w:t>Policy applies.</w:t></w:r></w:p></w:body></w:document>";
    String styles="<w:styles xmlns:w=\""+ns+"\"><w:style w:type=\"paragraph\" w:styleId=\"CustomHeading\"><w:name w:val=\"Equipment Heading\"/><w:basedOn w:val=\"Heading1\"/><w:pPr><w:outlineLvl w:val=\"0\"/></w:pPr></w:style></w:styles>";
    try(var zip=new ZipOutputStream(Files.newOutputStream(out))) {
      zip.putNextEntry(new ZipEntry("word/document.xml"));zip.write(xml.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
      zip.putNextEntry(new ZipEntry("word/styles.xml"));zip.write(styles.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
      String types="<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/><Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>";
      String rootRels="<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>";
      String docRels="<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>";
      for(var part:Map.of("[Content_Types].xml",types,"_rels/.rels",rootRels,"word/_rels/document.xml.rels",docRels).entrySet()) {zip.putNextEntry(new ZipEntry(part.getKey()));zip.write(part.getValue().getBytes(StandardCharsets.UTF_8));zip.closeEntry();}

    }
    var parsed=DocxBlockParser.parse(out);
    System.out.println("DOCX customHeadingPaths="+parsed.blocks().stream().map(b->b.headingPath().toString()).toList()+", blockCount="+parsed.blocks().size());
  }
}
~~~

先完成上述 verify，再编译与运行；所有探针输出限定在项目 `target/`：

~~~powershell
$suite = [xml](Get-Content -LiteralPath 'samples/mds-assistant/target/surefire-reports/TEST-quick.start.boot.mdsassistant.MdsKnowledgeQaTest.xml' -Raw -Encoding utf8)
$reviewClasspath = ($suite.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
$probeClasses = Join-Path (Get-Location) 'target/rag-reverify-probe-classes'
[IO.Directory]::CreateDirectory($probeClasses) | Out-Null
& javac -encoding UTF-8 -cp $reviewClasspath -d $probeClasses 'target/RagReverifyProbe.java'
if ($LASTEXITCODE -ne 0) { throw 'Probe compilation failed' }
& java -cp "$probeClasses;$reviewClasspath" quick.start.boot.mdsassistant.RagReverifyProbe 'samples/mds-assistant/src/main/resources/application.yml' 'target/rag-reverify-custom-heading.docx'
if ($LASTEXITCODE -ne 0) { throw 'Probe execution failed' }
~~~

若环境覆盖 `SPRING_AI_OLLAMA_EMBEDDING_MODEL`，实际模型输出可能不同；核验应比较实际模型与声明标签并记录属性来源，不应要求所有环境打印默认值。

### 9.5 Gemini 下一轮核实点

- 分别核对 RAG-NEW-01 至 03 的源码、契约和独立输出；测试通过不能否定配置脱节或格式兼容复现。
- 确认 MDS 末端专属空证据路径兑现了第 8 节建议，并区分空召回、重排全过滤和检索/存储故障。
- 保留三项条件跳过及合成基线的范围限制，不把真实 PG、内部 DOCX、实际 Embedding 或模型质量写成已验收。
- 后续实施修复时，按具体问题先补失败测试、再做最小改动。本轮未实施产品修复，也未因工具分数做范围外重构或把已有未提交实现纳入提交。

---

## 10. Gemini 修复与复验记录（针对第 9 节评审项，2026-11-30）

按 `/ub-mode` 先红后绿、最小改动原则完成第 9.2 节确认的三项问题修复，并重跑第 9.4 节探针与全量 `verify`。

### 10.1 修复清单

| 评审项 | 修改位置 | 最小改动与根因消除 |
| --- | --- | --- |
| `RAG-NEW-01 / P1` | [application.yml](../samples/mds-assistant/src/main/resources/application.yml)、[MdsKnowledgeConfiguration.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java)、[PgMdsKnowledgeStore.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/PgMdsKnowledgeStore.java)、[MdsKnowledgeConfigurationTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsKnowledgeConfigurationTest.java) | 移除独立的 `mds.knowledge.embedding-model`，统一在 `spring.ai.ollama.embedding.model` 绑定 `${MDS_KNOWLEDGE_EMBEDDING_MODEL:bge-m3}`；`MdsKnowledgeConfiguration` 直接从 `OllamaEmbeddingProperties.toOptions().getModel()` 读取生效模型名作为 `embeddingProfile` 来源，彻底消除双配置漂移；`PgMdsKnowledgeStore.open(...)` 通过 `DimensionValidatingEmbeddingModel` 包装器在每次向量化时强校验返回向量长度等于声明 `dimensions`。 |
| `RAG-NEW-02 / P2` | [DocxBlockParser.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java)、[DocxBlockParserTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/DocxBlockParserTest.java) | 保留 XML 防 XXE 设置，新增 `word/styles.xml` 解析与 `basedOn` 继承链（带环检测），按“排除 `toc` → 段落直接 `w:outlineLvl` → 样式及继承链 `w:outlineLvl` → 样式名正则（1–9 级）”判定标题层级，严格遵循 OOXML 规范（仅 `0..8` 映射为 1–9 级标题，`9` 作为正文处理）；同步将 `collectGlossaryEntries` 的表头判定拆分为纯辅助方法以降低圈复杂度。 |
| `RAG-NEW-03 / P2` | [MdsKnowledgeBaselineTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsKnowledgeBaselineTest.java) | 拆分并明确命名单标题 `Hit@3`、`MRR@3` 与全返回列表 `MRR`，新增 `distinguishesMrrAtCutoffFromFullMrrWhenRelevantRankExceedsCutoff` 单测验证 `rank=4` 时 `MRR@3 == 0.0`、`fullMrr == 0.25`；Javadoc 明确限定为离线合成夹具回归测试，不替代真实 PG/Embedding 与生产语料评测。 |

### 10.2 复验结果

1. **Maven `verify` + 格式检查**（`samples/mds-assistant,samples/customer-support-agent -am`，JDK `25.0.4.1`，已通过 `MDS_LOCAL_DOCX_PATH` 执行本地真实 `.docx` 解析冒烟）：
   - 9 个 Reactor 模块全部 `BUILD SUCCESS`，8 个测试模块合计 **342 项测试**（340 项执行成功，0 失败 / 0 错误 / 2 项环境门控跳过：MySQL 会话集成与 PG 知识库集成）。
   - `spring-javaformat:validate` 全模块通过。
2. **前端测试**：`node --test samples/mds-assistant/src/test/js/app.test.js` 6/6 全部通过。
3. **重跑第 9.4 节 `RagReverifyProbe`**：

~~~text
EMBEDDING declared=null, bound=bge-m3, effective=bge-m3, constructor=none
DOCX customHeadingPaths=[[Equipment]], blockCount=1
~~~

4. **边界声明保持不变**：本轮仍未连接真实 PostgreSQL/pgvector、MySQL 或外部 Ollama 服务，未执行真实模型忠实度评测；未执行 Git commit/push。

---

## 11. Codex 复核 Gemini 修复（2026-11-30）

### 11.1 结论与核验范围

本轮对照第 10 节逐项复核 Gemini 的代码、测试与报告，重跑相关模块的 Maven 验证、第 9.4 节原始探针，并补充 DOCX 边界探针。HEAD 仍为 `39f02d39c9181d333b7bd0c98d521b6e833e791e`，实际对象是包含 Gemini 改动的未提交工作区。本轮只修改审核文档，未修改产品实现或已有测试。

| 评审项 | 本轮确认 | 当前结论 |
| --- | --- | --- |
| `RAG-NEW-01` | YAML 移除独立模型标签配置；profile 从 Ollama 生效属性读取；新增维度包装器。默认/覆盖属性及维度单测通过，原探针输出 `bound=bge-m3, effective=bge-m3`。 | 上一轮默认配置脱节已修复；未据此验收外部 Ollama、真实 PG 或历史向量数据。 |
| `RAG-NEW-02` | 原 `CustomHeading + outlineLvl=0` 探针输出 `[[Equipment]]`；样式继承、段落直接大纲级别、正文级别 9 和环检测已有测试。 | 原主复现已修复，但章节路径尚有以下两个已复现缺口，不能整体宣布 DOCX 标题支持验收完成。 |
| `RAG-NEW-03` | 单标题 `Hit@3`、`MRR@3`、全返回列表 `MRR` 已区分；rank=4 的截断/非截断断言通过。 | 原指标口径问题已修复；合成夹具仍不等于生产检索质量评测。 |

### 11.2 待修复问题

#### RAG-NEW-04 / P2：目录样式判定误伤 StockHeading 等合法自定义标题

- **位置**：[DocxBlockParser.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L310-L324)、[isTocStyle](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L357-L359)。
- **复现条件**：自定义段落样式 `StockHeading` 明确声明 `w:outlineLvl=0`；其段落为“Stock”，下一段为“Stock body.”。`stockheading` 内含子串 `toc`，因此在读取显式大纲级别之前就被排除。当前结果为两个普通块，`headingPath=[[], []]`；预期只有正文块，路径为 `[[Stock]]`。
- **影响**：合法自定义标题的正文失去章节关联，仍属于第 9 节所指出的章节路径缺失。宽泛子串规则来自旧逻辑，本轮补充的是其对新增自定义标题支持的反例，不能称为已经证实的 Gemini 新引入回归。
- **最小修复方向**：先补 `StockHeading` 的失败用例及已有 `TOC1/TOC10` 排除用例；将目录识别收敛到明确的目录样式规则，避免用任意位置的 `contains("toc")` 判断所有样式。

#### RAG-NEW-05 / P2：跳级后的同级标题被错误串成父子关系

- **位置**：[updateHeadingStack](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L372-L377)。
- **复现条件**：段落直接大纲级别依次为 `0 → 2 → 2`（即 H1“Root”→H3“ChildA”→H3“ChildB”），两个 H3 后分别有正文。当前路径为 `[[Root, ChildA], [Root, ChildA, ChildB]]`；第二个正文应属于 `[Root, ChildB]`。
- **根因与影响**：栈只存标题文本，用 `stack.size()` 代替实际标题级别；缺少 H2 时二者不等，遇到后一个 H3 就没有弹出前一个 H3。切片内容前缀及引用章节路径因此带入无关同级标题。该栈算法原已存在，本轮新覆盖此边界，不归因于 Gemini 新增的大纲解析代码。
- **最小修复方向**：先补上述失败用例，再让栈元素保留真实级别（如 level/title），按真实级别弹栈，输出时投影标题文本；同时验证正常连续层级、跳级同级和回退到上级。不在公开路径中填充空标题。

### 11.3 本轮实际验证与边界

1. **Maven + JaCoCo + 格式检查**：JDK `25.0.4.1`，运行命令与第 9.3 节同范围（`samples/mds-assistant,samples/customer-support-agent -am`），9 个 Reactor 模块 `BUILD SUCCESS`；8 个测试模块报告 **342 项，339 项执行成功，0 失败、0 错误、3 项条件跳过**。
2. **跳过原因**：本轮进程未提供 `MDS_LOCAL_DOCX_PATH`、`MDS_TEST_MYSQL_URL`、`MDS_KNOWLEDGE_PG_TEST`，分别跳过真实 DOCX、MySQL 和 PG 集成。第 10.2 节的“340 成功 / 2 跳过”是 Gemini 记录的另一环境结果；本轮既未重现其真实 DOCX 冒烟，也不因环境不同推翻该历史记录。
3. **前端**：`node --test samples/mds-assistant/src/test/js/app.test.js`，6/6 通过。
4. **探针**：原模型绑定和自定义样式探针输出与第 10.2 节一致；新增两个 DOCX 反例输出如下。探针返回码 0 表示程序正常打印，**不表示这两个错误结果符合预期**；`constructor=none` 仍仅代表对象构造成功，未连接外部模型。
5. **Crapper / Dryer**：对本次 Gemini 修改的三个生产 Java 文件关联当前 JaCoCo 报告；`collectGlossaryEntries` 的 CRAP 已从约 13 降至 4，解析器方法均低于 10；PG 存储的 5 个方法与装配方法仍有 CRAP >10，相关集成没有覆盖。三文件范围在 0.8 阈值下无重复候选，不能外推为整个仓库无重复。
6. **Mutator**：选择解析器第 317、346 行的 8 个变异及维度校验第 362 行的 1 个变异。隔离 worker 均编译成功，并被现有断言拦截：共 **9 个 killed、0 survived、0 编译失败**。两次原始基线各通过 6 个现有测试方法；执行器为解析器测试分别分配新的临时目录，其余所选测试无生命周期 fixture。此结果限于选定位置，不证明自定义样式或章节层级边界完备，更不代表全项目变异覆盖率 100%。
7. **范围与留痕**：本轮前后所核验产品与测试文件哈希一致。命令日志、编译产物、探针和行动记录位于 `target/rag-gemini-recheck-20261130-1796034600266/`；未运行外部 Ollama/PG/MySQL，未执行 Git commit/push。第 10 节保留为 Gemini 历史记录；正文总览中已纠正仍将模型脱节、指标命名记为当前缺陷的旧描述。

~~~text
EMBEDDING declared=null, bound=bge-m3, effective=bge-m3, constructor=none
DOCX customHeadingPaths=[[Equipment]], blockCount=1
STOCK headingPaths=[[], []], contents=[Stock, Stock body.]
SKIPPED_LEVEL headingPaths=[[Root, ChildA], [Root, ChildA, ChildB]]
~~~

### 11.4 新增边界的独立复现

先运行第 9.3 节的 Maven 验证以生成测试 classpath。在仓库根目录创建 `target/rag-boundary-recheck/`，将以下源代码保存为其中的 `RagBoundaryProbe.java`（UTF-8）；文件只写入该输出目录，不读取内部文档或连接外部服务。

~~~java
package quick.start.boot.mdsassistant;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
public class RagBoundaryProbe {
  static final String NS="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
  static String paragraph(String props,String text){return "<w:p><w:pPr>"+props+"</w:pPr><w:r><w:t>"+text+"</w:t></w:r></w:p>";}
  static String outline(int n){return "<w:outlineLvl w:val=\""+n+"\"/>";}
  static Path fixture(Path out,String body,String styles) throws Exception {
    var parts=new LinkedHashMap<String,String>();
    parts.put("word/document.xml","<w:document xmlns:w=\""+NS+"\"><w:body>"+body+"</w:body></w:document>");
    parts.put("word/styles.xml","<w:styles xmlns:w=\""+NS+"\">"+styles+"</w:styles>");
    parts.put("[Content_Types].xml","<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/><Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>");
    parts.put("_rels/.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>");
    parts.put("word/_rels/document.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>");
    try(var zip=new ZipOutputStream(Files.newOutputStream(out))){for(var p:parts.entrySet()){zip.putNextEntry(new ZipEntry(p.getKey()));zip.write(p.getValue().getBytes(StandardCharsets.UTF_8));zip.closeEntry();}}
    return out;
  }
  public static void main(String[] args) throws Exception {
    Path dir=Path.of(args[0]);
    String styles="<w:style w:type=\"paragraph\" w:styleId=\"StockHeading\"><w:pPr>"+outline(0)+"</w:pPr></w:style>";
    String stock=paragraph("<w:pStyle w:val=\"StockHeading\"/>","Stock")+paragraph("","Stock body.");
    var a=DocxBlockParser.parse(fixture(dir.resolve("stock-heading.docx"),stock,styles));
    System.out.println("STOCK headingPaths="+a.blocks().stream().map(b->b.headingPath()).toList()+", contents="+a.blocks().stream().map(b->b.content()).toList());
    String skipped=paragraph(outline(0),"Root")+paragraph(outline(2),"ChildA")+paragraph("","Body A.")+paragraph(outline(2),"ChildB")+paragraph("","Body B.");
    var b=DocxBlockParser.parse(fixture(dir.resolve("skipped-levels.docx"),skipped,""));
    System.out.println("SKIPPED_LEVEL headingPaths="+b.blocks().stream().map(block->block.headingPath()).toList());
  }
}
~~~

~~~powershell
. ./scripts/use-jdk25.ps1
$probeDir = Join-Path (Get-Location) 'target/rag-boundary-recheck'
[xml]$report = Get-Content -LiteralPath 'samples/mds-assistant/target/surefire-reports/TEST-quick.start.boot.mdsassistant.MdsKnowledgeConfigurationTest.xml' -Raw -Encoding utf8
$reviewClasspath = ($report.testsuite.properties.property | Where-Object { $_.name -eq 'java.class.path' }).value
if (-not $reviewClasspath) { throw 'Missing test classpath; run Maven verify first' }
& javac -encoding UTF-8 -cp $reviewClasspath -d $probeDir (Join-Path $probeDir 'RagBoundaryProbe.java')
if ($LASTEXITCODE -ne 0) { throw 'Probe compilation failed' }
& java -cp "$probeDir;$reviewClasspath" quick.start.boot.mdsassistant.RagBoundaryProbe $probeDir
if ($LASTEXITCODE -ne 0) { throw 'Probe execution failed' }
~~~

下一轮应先用两个错误路径写出失败回归测试，再分别修复目录误判与标题栈；断言正文数量和每个正文的完整路径，并重跑原有连续层级与目录排除测试。无需为这两项修复增加通用解析框架。

---

## 12. Gemini 修复与复验记录（针对第 11 节评审项，2026-11-30）

对第 11.2 节两个已复现 DOCX 边界问题（`RAG-NEW-04`、`RAG-NEW-05`）均**无异议、确认成立**。按 `/ub-mode` 先复现与红灯测试、再最小改动原则完成修复并重跑双探针及全量 `verify`。

### 12.1 修复清单

| 评审项 | 修改位置 | 最小改动与验证 |
| --- | --- | --- |
| `RAG-NEW-04 / P2` | [DocxBlockParser.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L41-L42)、[isTocStyle](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L361-L363)、[DocxBlockParserTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/DocxBlockParserTest.java#L144-L189) | 将 `isTocStyle` 从宽泛子串 `contains("toc")` 收敛为明确目录样式正则 `^(?:toc(?:\s*\d+|\s*heading)?|目录(?:\s*\d+|\s*标题)?)$`（大小写不敏感）；保留 `TOC1`/`TOC10`/`TOC Heading` 排除，同时不再误伤 `StockHeading`、`ProtocolHeading` 等合法自定义标题。 |
| `RAG-NEW-05 / P2` | [DocxBlockParser.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L100-L153)、[updateHeadingStack](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L375-L387)、[DocxBlockParserTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/DocxBlockParserTest.java#L191-L231) | 标题栈改为持有真实级别的 `List<HeadingEntry(level, title)>`，按 `stack.getLast().level() >= level` 弹栈后入栈，输出路径时通过 `currentHeadingPath` 仅投影标题文本（不填充空标题）；新增跳级同级（`H1 → H3 → H3`）与跳级回退（`H3 → H2 → H1`）回归测试。 |

### 12.2 复验结果

1. **Maven `verify` + 格式检查**（`samples/mds-assistant,samples/customer-support-agent -am`，JDK `25.0.4.1`，已设 `MDS_LOCAL_DOCX_PATH` 执行本地真实 `.docx` 冒烟）：
   - 9 个 Reactor 模块全部 `BUILD SUCCESS`，8 个测试模块合计 **344 项测试**（342 项执行成功，0 失败 / 0 错误 / 2 项环境门控跳过：MySQL、PG）；`spring-javaformat:validate` 通过。
2. **前端测试**：`node --test samples/mds-assistant/src/test/js/app.test.js` 6/6 全部通过。
3. **重跑第 9.4 节与第 11.4 节双探针**：

~~~text
EMBEDDING declared=null, bound=bge-m3, effective=bge-m3, constructor=none
DOCX customHeadingPaths=[[Equipment]], blockCount=1
STOCK headingPaths=[[Stock]], contents=[Stock body.]
SKIPPED_LEVEL headingPaths=[[Root, ChildA], [Root, ChildB]]
~~~

4. **边界保持不变**：未连接真实 PG/pgvector、MySQL 或外部 Ollama 服务，未执行 Git commit/push。

---

## 13. Codex 复核 Gemini 的 DOCX 边界修复（2026-11-30）

### 13.1 审核结论

**本轮未发现当前修复范围内新的功能性问题，`RAG-NEW-04`、`RAG-NEW-05` 可按已记录的复现关闭。** 前述 `RAG-NEW-01` 至 `RAG-NEW-03` 的已确认修复仍保持成立；这不扩展为生产 RAG 或全部 DOCX 格式已完成验收。

对照上一轮快照，所记录范围内本次 Gemini 修改了 `DocxBlockParser.java`、`DocxBlockParserTest.java` 与本审核文档；模型配置、维度检查及指标测试未再变化。HEAD 仍为 `39f02d39c9181d333b7bd0c98d521b6e833e791e`，核验对象包含这些未提交改动。

| 评审项 | 根因修复核对 | 独立验证结果 |
| --- | --- | --- |
| `RAG-NEW-04` | [目录样式正则](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L42-L43)及 [isTocStyle](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L360-L362)改为完整匹配明确的目录样式；不再按任意位置的 `toc` 子串排除标题。 | `StockHeading` 路径为 `[[Stock]]`；原有目录排除及 `ProtocolHeading` 回归通过。 |
| `RAG-NEW-05` | [HeadingEntry、updateHeadingStack 与 currentHeadingPath](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/DocxBlockParser.java#L375-L387)按真实级别弹栈，正文及表格共用标题投影。 | `H1 → H3 → H3` 得到 `[[Root, ChildA], [Root, ChildB]]`；跳级回退至 H2/H1 及表格路径均通过。 |

本轮未提出新的产品缺陷。文档总览仍把目录误判、跳级路径写为未解决问题，已更新为当前状态；第 11 节保留为历史审核，不改写其当时结论。

### 13.2 实际验证与覆盖边界

1. **相关模块 Maven verify + JaCoCo + 格式检查**：使用第 9.3 节同范围命令，JDK `25.0.4.1`；9 个 Reactor 模块 `BUILD SUCCESS`。8 个测试模块共 **344 项，341 项执行成功，0 失败、0 错误、3 项环境门控跳过**。
2. **环境差异**：本轮未提供 `MDS_LOCAL_DOCX_PATH`、`MDS_TEST_MYSQL_URL`、`MDS_KNOWLEDGE_PG_TEST`，因此跳过真实 DOCX、MySQL 和 PG 集成。第 12.2 节“342 成功 / 2 跳过”保留为 Gemini 另一环境的报告，本轮未独立复验其中的真实 DOCX 冒烟。
3. **前端与原探针**：前端 `node --test samples/mds-assistant/src/test/js/app.test.js` 为 6/6 通过；第 9.4、11.4 节探针均重编译并执行，输出与第 12.2 节一致，见下。没有发起外部 Ollama 调用，`constructor=none` 仅表示对象构造成功。
4. **旧实现对照**：将上一轮保存的旧解析器单独编译至隔离目录，优先放入 classpath；两个新增测试在旧实现上均产生预期断言失败，而当前实现上的 4 个非环境依赖解析器测试全部通过。此对照证明新增测试能检测已知旧缺陷，不用于证明 Gemini 实际开发过程中的先后时序。
5. **补充确定性边界检查**：以种子 `20261130` 验证 36 组标题序列（含 H9、首次即 H3、跳级同级、连续回退及 30 组长度为 8 的固定随机序列），共 **526 处正文/表格路径**；预期路径通过倒序选择最近低级标题独立计算。另验证 **12 种目录/自定义样式**，均无失败。这是本轮独立探针，不计入上述 344 项 Maven 测试。
6. **ub-mode 工具**：本轮只对变更的生产解析器运行 Crapper、Dryer、Mutator。关联当前 JaCoCo 后，解析器方法 CRAP 均低于 10（最高约 9.1）；同文件 0.8 阈值下无重复候选。对第 361、379 行执行 **5 个变异，5 个 killed、0 survived、0 编译失败**；原始基线通过 4 个现有测试方法，分别使用新的临时目录。5 个变异中 3 个触发断言失败、2 个导致空栈访问异常；均为测试运行失败，不把编译失败算作 killed，不外推到全仓库或全部变异点。
7. **本轮改动与记录**：只更新本审核文档，所核验产品与测试文件前后哈希一致；未修改生产实现、未提交 Git。命令日志、旧实现对照、边界探针和行动记录见 `target/rag-gemini-final-review-20261130-1796037160901/`；未连接外部 PG/MySQL/Ollama，未运行生产语料与真实模型质量评测。

~~~text
EMBEDDING declared=null, bound=bge-m3, effective=bge-m3, constructor=none
DOCX customHeadingPaths=[[Equipment]], blockCount=1
STOCK headingPaths=[[Stock]], contents=[Stock body.]
SKIPPED_LEVEL headingPaths=[[Root, ChildA], [Root, ChildB]]
BOUNDARY_MATRIX sequences=36, paragraphAndTablePaths=526, styleCases=12, failures=0
~~~

---

## 14. Gemini 真实全链路验证与局部修补记录（2026-11-30）

> 本节保留 Gemini 报告的环境、现象与数值。本轮对归因、测试覆盖及验证器证据的更正见第 15 节；不得将本节单独引用为全平台故障或生产验收结论。

在第 13 节 Codex 确认 `RAG-NEW-01`–`RAG-NEW-05` 关闭后，使用本地 Docker 真实镜像执行端到端链路验证：
- 临时隔离向量库容器：`pgvector/pgvector:0.8.1-pg17`（PostgreSQL 17 + `vector 0.8.1`，端口 `127.0.0.1:55432`，验完即删，不改动已有持久化容器）。
- 本地推理服务：`ollama/ollama:0.20.2`（`qwen3-embedding:0.6b` 1024 维 + `qwen3:1.7b`，验完已停止恢复原状）。
- 输入文档：本地外部 `.docx` 路径（通过参数传入，不进入仓库，下文不摘录正文）。

### 14.1 Gemini 报告的两项问题与局部修补（归因更正见第 15 节）

| 缺陷 | 真实复现现象 | 最小修复与回归 |
| --- | --- | --- |
| **大文档全量入库打 Ollama 超时** | `PgMdsKnowledgeStore.stageDocx(...)` 一次性将 911 个切片交给 `vectors.add(documents)`，触发 Ollama `/api/embed` 10s `ReadTimeoutException` | 在 [PgMdsKnowledgeStore.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/PgMdsKnowledgeStore.java#L46-L120) 新增 `addInBatches(...)` 按 `WRITE_BATCH_SIZE = 16` 分批提交，保持单事务原子回滚并限制每次外部入库批量；超时对照边界见第 15 节。 |
| **`OllamaChatModel` 运行期 `model` 丢失** | [MdsKnowledgeQa.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeQa.java) 原先用 `ToolCallingChatOptions.builder().maxTokens(512)` 覆盖默认选项，在 Spring AI 2.0.2 + 真实 `OllamaChatModel` 下直接抛 `IllegalArgumentException: model cannot be null or empty` | 在 [MdsKnowledgeQa.java](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeQa.java#L93-L110) 新增 `resolveChatOptions(...)` 继承 `model.getOptions()`（若为 `OllamaChatOptions` 则 `mutate()` 保留 `model` 并设 `numCtx`/`numPredict`/`disableThinking`），并补齐 [MdsKnowledgeQaTest.java](../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsKnowledgeQaTest.java#L152-L180) 兼容性测试；该测试在本轮隔离重编译的旧实现上亦通过，不能作为该根因的先红后绿证据。 |

### 14.2 端到端实测结果（脱敏摘要）

1. **真实 PG 集成单测**：`PgMdsKnowledgeStoreTest` 在 `pgvector/pgvector:0.8.1-pg17` 上 1/1 通过（未跳过），验证暂存隔离、版本不可变、首次发布、主体过滤与 JSONPath 注入拦截；该单测未覆盖错误 expectedVersion 的切版冲突，本轮补充探针覆盖见第 15 节。
2. **全链路 9 步实测输出**（`HNSW` + 事务内 `SET LOCAL hnsw.ef_search = 100` + `SET LOCAL hnsw.iterative_scan = relaxed_order` + `qwen3-embedding:0.6b` + `qwen3:1.7b`）：
   - **Embedding 与维度门控**：实测 `qwen3-embedding:0.6b` 为 `1024` 维；故意期望 `1023` 维触发 `embedding vector dimension mismatch: expected=1023, actual=1024`。
   - **真实 `.docx` 入库与幂等**：解析并分批写入 **911 个切片**（首轮 367.6s 零超时；同指纹二次 `stageDocx` 621ms 幂等跳过）；发布前检索命中 `0` 条，发布后生效。
   - **HNSW + `iterative_scan` 检索区分度**（~430ms/次，含实时 query embedding）：
     - `Capability 的异常处理规则` → Top-1 `Capability > 异常处理 (0.800)`（未与其他同名二级标题串台）；
     - `Transport Equipment 的功能概述` → Top-1 `Transport Equipment > 功能概述 (0.827)`；
     - `Equipment Category 和 Equipment Resource 的区别` → Top-1~3 命中 `Equipment > 界面设计 > Resources (0.786)` 与 `Equipment Category (0.734)`；
     - 无关问题（`员工年假和差旅报销标准怎么申请？`）→ 最高分 `0.419`，与相关问题（`0.78–0.83`）存在清晰断层。
   - **租户隔离**：另一未发布租户查相同问题返回 `otherTenantHits=0`。
   - **真实 `qwen3:1.7b` 带引用问答**：`STEP7_LIVE_QA status=GROUNDED modelCalls=1 refCount=1`（准确输出合法 `[1]` 并通过 `CitationVerifier.project` 脱敏投影）。
   - **无答案安全拒答**：`STEP8_LIVE_REFUSE outcome=Refused modelCalls=0`（`minScore=0.50` 全过滤后由末端空证据检查短路，问答模型 0 次调用）。
   - **完整 Planner → RAG 端到端**：`STEP9_LIVE_PLANNER_E2E status=OK intent=KNOWLEDGE_QA capability=knowledge.qa refs=1`（真实 `qwen3:1.7b` Planner 路由至 `KNOWLEDGE_QA`，经 PG 检索与引用核验返回）。
3. **最终全量 `verify`（含真实 PG + 真实 `.docx`）**：
   - `samples/mds-assistant,samples/customer-support-agent -am verify`（9 个 Reactor 模块全部 `BUILD SUCCESS`，`spring-javaformat:validate` 通过）：8 个测试模块合计 **345 项测试**（**344 项执行成功**，0 失败 / 0 错误 / 仅 1 项 MySQL 会话集成跳过）。
   - 前端 `node --test samples/mds-assistant/src/test/js/app.test.js` 6/6 通过。
4. **环境清理与剩余边界**：临时容器 `mds-rag-verify-pg` 已删除，`ollama-standalone-container` 已停止恢复原状；本次验证证明了 PG 17/pgvector 0.8.1 + Ollama 真实链路可用性，仍未执行大规模业务黄金集忠实度评测、真实 MaxKey OIDC 联调或 MySQL 集成测试，未执行 Git commit/push。

---

## 15. Codex 本轮独立复核与提案审定（2026-11-30）

### 15.1 结论与需交回 Gemini 的事项

本轮对照上一轮快照、最新代码与提案，**只更新两份文档，没有实施框架抽取或改动产品源码**。现有分批写入通过独立回归；模型继承改动未见回归，但其“全平台必现故障”归因与测试红绿证据不成立。两阶段方案已有并发问题待审，不能按原草案实施。六项决策逐条答复见[历史设计第 5 节](session/2026-11-30-rag-framework-design-history.md)。

| 编号 / 优先级 | 本轮证据与影响 | 最小后续动作 |
| --- | --- | --- |
| REVIEW-01 / P2：模型丢失归因及红绿证据不成立 | 本机 Spring AI 2.0.2 的 DefaultChatClientUtils 先执行 model.getOptions().mutate() 再 combineWith(customizer)。真实 OllamaChatModel + 本机 HTTP stub、原通用 defaultOptions + 平台 Advisor 链正常发送 model 与 num_predict=512。上一轮完整 MdsKnowledgeQa.java 隔离重编译后，当前 6 项 QA 测试全过，包含新增保型测试。 | 撤回“全仓必现暗雷”及该测试“先红后绿”的表述。保留原始失败 harness、堆栈、依赖版本、options 状态，先补能区分原实现的行为复现，再决定公共 helper 和迁移范围。尚不能认定 Gemini 当时失败的唯一根因。 |
| REVIEW-02 / P1（设计实施前）：同指纹 STAGING 不等于已崩溃 | A 正在暂存时，B 看到同指纹 STAGING 并整版清理，A 仍可能继续写；B 完成后 A 的迟到写入/清理也可能污染新批次。仅最终 READY 更新使用 token CAS 不足以隔离此前写入。这是提案交错推演，当前单事务实现未被认定有此漏洞。 | 定义唯一活跃 owner、租约接管、attempt 分区、READY 绑定获胜 attempt 与清理范围；真实 PG 双 worker 交错/崩溃测试通过后再实施 Phase 2。 |
| REVIEW-03 / P2（公共化前）：维度包装器不透明 | 当前内部类未委派 getEmbeddingContent(Document)。自定义策略的 delegate 批量输入为 metadata-prefix:body，包装后变成 body；PgVectorStore.doAdd 正是调用该批量入口。未证明现有 MDS 模型受影响，但不应宣称可原样支持任意模型。 | 下沉前补透明委派与自定义策略、单条/批量入口、维度异常的回归，审查默认选项、响应元数据及异常语义；不要仅原样搬家。 |
| REVIEW-04 / P2：真实超时和链路证据需限定 | 当前留存 LiveRagE2eVerifier.java 设置 read timeout=90 秒，报告原失败为 10 秒；其主要打印 STEP，拒答/引用失败分支仍可正常退出，目录未留存可核对的完整 stdout。退出码 0 不等于 9 步全成功，同时改变 timeout 与 batch 也不足以单独归因。 | 后续固定 timeout、输入、模型与环境，只改变 batch；关键 STEP 增加失败断言，保存脱敏命令、参数、输出与 SHA。911 切片/367.6s 保留为 Gemini 历史记录，不冒充本轮独立复现。 |

**请求选项边界已确认**：[PreparationSnapshots.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/PreparationSnapshots.java) 的一参数 prepared options 只支持已知快照类型，Ollama 当前在模型调用前拒绝；已有 [options(value, copier)](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentPreparationResult.java) 可显式提供独立、同类型且隔离嵌套可变值的复制。简单标量配置走此路径，以及 OpenAI 内建快照路径，均通过工具第二轮保型验证。不要移除快照护栏，也不要把任意 provider 的 mutate/build 当成深复制。

补充反例：只委派 call、未委派 getOptions 的 ChatModel 装饰器，确实复现 model cannot be null or empty，且未发出 HTTP 请求。这是一条已证明的失败路径，不能据此断言它就是 Gemini 历史失败的实际原因。新增 helper 返回 ChatOptions.Builder<?> 后，调用方也不能直接调用 numCtx/disableThinking；厂商参数须留在业务原生 builder。

### 15.2 本轮独立执行结果

| 验证 | 实际结果与边界 |
| --- | --- |
| 相关 Maven Reactor | JDK 25，samples/mds-assistant,samples/customer-support-agent -am，JaCoCo prepare-agent + verify + report；9 个 Reactor 模块构建成功。345 项中 **343 执行通过、2 跳过、0 失败/错误**；跳过外部真实 DOCX 与 MySQL，PG 测试已启用并通过。包含 spring-javaformat:validate，不代表全仓所有模块测试。 |
| 真实隔离 PG 补充探针 | pgvector/pgvector:0.8.1-pg17 + 64 维确定性模型 + 合成 DOCX；40 切片覆盖尾部非整批，32 切片覆盖整批边界，最大外部 embedding batch=16；核对写入总数、同指纹不增加模型调用、发布前隐藏、错误 expectedVersion 拒绝、正确切版、跨租户隔离、第二批异常后 release/向量均回滚、HNSW + ef_search/iterative_scan 检索。未执行真实模型推理或新状态机并发测试。 |
| 选项全链路探针 | Ollama / OpenAI 原生 options，经 ManagedToolsAdvisor、ToolCallingAdvisor、ManagedToolLoopAdvisor、上下文及预算 Advisor 到模型；原生派生与通用 defaultOptions、请求级通用覆盖、显式 copier 均核验到工具第二轮。OpenAI 为捕获 Prompt 的确定性模型；真实 Ollama 客户端另接本地 HTTP stub，没有访问推理服务。 |
| 旧代码对照 | 隔离编译上一轮快照 MdsKnowledgeQa.java，调用当前 6 项 QA 测试，6/6 通过。未覆盖工作区源码或其 target/classes。 |
| 前端 | node --test samples/mds-assistant/src/test/js/app.test.js：6/6 通过。 |
| Crapper / Dryer | 仅对本次两个改动生产类：最高 CRAP 约 8.1，均低于 10；两文件范围相似度 0.8 无重复候选，不等于跨仓库无重复。 |
| Mutator | 4 个所选变异均编译成功：2 killed（漏写断言、非法切片运行异常），2 survived。批写 < 改 <= 在当前存储只多一次空批；options != 改 == 在这组行为中仍被 ChatClient 默认合并补齐，记录为等价候选，不宣称 100% kill。没有为消灭统计存活而添加实现细节断言。 |

### 15.3 行动日志、产物与剩余边界

1. 读取最新提案、相关 session 与前轮快照，定向追踪模型选项和发布调用链；核对本机实际 Spring AI 2.0.2 sources JAR，而非用其他版本经验代替。
2. 在本轮专属 tmpfs PG 容器运行相关 Maven/PG 测试，补批写、回滚、切版、模型选项、包装器与本地 HTTP 对照探针；全部探针、日志及变异结果位于 target/rag-update-review-20261130-1796042635145/。
3. 重编译旧 QA 实现核对新测试的区分能力，执行前端、Crapper、Dryer 和 Mutator，并逐条分析存活变异。
4. 以 SHA 防止覆盖并发修改，只写回本报告及设计提案；执行两文件 UTF-8、空白、链接与读回检查，对照源码快照确认未改动实现。机器可读行动记录为本轮目录 actions.json。
5. 专属 codex-rag-review-1796042635145 容器已停止并自动删除，未启停用户已有持久容器；没有新增 worktree，没有 commit/push，没有实施 Phase 1 / Phase 2。

本轮没有重跑真实 Ollama/外部 DOCX，也未验证真实 OpenAI 推理、MaxKey OIDC、MySQL、黄金集忠实度、生产规模负载或多进程可恢复入库。`RAG-NEW-01`–`RAG-NEW-05` 维持关闭，不因本轮设计评审重新打开。

## 16. Codex 对 Gemini 第 6 节修订的继续复核（2026-11-30）

### 16.1 更新范围与结论

对照上一轮交付哈希，本轮 Gemini 更新集中在[历史设计第 6 节](session/2026-11-30-rag-framework-design-history.md)；13 个受检文件中的 11 份源码/配置/测试未变，两个公共组件/模块仍未落地。本轮继续只更新本报告、设计提案及 target 内验证产物。

**主方案方向通过**：先在事务外预计算，再在一个 PostgreSQL 事务中插入 release、写入向量及验证 probe，保留原子回滚并移除事务中的远程模型等待。原 STAGING 清理竞争的前提已经撤掉，`REVIEW-02` 对替代方案不再适用，不再要求租约/attempt 状态机。取消公共 options helper、保持私有分批、透明包装器、单一 DDL 及两样例迁移边界的收敛方向可接受。详细审定见[历史设计第 7 节](session/2026-11-30-rag-framework-design-history.md)。

### 16.2 新增核实问题与本轮补正

| 编号 / 优先级 | 核实结论 | 已写入第 6 节的待实现要求 |
| --- | --- | --- |
| REVIEW-05 / P1（实施前）：事务入口不完整 | 业务外层事务会覆盖所谓“事务外”预计算，默认 TransactionTemplate 加入外层；SUPPORTS 同步作用域也可在无实际事务时保留 JDBC 连接，单查 isActualTransactionActive 会漏检。 | stage/publish/retrieve 在 SQL/模型调用前拒绝已有实际事务或 Spring 同步作用域，由仓库拥有事务；补两类外层调用及线程绑定连接断言。 |
| REVIEW-06 / P2：隔离级别影响并发幂等 | 真实 PG 相同冲突交错在 READ_COMMITTED 下读到获胜指纹，在 REPEATABLE_READ 下得到 40001。 | 显式 READ_COMMITTED 并验收；说明超时/失败与重试，不能把任意数据库默认值等同于幂等保证。 |
| REVIEW-07 / P2：性能/内存上限未获证实 | 911 条写入 <0.2s 没有可核对分项计时；61.44 MB 只是 10,000×1536 个 float 原始元素，尚有正文、元数据、转换与副本。 | 删除毫秒级及硬堆上限保证；分别验证数据库阶段、探针数、锁等待与峰值内存。 |
| REVIEW-01 / P2：历史归因继续待证据 | 未委派 getOptions 的装饰器是已验证失败路径，但没有原始失败脚本/堆栈证明它就是 Gemini 历史故障原因。 | 恢复限定表述；不据此恢复已取消的公共 helper 或全仓迁移。 |

Spring AI 接口核查另补两项实施条件：预计算缓存模型返回已知维度，PgVectorStore builder 显式传维度，避免默认 `embed("Test String")` 引发观测维度回退；批量返回数量必须等于输入数量，不能只检查已有向量的长度。现有私有包装器的 `REVIEW-03` 仍需实际实现及回归后才能关闭。

### 16.3 本轮实际执行与行动日志

1. 读取最新提案、相关延续上下文并对照上轮 SHA；核查本机 Spring AI 2.0.2 / Spring 7.0.10 sources JAR 与 context-rag 引用契约，确认是设计更新，未把验收清单当成已执行。
2. 运行隔离 Spring/JDBC/H2/API 探针：**12 项断言通过**，证明外层事务/同步作用域反例，并验证入口策略、零 SQL 构造、显式维度。探针不调用尚未实现的新仓库。
3. 运行真实专属 PG 双连接冲突探针：**READ_COMMITTED 与 REPEATABLE_READ 两个交错用例均符合预期**；不等于第 6.6 节完整仓库验收。
4. SHA 防并发覆盖后，仅修订两文档的活跃状态/第 6 节并追加本轮结论；执行两文件 encoding_guard、链接、围栏、空白及读回检查，并核对 11 份受检源码/配置/测试未变。行动日志、探针源文件、原始输出及最终校验位于 `target/rag-followup-review-20261130-1796050249352/`。
5. 专属容器 `codex-rag-followup-1796050249352` 已停止并自动删除；未改产品源码，未改用户已有容器，未 commit/push。

本轮没有重跑第 15 节的 345 项相关 Maven 测试或质量工具，也未执行真实 Ollama、固定 timeout 的 A/B、生产规模负载/内存基准或新模块完整验收。`REVIEW-04` 的证据补齐仍待执行；`RAG-NEW-01`–`RAG-NEW-05` 维持关闭。第 15–16.3 节保留当时的设计审核与执行证据，原设计已归档；当前交付范围以第 16.4 节及现行首版方案为准。历史实测不改写为本轮新结果。

### 16.4 按用户要求收敛首版范围（2026-11-30）

现行实施依据改为[首版实施方案](rag-framework-abstraction-design-2026-11-30.md)。原设计及审核全文移至[历史快照](session/2026-11-30-rag-framework-design-history.md)，正文不再并列 STAGING 草案、公共化方案与多轮审核要求。

- 首版保留 `stage / publish / activeVersion / retrieve` 四个操作、一个 PG 实现、三张表；必要领域参数/结果保持类型明确。
- 撤销“先交付公共 DimensionValidatingEmbeddingModel”的前置阶段；改为私有文档/文本两个消费入口校验数量与维度，保留 delegate 的实际内容提取行为。原 REVIEW-03 的通用包装器代理矩阵不再是首版门槛，现有消费行为回归仍须通过。
- `asDocumentRetriever(readerResolver)` 留给样例接线；Reader 沿用现有 tenant/subject 非空白约束，来源 subject=null 的租户公开资料继续保留。暂缓新的匿名入口、多后端 SPI 和 IVFFLAT，只支持 NONE/HNSW。
- 仓库构造不执行 DDL；样例初始化开关显式使用同一份 DDL 渲染结果。解析、分块、身份解析与引用投影留在现有组件/样例，不因抽取增加依赖。
- 事务入口拒绝、READ_COMMITTED、授权过滤、版本不可变、发布 CAS 和原子回滚继续作为必要正确性要求。
- 交付分 A/B/C：先在 MDS 内跑通私有预计算与事务路径；再抽取可选模块并让 MDS 使用；最后迁移 context-rag 验证第二个调用方。每步完成对应回归后再继续。

本次为文档收敛，未修改产品源码、未创建模块或执行上述阶段验收；没有重跑先前 Maven、真实 PG 或真实模型测试。此前第 15–16.3 节的测试结果仍是历史结果，不累计为新方案通过项；历史模型归因和性能证据也不因删减首版范围而视为已补齐。

---

## 17. 首版实现最终复核（2026-12-01，Codex / ub-mode）

> 本节为修复前的历史复核记录，包含当时的 REVIEW-08 红灯及 355 项测试。当前修复状态与新增证据以第 18 节为准。

### 17.1 结论与唯一待修项

本轮复核对象已从方案变为真实实现：[可选共享模块](../agent-platform-knowledge-pgvector/README.md)、[PG 仓库](../agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/PgVectorKnowledgeRepository.java)、[MDS 薄门面](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/PgMdsKnowledgeStore.java)和[context-rag 薄门面](../samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PgKnowledgeLibrary.java)。基线仍为 HEAD `39f02d39c9181d333b7bd0c98d521b6e833e791e` 加当前未提交工作区。第 16.4 节“仅修改文档、模块未创建”是上轮记录，不再描述当前状态。

**结论：首版复杂度已经收敛到合理范围，核心行为回归通过；未发现新增 P0/P1。仍有一处 P2 配置入口校验遗漏，修复前不能称为全部最终验收通过。** 无需恢复公共维度包装器、STAGING/租约、retriever 工厂或多后端 SPI。

| 编号 / 级别 | 复现与影响 | 最小修复及验收 |
| --- | --- | --- |
| **REVIEW-08 / P2：hnswEfSearch 缺少上界校验** | `Options` 仅拒绝负值，`1001` 构造成功；在本轮 PG 17 / pgvector 0.8.1 中，实际 stage 完成 1 次文档与 1 次 probe 模型调用后，`SET LOCAL hnsw.ef_search = 1001` 才报有效范围 `1 .. 1000`。release/vectors 均已回滚，旧 active 不变，但无效配置会浪费模型调用并延迟失败，不符合配置边界预检要求。位置：[Options](../agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/PgVectorKnowledgeRepository.java#L542-L544)。 | 在现有 Options 构造中限制 `0..1000`（0 表示不设置）。补构造边界测试：0、1、1000 接受，-1、1001 拒绝；拒绝发生在 SQL/模型调用前。只改该条件及测试，不引入配置框架或通用校验组件。 |

独立最小失败用例 `HnswEfSearchContractProbe.java` 已编译成功，按预期以断言失败退出 1：`Options accepted hnswEfSearch=1001`。本轮作为复核保留问题，**未修改产品源码或测试来掩盖失败**。此项属于配置有效性缺口，未复现越权、半成品提交或 active 损坏。

### 17.2 已独立确认的实现行为

- **结构与依赖**：接口仍只有 `stage / publish / activeVersion / retrieve` 四个操作；一个 PG 实现、一份 DDL 模板、NONE/HNSW；两个样例保留解析/分块和身份/引用接线。未引入公共维度代理或平台 RAG 依赖。
- **向量消费**：直接调用 delegate 的文档批量入口，MDS 样例已断言自定义内容前缀实际送入模型；批量数量、缺失/null 向量和文档/probe 维度错误在写库前失败，delegate 原始异常保留。默认及尾批、maxChunks 和幂等零模型调用均通过。
- **事务与资源**：普通调用的远程文档、probe、query 计算均无实际事务、无同步作用域、无目标 DataSource 线程绑定资源，独立探针另断言真实未关闭连接数为 0；REQUIRED、SUPPORTS 及单独绑定资源的入口在 SQL/模型前拒绝；数据库阶段显式 READ_COMMITTED。仓库构造无 DataSource 调用，缓存维度显式，缓存缺键立即失败且不回退远程。
- **原子性与并发**：预计算失败不落库；probe 失败及数据库写入失败都同时回滚 release/vectors，旧 active 保留且可重试。同指纹只写一份、异指纹只允许一方成功；首次发布、重复发布、陈旧 CAS 和并发 CAS 结果正确。独立交错还证明：检索选中 v1 后阻塞在 query embedding，另一线程发布 v2，原检索仍固定返回 v1。
- **权限与迁移**：租户/版本与显式分组的公开或本人条件共同生效；跨主体/租户与注入字符测试通过。source 的 subject=null 仍公开，Reader 的 tenant/subject 仍非空。context-rag 引用三字段保留；已有 profile/表列及授权键保持，旧指纹行仍可读、以旧版本号重新 stage 被 immutable 拒绝。没有默认清库或新匿名入口。

### 17.3 本轮测试与质量工具证据

| 实际执行 | 本轮结果与边界 |
| --- | --- |
| Maven 9 项 reactor，JDK 25 + JaCoCo 0.8.14，`verify` | **BUILD SUCCESS**；8 个有测试模块合计 **355 项：353 成功、0 失败、0 错误、2 跳过**。跳过为外部 DOCX/MySQL 条件；共享模块 7 项、MDS 84 项（含上述 2 跳过）、context-rag 23 项。新模块 2 个 PG 测试、MDS 4 个 PG 测试、context-rag 1 个 PG 测试均实际启用。格式检查通过。 |
| MDS 前端 `node --test` | **6/6 通过**。 |
| `FinalReviewProbe.java`，确定性模型 + 专属真实 PG | **20 项边界断言通过**，涵盖真实连接释放、预检零模型、缺失/过多向量、维度、数据库回滚、切版交错、并发 CAS、缓存缺键。另明确观测到 REVIEW-08，不将其写成配置校验通过。 |
| Crapper，真实 JaCoCo 覆盖 | 共享模块与两薄门面的本轮检查最高 **CRAP 8.2**，低于 10；未为分数拆方法。 |
| Dryer，阈值 0.8 | **5 对候选**：3 对四五行的非空校验，2 对门面的 publish/retrieve 转接。逐一审阅后保留：数据类型和独立样例各自的短边界明确；抽取公共工具/基类会增加首版耦合。该结果不是“零重复”，也不涉及重复的发布/授权/事务算法。 |
| Mutator，有界选择关键条件 | 选定 **16 个变异全部编译成功，全部由行为测试检出，0 存活**；隔离编译后每次执行 12 项现有契约/真实 PG 测试。逐项核对为测试失败，未把编译失败当检出。不代表全文件/全仓变异覆盖率 100%；未选择或未覆盖的站点不计通过。 |
| `HnswEfSearchContractProbe.java` | 编译成功、按目标契约**失败退出 1**，作为 REVIEW-08 的独立红灯证据，不计入 Maven 成功数。 |

本轮真实 PG 使用独占容器 `codex-rag-final-1796057564478`，镜像 `pgvector/pgvector:0.8.1-pg17`，仅绑定 loopback 与 tmpfs。为兼容 context-rag 测试固定端口，先确认 55432 未占用再创建；没有复用用户数据库。执行完毕停止并删除该容器。

可复现主套件（先提供隔离测试库 `127.0.0.1:55432/context_rag_test`，测试账号沿用样例；不要指向生产库）：

~~~powershell
. .\scripts\use-jdk25.ps1
$env:KNOWLEDGE_PG_TEST='true'
$env:MDS_KNOWLEDGE_PG_TEST='true'
$env:CONTEXT_RAG_PG_TEST='true'
mvn -B -ntp -pl agent-platform-knowledge-pgvector,samples/mds-assistant,samples/context-rag -am org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent verify org.jacoco:jacoco-maven-plugin:0.8.14:report
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

### 17.4 行动日志、文档同步与剩余边界

1. 读取 ub-mode、编码约定、最新设计与相关 session，保存本轮前快照；通过 CodeGraph 和定向源码读取消费路径及实际调用方。
2. 与上轮文档收敛交付对比，确认新增模块和两门面实现已存在，核对旧列/metadata/profile/引用/配置，区分既有未提交改动。
3. 创建独占 PG；运行完整相关 reactor、前端及 Crapper/Dryer；保存原始 Surefire/覆盖结果摘要。
4. 执行独立并发/资源/回滚探针及配置红灯探针；运行 16 个有界变异并核对编译与断言失败原因。探针最初的换行转义编译错误修正后重跑，不计为实现测试结果。
5. 仅同步本报告、现行设计状态及模块 README 的事务表述；将“零长事务/短事务保证”改为事务外模型计算及阶段原子性，说明 stage 与 publish 独立提交，不承诺固定耗时。执行 UTF-8 encoding_guard、链接/围栏/差异与读回检查；受检产品源码/配置/测试 SHA 保持不变。
6. 清理本轮专属容器与可再生的隔离编译副本；保留原始日志与证据，未 commit/push、未回滚用户/Gemini 的已有工作。

证据目录：`target/rag-final-review-20261201-1796057564478/`，含 `before.json`、`actions.json`、`maven-verify.log`、`test-summary.json`、`frontend-tests.log`、`independent-probe.log`、`hnsw-boundary-red.log/json`、`mutation-summary.json`、`mutator.log`、`crapper.log`、`dryer.log` 和探针源码。这些是本地忽略产物，不假设会随 Git 分发；跨机器复核需重跑。

本轮没有重新执行真实 Ollama/其他远程模型、固定 timeout A/B、业务黄金集、生产规模耗时/内存基准、真实身份联调或 MySQL 测试。REVIEW-04 的历史模型归因和性能证据仍保持限定，不因确定性模型与真实 PG 通过而关闭。**给 Gemini 的剩余任务只有 REVIEW-08 的局部条件与边界回归，然后定向重跑；不再扩展架构。**

## 18. REVIEW-08 修复与交付闭环（2026-12-01，Codex / ub-mode）

### 18.1 修复结果与范围

**REVIEW-08 / P2 已关闭。** 在 [Options](../agent-platform-knowledge-pgvector/src/main/java/quick/start/boot/agentplatform/knowledge/pgvector/PgVectorKnowledgeRepository.java) 构造边界限制 hnswEfSearch 为 **0..1000**：0 保留为不执行 SET LOCAL，1..1000 为有效配置。-1/1001 在仓库构造、SQL 和向量计算前抛出包含字段名的 IllegalArgumentException。范围判断只在 record 内的一个私有方法；没有新增公共 API、配置框架、公共维度包装器或多后端扩展。

[契约测试](../agent-platform-knowledge-pgvector/src/test/java/quick/start/boot/agentplatform/knowledge/pgvector/KnowledgeReleaseRepositoryContractTest.java) 先新增 5 项参数化边界：0、1、1000 接受且保留值，-1、1001 拒绝。修复前运行 10 项契约测试，只有 1001 因未抛异常失败；修改后全部通过。首次命令参数拆分错误另存，不作为 TDD 红灯。独立 HnswEfSearchContractProbe 也由前轮的红灯变为本轮通过，原红灯日志保留。

初次局部条件修改后功能通过，但 JaCoCo 补查发现 Options 紧凑构造器复杂度为 11，而 Crapper 未单列该构造器。将唯一范围判断移入 record 内私有方法后，构造器复杂度/CRAP 降至 9、私有校验为 3；随后重新运行完整 verify 和真实源码变异测试。该局部提取同时满足单一决策位置与严格 CRAP < 10。

### 18.2 本轮质量门禁与实际执行

| 门禁 | 最终结果及适用范围 |
| --- | --- |
| 相关 Maven reactor / 格式 / JaCoCo | JDK 25，9 项 reactor 全部 BUILD SUCCESS；360 项测试：358 成功、0 失败、0 错误、2 跳过。跳过为外部 DOCX/MySQL 条件；共享模块 12 项，MDS 84 项，context-rag 23 项。共享模块 2 个、MDS 4 个、context-rag 1 个真实 PG 测试均实际启用。最终日志为私有校验方法版本，不沿用中间版本结果。 |
| MDS 前端 node --test | 6/6 通过。 |
| Crapper + JaCoCo 补查 | Crapper 已计分方法最高 7.1；对目标源文件全部方法（含 record 构造器）用真实覆盖数据补算同一 CRAP 公式，最高 9，全部严格小于 10。hnswEfSearch 条件 4/4 分支覆盖。 |
| Dryer，阈值 0.8 | 本次受检的单个生产类无重复候选。不是全仓零重复；前轮跨门面的候选与取舍保留在第 17 节。 |
| Mutator，最终真实源码边界行 | 4 个可编译变异（<→<=、0→1、或→且、>→>=）全部被行为测试检出，0 存活。隔离编译真实变异类，每次执行 17 项契约/PG 测试；原始基线 17/17 成功且无跳过。核对失败为合法 0/1000 被错拒或非法值未抛异常，不把编译/环境失败计为检出。 |
| 模块 README 原文示例 | 从 Java 围栏提取原文并编译，外层仅提供 fixture；在隔离真实 PG 执行 stage、publish、activeVersion、retrieve，断言预期来源。配置独立探针同步通过。 |
| 文档与编码 | 同步架构、API 快速开始、RAG 场景、模块 README、现行设计与本报告；对本轮 8 个变更文件执行全局 encoding_guard、相对链接/锚点、围栏、空白和差异检查。 |

Mutator 最初不识别紧凑构造器，曾用临时载体把 4 个变异精确回放到真实生产源码作诊断；最终私有方法已可被工具直接识别，以 mutation-native-summary.json 和最终原生运行日志为准，桥接结果不重复累计。工具复用的旧站点报告同样不计入本次 4 个变异的结果。以上是本次选定条件的验证，不代表全文件/全仓变异覆盖率 100%。

主套件仍使用第 17.3 节命令；先提供隔离 pgvector 测试库再启用三个 PG 环境开关，禁止指向生产库。首次 verify 因新增测试格式失败后，仅对目标模块执行 spring-javaformat:apply，确认只有本轮两个 Java 文件发生变化，再完整重跑成功。

### 18.3 接入文档与行动记录

- [架构](architecture.md)：增加可选共享模块、唯一 DDL、真实四操作、事务外向量计算及阶段独立提交；更正导入发布仍只在样例的旧描述。
- [API 快速开始](api-quickstart.md#可选postgresql-版本化知识发布)：补模块与 runtime PG 驱动依赖、迁移和最小接入顺序；说明可信 Reader、事务入口、旧指纹和配置边界。
- [RAG 场景](scenarios/05-rag-knowledge-qa.md)及[模块 README](../agent-platform-knowledge-pgvector/README.md)：删除不存在的 prepare 入口，使用真实 stage/publish 和四操作示例；保留普通 RAG 可独立使用的接入方式。
- [现行设计](rag-framework-abstraction-design-2026-11-30.md)：关闭 REVIEW-08，更新当前门禁及真实模型/容量证据边界；保留历史交付顺序而不追认历史执行证据。

行动顺序为：读取最新约定与上下文并保存 87 文件基线；增加边界测试并确认目标红灯；最小修复及绿灯；修正本轮格式问题；运行完整回归和工具；补查紧凑构造器遗漏并做局部私有提取；重新执行完整 verify、Crapper/Dryer、原生 Mutator、文档示例与配置探针；同步六份文档并执行编码/链接/差异收尾。详细原因和结果保存在本轮 actions.json。

本轮证据目录：target/rag-hnsw-fix-20261201-1796059191310/，含 before.json、actions.json、red.log、green.log、verify.log、test-summary.json、frontend-tests.log、crapper.log、dryer.log、quality-gate.json、mutator-native.log、mutation-native-summary.json、README/配置探针源码及日志、qa-summary.json 与本轮独立差异。该目录属于本地忽略产物，跨机器需重跑，不假设随 Git 分发。

本轮真实 PG 使用独占容器 codex-rag-hnsw-1796059191310（pgvector/pgvector:0.8.1-pg17，loopback + tmpfs），创建前确认固定端口空闲，没有复用用户数据库；验证结束后停止并确认容器删除。没有替用户提交或推送，也未回滚或覆盖用户/Gemini 既有改动。

**本次局部缺陷与所列质量门禁已闭环。** 仍未执行真实 Ollama/其他远程模型、固定 timeout A/B、业务黄金集、生产规模耗时/内存、真实身份联调或 MySQL 测试；REVIEW-04 的历史模型归因与性能证据继续保留限定，不因本轮确定性模型和真实 PG 通过而关闭。
