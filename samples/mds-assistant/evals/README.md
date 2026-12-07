# MDS 规划器语义评测

本目录独立于代码单元测试。生产转换器和评分器共用 src/main/resources/mds-proposal-schema.json；两者都拒绝重复键、缺字段、未知字段、隐式类型转换与尾随 JSON。src/test/resources/mds-proposal-invalid.json 是共用的 21 项原始 JSON 反例，可用 python -m unittest discover -s samples/mds-assistant/evals -p test_protocol.py 验证评分器边界。proposals.jsonl 的 32 项样本覆盖能力区分、对象类型、否定、忽略、格式修饰、历史指代、目标优先级、缺参、写操作与范围。当前策略不开放无界全局查询，全局请求的模型预期是 CLARIFY；代码仍会拒绝实际返回的 GLOBAL 提案。

先显式运行模板导出步骤（普通单元测试不会写盘），导出真实生产配置组装的 system 和完整目录（包含结构化输出说明）：

~~~powershell
mvn -o -pl samples/mds-assistant -am test '-Dtest=MdsPlannerFixtureExportTest' '-Dmds.export-planner-fixture=true' '-Dsurefire.failIfNoSpecifiedTests=false'
python samples/mds-assistant/evals/evaluate.py --validate-only
python samples/mds-assistant/evals/evaluate.py --model qwen3:1.7b
~~~

Java 构建需要仓库要求的 JDK 25。运行模型前确认本地 Ollama 已加载目标版本；runner 只调用指定 Ollama，不调用 MDS 或会话签发接口。默认输入是 target/mds-proposal-eval/planner-fixture.json，默认报告写入 sample 的 target/mds-proposal-eval/report.json；任何输出路径都解析并限制在本样例 target 内，不能写数据仓。

--predictions 可读取外部保存的 JSONL，每行包含 id 和 proposal，报告标记为 offline；缺失、重复、未知结构与解析失败均算失败，不能当作真实模型运行。--validate-only 仅校验样本格式，明确输出 model_evaluated=false。

请求与报告复用同一固定推理选项：temperature=0、num_ctx=8192、num_predict=384、num_thread=4，每项 HTTP 超时保持 120 秒，与开发实例线程预算一致；不会因评测失败自动放宽超时或修改执行边界。报告记录模型、输入指纹、固定推理选项、原始输出与逐项差异。reason 文案可变化，但 CLARIFY 必须给出非空澄清内容。执行语义以模型评测结果为准：原文引用位置即使存在，也不能证明模型理解了否定/转折。历史模型报告与本轮扩展目录报告分别留存；当前 22 项目录的真实结果见下节，不能把 validate-only 或 offline 当作真实模型正确率。后续按业务需求扩充样本分布并人工复核澄清质量。

## Route / Machine Recipe 扩展语义样本

route-recipe-proposals.jsonl 新增 12 项，覆盖两种单项、与既有组合的区别、否定、格式、历史指代、缺版本/命名空间和多目标澄清；这些是模型评测，不是代码的自然语言词法规则。原 proposals.jsonl / business-proposals.jsonl 均保持 32 项不改写。扩展目录为 22 项，须重新显式导出 fixture；将业务 32 项与新增 12 项合并到 target 的独立 JSONL 后，以 --cases 指定，共 44 项。验证样本格式不算模型评测通过。扩展基线 qwen3:8b 总体 36/44（81.82%）、协议 44/44；原业务 29/32，新增 7/12（58.33%），后者未达 80% 参考线。仅对两项请求超时在同模型/fixture/选项下补跑一次，首轮与补跑报告、双次结果和 8 项语义失败全部保留，不重试语义失败。新旧目录报告与指纹分别留存，见[本轮验证](../../../docs/validation/mds-route-recipe-2026-12-06/README.md)。

## Prompt / 目录文字对照（2026-12-06）

按同一 `qwen3:8b` digest、44 项冻结样本及固定推理选项，只调整 system Prompt 和四项能力的描述/参数文字。候选只对两项传输超时各补跑一次，最终 **20/44（45.45%）**、协议 **44/44**、无残余请求错误；原业务 **15/32**，新增 **5/12（41.67%）**。基线原先通过的样本有 **17 项回退**，仅 `route-recipe-multiple` 改善，未过“保持 36 项既有通过 + 新增至少 10/12”的冻结门槛，已按修改前指纹精确回撤两份生产文件。当前仍以扩展基线 36/44、7/12 作为现行结果。

候选最终 20 项存在 `page` 差异，其中 16 项只差该字段；删除固定 JSON 示例时，没有另行明确当前业务提案的 `page=null` 约束。这是后续应先单独验证的输入契约缺口；本轮 Prompt 与目录同时改变，不能单独归因，也没有删除分页错误后重计分。原始输出、双次传输结果、回退清单、代码回归、质量工具限制及行动日志见[语义对照实验](../../../docs/validation/mds-planner-semantics-ab-2026-12-06/README.md)。不以修改样本预期、语义重试或自然语言关键词规则修饰分数。

## 真实身份与会话开发联调

`identity-probe.mjs` 独立于 32 项模型语义评分，调用真实 Web、MaxKey/OIDC 与 MDS；只用于隔离的本地测试实例。读取现有 `target/stage0-fixtures-20261204/fixture-private.json` 测试身份，运行前由本地启动脚本准备独立数据库与计数代理（loopback `18084`），不分发凭据或自动配置账号权限。

显式设置 `MDS_IDENTITY_RUN` 为本样例 `target` 内的独立运行目录，从仓库根执行：

~~~powershell
node --test samples/mds-assistant/evals/identity-assertions.test.mjs
node samples/mds-assistant/evals/identity-probe.mjs setup
node samples/mds-assistant/evals/identity-probe.mjs preflight
node samples/mds-assistant/evals/identity-probe.mjs namespace
node samples/mds-assistant/evals/identity-probe.mjs phase1
# 停止该测试实例；仅在 Web 授予 B 两项能力，保留 MDS ACL 与同一测试库，再启动。
node samples/mds-assistant/evals/identity-probe.mjs phase2
# 再重启同一测试实例与数据库。
node samples/mds-assistant/evals/identity-probe.mjs phase3
~~~

各阶段应顺序执行且只运行一次。`setup` 假定独立空库；`phase2`/`phase3` 会清空这些测试主体在该库的会话和注销测试登录，禁止指向日常使用实例。报告逐项留存失败，存在失败检查时返回非零退出码；仍应核对各阶段完整执行及逐项结果。B 的流程组合第二步按当前 ACL 预期拒绝且不保存历史；清空 A 时显式保留 B 的两个测试会话，比较 B/C 的完整会话 ID 与历史摘要，拒绝固定其他主体会话总数。

模型预热只用于区分 CPU 冷启动与有状态执行，不计入语义分数，不增加 Web 执行预算。本轮结果与旧失败证据见[开发验证记录](../../../docs/validation/mds-development-2026-12-06/README.md)。
