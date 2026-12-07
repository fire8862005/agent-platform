# 语义边界收敛行动日志

- 2026-12-07：继承静态审查结论，读取协作规则和现行会话记录；保存本轮生产文件基线，避免混入已有改动。
- 执行顺序：行为测试红灯 → 现有契约/可信上下文/向量检索/稳定错误码收敛 → 回归与质量检查 → 更新说明。

- 首批红灯：TaskStatePatchToolSupportTest 复现缺少 EVIDENCE_NOT_FOUND；DemoProfilesTest/BookingSseEventMapperTest 共 4 项失败，覆盖前缀覆盖可信组、双 profile 冲突与错误文案误判。
- 第二批红灯：Prepared 的权限受词匹配支配；RAG 未注册真实检索器；MDS 实际模型 Prompt 携带未授权目录外的平行业务示例。
- 修复：复用 byContext；从可信准备参数过滤资料及工具；原生 SimpleVectorStore + VectorStoreDocumentRetriever 延迟初始化；校验源头生成 RejectionCode 并透传；删去 MDS Prompt 平行映射及具体业务示例。
- 定向回归 green-focused.log 全部通过；扩展畸形 JSON、拒绝码/文案一致性构造边界测试，再执行成组覆盖率回归。

- 成组回归：179 套件，2445 项执行通过、18 项环境条件跳过。九场景首验 Maven 成功但场景 05 因 ContextRagApplicationTest 混有真实 PG 条件测试被严格门槛拒绝（757 含 1 跳过），未把它算通过。将原测试/环境门槛迁到独立 ContextRagApplicationPgTest，离线清单不再混算外部环境项目；历史验收记录保持原样。

- 最终覆盖率刷新：7 套件48项通过；九场景最终9/9通过，去重756项（746 Java+10 Node），0跳过。场景验收器自身26项通过。
- 质量：本轮8个生产文件CRAP最高8，Dryer 0.8无重复候选；Mutator选择9个条件变异全部检出，补充9个跨层语义变异全部检出。25次隔离编译全部成功，7次基线通过，18次真实测试失败检出，排除编译失败假检出。
- 保存独立补丁、文件哈希与分类结论；按本轮范围执行全局encoding_guard、Markdown链接与diff空白检查。运行中的服务/数据库/模型与公共Compose均未变动。
