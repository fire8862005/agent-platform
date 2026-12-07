# MDS 1.7B 规划与持久 RAG 链路修复（2026-12-07）

> 历史验证记录：下文的独立知识库 PG、H2 路径与容器状态属于单库迁移前。当前运行已切换到公共 PostgreSQL 的 `quick_ai_local`，会话、审计和 RAG 以 schema 区分；现行结果见[单库迁移验收](../pg-convergence-2026-12-07/README.md)。

## 结论与范围

本轮修复本机 `1.7B` Planner 超时、混合意图提案，以及真实无依据回答被保存成成功历史的问题。最终运行服务为 `qwen3:1.7b`，CPU、4 线程，Web `http://127.0.0.1:8095`。真实 OIDC 登录、PG 授权检索、带引用的回答、SSE、成功历史、应用重启恢复、无依据拒答和匿名拒绝均已验证。

这是开发链路的小样本验证，不是完整业务问题集、语义正确率、负载或其他模型的验收。8B 能加载，先前观测不能证明机器无法启动 8B；按用户要求使用原来可用的 1.7B。本轮没有扩大 MDS 或资料权限，也没有重新导入原 DOCX。

## 持久化在哪里

配置位于 [compose.knowledge.yml](../../../samples/mds-assistant/compose.knowledge.yml)：命名卷 `knowledge-data` 挂载到 `/var/lib/postgresql/data`，实际卷为 `agent-platform-mds-rag_knowledge-data`。发布版本仍为 `mes-sdd-v2.4-20261207`，926 个切片，embedding profile 为 `qwen3-embedding:0.6b:1024`；见[只读元数据](persistence-metadata.json)。此前容器重建验证保留在[原记录](../mds-rag-persistent-2026-12-07/README.md)。

Compose 管理知识库数据库；应用的会话和审计继续使用原外部配置中的绝对 H2 文件路径。本轮验证的是应用重启后这些文件和知识库仍可用，未将会话/审计迁入 Compose。

## 原因与修复

1. 旧请求向只授权两项业务能力的账号注入全部 41 项业务目录，CPU 冷预填充耗时很长。现在每请求使用“原渲染白名单 ∩ 服务端可信账号授权”的完整目录；空授权默认拒绝业务查询，启用的知识问答仍走可信 Reader。没有关键词候选筛选、静默截断或共享可变目录，执行前授权仍在凭据签发之前。
2. 旧 Ollama JSON mode 只保证 JSON，模型把 discovery、equipment 参数和 TARGETED 范围混在同一提案。现在原生生成和服务端转换使用同一份按 intent 区分的 oneOf Schema，不补字段、不修复非法模型输出，不延长原 90 秒 Planner 预算。
3. 真实无关问题曾召回泛化的文档标题；模型说“资料未说明”并引用该标题，原先被当作成功。现在知识回答也有显式 GROUNDED / NO_EVIDENCE 协议。无依据状态返回通知且不写成功历史；有依据分支仍独立核验引用。两份领域协议复用 MdsJsonProtocol，不靠回答措辞、固定标题或降低阈值做判断。

统一的 41 项业务契约保持完整；本轮不改变框架公共 API、MCP 两项暴露范围、资料 ACL、CAS 发布协议或数据库结构。

## 验证证据

- 红灯：`target/mds-rag-repair-2026-12-07/red-model-refusal.log` 证明新增拒答测试在修复前失败；更早的授权目录/混合协议红灯同目录保留。
- 最终完整 Maven reactor：1,912 项、零失败/错误、10 项条件跳过；其中 MDS 为 1,614 项、8 项跳过。覆盖率报告在本轮重新生成，日志为 `full-regression-with-refusal.log`。
- 独立真实 PG：共享仓库 2 项 + MDS 5 项，全部通过，使用 `mds_knowledge_test` / 64 维，不将测试指向 1,024 维资料库。日志为 `postgres-tests-final.log`。
- 最终 Web：正常完整问答 38,297 ms，应用重启后恢复历史并再次问答 31,741 ms；无依据拒答 34,253 ms，历史为 0。记录见 [web-acceptance.json](web-acceptance.json)。其中首次 refusal=false 是修复前的真实失败，已保留；最终成功是后续同名 phase 的记录。
- 原始单次 Planner 对照为 131,266 ms / 4,203 prompt tokens，对比可信目录 + 原生 Schema 的 23,292 ms / 840 tokens，见[脱敏指标](planner-probe-metrics.json)。这不是严格控制冷缓存的性能测试，也不能当作完整 RAG 问答耗时。
- 范围、原白名单交集、跨请求隔离、空授权知识路径、执行前拒绝、引用伪造/遗漏、模型显式拒答、畸形 JSON 均有行为回归。真实 Web 问题仅验证设备分类相关资料和一个无依据问题；标题路径相似、引用编号有效不等于语义覆盖完整。

## 复验入口

从仓库根目录使用原私有配置启动，不传 DOCX：

```powershell
.\scripts\start-mds-rag.ps1 -ApplicationConfigPath .local/mds-rag/application.properties
```

Web 使用[既有真实身份验证脚本](../mds-rag-persistent-2026-12-07/verify-web.mjs)：依次运行正常 phase、重启应用后精确使用 `after-restart`、再用 `refusal`；私有 fixture、cookies、CSRF、原始 SSE/回答都留在 `.local/` 或原私有夹具目录，公共报告只保存状态、计时、引用数和摘要。不要输出凭据，不执行 `down -v`。

完整回归：

```powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl samples/mds-assistant -am org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report '-Dspring-javaformat.skip=true'
```

格式验证限定本轮 Java 文件。质量/编码检查结果与既有重复代码的范围说明见[检查清单](checks.json)，行动及理由见[行动记录](actions.json)。不在本轮对其他未提交文件执行全仓格式化。

## 保留边界

- 结构化 NO_EVIDENCE 仍依赖模型对资料相关性的判断，不能证明不会出现语义误判。需要真实业务问题集和标注来源继续评测召回、事实支持与拒答准确性。
- DOCX 图片与流程图仍不参与检索；资料更新/撤回、其他环境的访问批准和容量边界继续留在 [todo](../../todo.md)。
- 仓库存在大量任务前未提交改动。本轮保留它们，未自动提交、推送或清理工作区。
