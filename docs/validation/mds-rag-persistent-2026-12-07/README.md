# MDS 持久化 RAG 开发验证（2026-12-07）

> 历史验证记录：下文的独立知识库 PG、H2 路径与容器状态属于单库迁移前。当前运行已切换到公共 PostgreSQL 的 `quick_ai_local`，会话、审计和 RAG 以 schema 区分；现行结果见[单库迁移验收](../pg-convergence-2026-12-07/README.md)。

用户提供的 DOCX 已导入并发布到独立 PostgreSQL/pgvector 命名卷，当前版本包含 **926 个切片**。MDS 复用框架的 KnowledgeReleaseRepository、身份过滤检索、引用校验和公开来源投影；没有新增按问题关键词分流或伪造回答。持久化接入属于[场景 05](../../../site/content/docs/scenarios/05-rag-knowledge-qa.md)，真实模型问答与持久化分别记录结果。

## 已确认的结果

- 来源文件指纹、当前版本和 embedding profile 见 [checks.json](checks.json)。资料正文不进入 Git；现行解析器处理正文和表格，不识别图片、流程图语义。
- PostgreSQL 容器已真实重建，容器 ID 改变，命名卷、有效版本、926 个切片和 profile 保持一致，见 [persistence-check.json](persistence-check.json)。没有删除资料卷。
- 常规启动不传 DOCX 路径，不再重新导入；知识数据与会话、审计数据均保留在原有持久存储。
- 场景 05 离线回归 **92 项、17 套件全部通过**，见 [scenario05-result.json](scenario05-result.json)。
- 共享契约及 MDS 定向验证 **36 项全部通过**，其中真实 PostgreSQL 两套件共 **7 项**，见 [persistent-verify.log](persistent-verify.log)。与 92 项存在重叠，不能相加为独立测试数；PG 测试使用独立 mds_knowledge_test，资料库为 mds_knowledge。
- 场景 runner 自测 26 项通过；变异检出 2/2，无幸存；CRAP 最大 4，新增 bootstrap 指令覆盖率 100%；dryer 阈值 0.8 未发现候选。变异工具没有在 bootstrap 中发现运算符，不能声称自动变异充分覆盖该方法。对应原始记录见本目录日志。
- 本轮 Java 文件定向格式检查通过，见 [format-validate.log](format-validate.log)。完整模块 verify 在测试及打包之后被 18 个本轮未改文件的已有格式差异阻断，不能报告完整 verify 全绿。

## 实机模型状态

8B 成功加载过，实测为纯 CPU 推理，两次完整 Planner 请求超过 90 秒；没有据此认定机器无法启动 8B，也没有将失败计为 RAG 通过。按用户要求，本地私有运行配置改用 qwen3:1.7b，embedding 仍是 qwen3-embedding:0.6b，未更改已有 1024 维知识向量。

诊断代理只记录模型、选项、消息长度、提案结构和计时，不记录提示词、资料正文、账号凭据或答案正文。1.7B 在旧 4 线程配置下：首次请求约 134.8 秒，其中 4203 个提示 token 的处理约 118.6 秒，生成约 9 秒；同一输入预热后约 10 秒。预热结果仍被提案协议校验拒绝，不能用延迟恢复替代问答成功。自动线程选择仅给出 2 线程；按主机 8 个物理核心显式配置 8 线程也未达到 90 秒预算，实验已停止，最终恢复原 4 线程设置。没有将线程调整报告为性能修复，应用代码和默认配置均未因此变化。

最终运行配置为 qwen3:1.7b、原 4 线程、直连 11434；诊断代理已停止，8095 服务健康。独立短提示词模型探针 6.2 秒正常返回，见 [model-smoke.json](model-smoke.json)；该探针仅证明模型可用，不是完整目录规划或 RAG 通过。参数与计时见 [model-metadata.jsonl](model-metadata.jsonl)。

逐次登录、SSE、路由与失败结果见 [web-acceptance.json](web-acceptance.json)。历史失败均保留；未取得成功的真实问答前，不报告完整 Planner → 授权检索 → 生成 → 引用 → 历史链路通过。真实问题集质量、实机问答后重启恢复和真实无证据拒答仍须以实际结果关闭。

## 本地复现

复制并填写 [knowledge.properties.example](../../../samples/mds-assistant/knowledge.properties.example) 到被 Git 忽略的 .local/mds-rag/knowledge.properties。业务权限、认证和已有数据库配置独立保存在私有 application.properties；不自动创建账号或授予业务能力。

常规启动：

~~~powershell
.\scripts\start-mds-rag.ps1 -ApplicationConfigPath .local/mds-rag/application.properties
~~~

首次构建使用 -Build，显式导入使用 -DocPath；版本更新同时配置 expected-version 做 CAS，避免覆盖其他发布者。脚本及配置说明见 [MDS 能力指南](../../../site/content/docs/reference/mds-capabilities.md)。不要运行 docker compose down -v 或将集成测试指向资料库。

[verify-web.mjs](verify-web.mjs) 使用既有真实 MaxKey/OIDC 测试账号，原始会话和 SSE 只写私有目录；公开报告仅保留状态、计数和摘要。after-restart 必须以上一次成功的真实问答为前置，不能以空会话存在替代成功历史持久化。

开发以外的资料访问范围、负责人、版本更新与撤回政策，以及业务黄金问题集评分，仍见 [todo.md](../../todo.md)。

本轮操作与原因见 [actions.json](actions.json)，交付检查范围与结果见 [handoff-checks.json](handoff-checks.json)。没有提交或推送，保留仓库已有未提交改动。
