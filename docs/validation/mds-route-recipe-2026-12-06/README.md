# Route / Machine Recipe 第一批实现与验证（2026-12-06）

本目录接续第一批代码实现，独立记录 runner 修复、当前 22 项目录回归、模型评测及文档检查；不把历史 20 项目录的 28/32 或身份联调 39/39 当作新增能力已通过。唯一任务状态见 [TODO](../../todo.md#mds-单项与固定组合扩展)。

## 能力与边界

- 新增 `route.detail` 与 `recipe.detail`，业务目录由 20 项扩至 **22 项（14 单项、7 固定组合、1 横向查询）**；复用现有 Schema、领域格式、授权和延迟凭据机制，无新公共抽象、自然语言关键词兜底或自动 MCP 扩量。22 项指业务目录，不计独立的 `assistant.capabilities` 发现项；本轮 fixture 渲染二者共 23 项。
- Route 只投影操作及默认配方 / EDC 引用，不追查关联对象。Machine Recipe 核对命名空间、ID 和版本，只公开白名单字段，过滤配方文件路径、用户组和原始 DTO。两项各一次下游调用，不扩大查询范围。
- 子表仅展示前 50 条并保留总数与截断提示；缺失、null 与空集合如实为空，畸形子表、身份不匹配、权限和业务错误失败关闭。只有精确的对象不存在响应可返回空结果。
- 契约与行为入口：[能力指南](../../../site/content/docs/reference/mds-capabilities.md#route-与-machine-recipe-定向详情2026-12-06)、[新增行为测试](../../../samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsObjectDetailsTest.java)、[语义样本说明](../../../site/content/docs/samples/mds-assistant-evals.md#route--machine-recipe-扩展语义样本)。

## 代码与回归

| 检查 | 结果与证据边界 |
| --- | --- |
| runner 红绿回归 | 先复现 `num_thread` 缺失导致的 KeyError；统一请求与报告的推理选项后，Python **4/4** 通过（含报告一致性新测试）。 |
| 当前完整 Maven 回归 | JDK 25；`mvn -o -pl samples/mds-assistant -am test` 成功，MDS 样例 **184 通过、7 条件跳过、0 失败/错误**。依赖模块也按同一命令运行，不与 MDS 计数混加。 |
| 新能力行为覆盖 | 当前重跑中 `MdsObjectDetailsTest` **26/26**，含授权/Schema/领域拒绝前零凭据与零 HTTP、副作用边界、全局拒绝、精确对象与投影检查。 |
| runner 定向变异 | [2/2 选定变异被检出](runner-mutations.json)，分别移除请求线程预算、让报告选项漂移；隔离执行，不修改生产源文件。 |
| 前一实现阶段的指标回归 | **91/91**；原日志保留在 `samples/mds-assistant/target/route-recipe-20261206/final-targeted.log`，不冒充本次单独重跑。 |
| 前一实现阶段的关键分支变异 | 选定 **4/4** 被检出，只覆盖集合/配方身份相关选择分支，不代表穷尽变异；原 `mutator.log` 保留。 |

固定推理选项为 `temperature=0`、`num_ctx=8192`、`num_predict=384`、`num_thread=4`；请求超时仍为 **120 秒**，没有因评测失败修改 Web 执行预算。模型请求与报告共享同一 `MODEL_OPTIONS` 定义。运行产物只写本样例 `target/route-recipe-closeout-20261206/`，未触碰只读数据仓。

## 当前 22 项目录模型评测

本轮真实 Ollama `qwen3:8b`，同一 22 项生产目录、同一冻结预期和固定选项：

| 范围 | 语义通过 | 严格六字段协议 | 判断 |
| --- | --- | --- | --- |
| 全部样本 | **36/44（81.82%）** | **44/44** | 总体达到 80% 参考线，不代表新增能力均已可用 |
| 原业务样本 | **29/32（90.63%）** | 32/32 | 与历史 20 项目录的 28/32 分别留存，不能拼接 |
| Route / Recipe 新样本 | **7/12（58.33%）** | 12/12 | **未达到 80% 参考线，第一批语义质量尚未收口** |

[首轮 44 项原报告](model-report.json)为 34 项通过、8 项语义失败和 2 项请求超时；只对 `business-equipment` / `business-flow-steps` 两项传输失败按原选项补跑一次，[补跑原报告](model-transport-retry.json)为 2/2 通过。[最终逐项报告](model-final-report.json)显式标记为 `model_with_transport_retry`，保留这两项的双次结果及源报告指纹；**没有重试语义失败、挑选语义结果、改写样本或混用旧候选构建**。补跑后请求错误为 0。补跑脚本仅在独立 target 工作区运行，没有新增生产重试机制。

保留 8 项语义失败：

- 原业务 3 项：`business-missing-version`、`business-multiple`、`business-ambiguous`，分别是缺版本和多个/含糊目标没有正确澄清。
- 新能力 5 项：`route-format` 错选 `cpo.flow.detail`；`recipe-plain` 错选 `equipment.recipe.overview`；`route-no-version` 与 `recipe-version-without-namespace` 未澄清缺参；`route-recipe-multiple` 从多个目标中擅自选择一个。

这些是模型理解失败，不加自然语言关键词兜底。非法领域标识仍由代码在凭据与业务调用前拒绝，但代码校验不能替代语义正确性；合法但错选的能力也不能靠协议合规率证明理解正确。

[生产 fixture](planner-fixture.json) SHA-256：`d8e7dc1cd150698b62a8f8a3c77dd7575029c4326e754458add90ef01c245df8`；44 项数据集 SHA-256：`45a1861efe19345cac6b7290c4fe71f9d1eced6c3c69c250e419fdb239e24cb8`。模型 digest：`500a1f067a9f782620b40bee6f7b0c89e17ae61f686b92c24933e4ca4b2b8b41`，两份源数据分别为 [32 项业务样本](../../../samples/mds-assistant/evals/business-proposals.jsonl)与 [12 项新增样本](../../../samples/mds-assistant/evals/route-recipe-proposals.jsonl)。

首次因连续超时中断的[原记录](model-interrupted.json)原样保留、不计准确率。生产 Prompt / 完整目录 fixture 由显式 Java 导出步骤重新产生；原 32 项业务样本与新增 12 项均不改写预期。模型只调用本地 Ollama，零 MDS 请求、零业务凭据签发。

## 真实身份与未完成项

[真实 ACL 记录](live-acl.json)是前一实现阶段的**底层 MDS 端点** A/B 对照，不是完整 Web/模型闭环：两种身份 × 两种对象均 HTTP/MDS 403；临时会话均已撤销，没有修改 ACL 或借用管理员凭据。

**真实成功读取仍未验证**，需要具备既有读取权限的测试身份；模拟 HTTP 的成功投影不替代此证据。新增 12 项语义分组也未达参考线，因此 TODO 第一批总体门槛保持未完成，不能称为全量实机或语义通过。MCP 暴露集保持既有两项且默认关闭，本轮未重跑完整 Stage 0 实机清单。

## 验证索引

- [模型评分与来源一致性复核](model-consistency.json)：独立重算 44 项评分，核对冻结数据、22 项业务目录及源报告指纹。
- [操作与本轮修改指纹](action-log.json)：区分本轮修改与此前已有改动，核对 ACL / 中断证据原样保留。
- [检查汇总](checks.json)：命令、逐类结果、输入指纹及本轮修改范围。
- [全文本地链接与锚点](links.json)：覆盖本批相关 14 份现役 Markdown 全文；排除代码块和外部 URL，不递归检查目标出链。未纳入与本批无关的历史路由复审与 RAG 差距长文；不将其历史旧代码路径视为本批已修复。
- [编码检查](encoding-explicit.json)：全局 `encoding_guard --check-question-runs`，并以同一 `inspect_file` 引擎覆盖本轮全部文件（含被 CLI 扩展名过滤的日志）。
- [差异检查](diff-check.log)：`git diff --check`，不提交、不推送、不部署。
