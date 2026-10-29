# 执行证据核心

只包含 `EvidenceRecord`、`ToolEvidence`、`RetrievalSource` 和 `EvidenceTrace`，不依赖 Spring AI，也不定义用户、权限、租户或工具注册协议。

轨迹按请求创建，线程安全地收集工具结果和检索来源。工具结果与检索来源是不同的记录类型；`SUCCEEDED` 仅代表对应操作正常结束，不能替代业务成功判断、来源真实性或模型事实核验。检索来源由业务 Advisor 或检索器适配器显式写入，默认只记录来源标识和脱敏 metadata，不要求保存正文。
