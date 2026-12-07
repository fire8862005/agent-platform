# MDS Planner 真实模型验证（2026-12-02）

本轮共执行 **62 次真实模型测试：40 条固定基线、14 条失败样例复测、8 条补充对照**。结论：现有框架调用与 MDS 业务适配链能够运行，但默认模型 `qwen3:1.7b` 的路由与参数质量存在可复现缺陷，尚不能据此通过功能质量验收。正式审核意见见[设计文档第 24 节](../../../site/content/docs/reference/mds-capabilities.md#%E5%AF%B9%E8%B1%A1%E6%A0%87%E8%AF%86%E4%B8%8E%E8%AF%BB%E5%8F%96%E5%A5%91%E7%BA%A6)。

## 测试边界

- 模型：本机 Ollama 0.20.2 的 `qwen3:1.7b`，digest 见 metadata.json。标签名为 1.7b，Ollama details 报 parameter_size=2.0B、Q4_K_M；本轮未测试 4b 或其他模型。
- 真实路径：生产 `MdsAssistant.mdsPlanner` → `AgentClientFactory/AgentRequestExecutor` → `MdsBusinessQuery.run` → 目录、参数校验、对象解析、查询编排与 `MdsQueries` 适配；仅以 RecordingModel 委派真实 ChatModel 并记录输出，没有伪造规划 JSON。
- MDS：MockRestServiceServer 返回合成最小合法对象或空列表，记录真实适配器请求路径、body 和权限头；没有访问真实 MDS 数据。recipeVersionControl=false。
- 知识问答：仅验证路由；开启时使用 KNOWLEDGE_NO_EVIDENCE 桩，未验真实向量检索或回答质量。没有执行 MaxKey 登录、真实账号权限或浏览器全链路测试。
- 40 条基线及 8 条补充问句均在对应模型调用前固定，由工程侧构造，尚未经业务方标注确认。补充集针对失败诊断，不能当作独立随机样本。
- 生产规划选项不变：temperature=0、禁用 thinking、JSON、num_ctx=8192、num_predict=96、规划超时 90s。复测只在 harness 中调整 HTTP 传输超时；未修改业务或框架源码，也未为提高得分调整提示词。

## 指标与判分

| 批次 | 条数 | 有模型输出 | intent + capability 正确 | 参数正确 | 完整计划正确 | 最终返回类型符合预期 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| baseline | 40 | 39 | 30 | 31 | 26 | 31 |
| recheck（仅基线失败样例） | 14 | 14 | 5 | 6 | 1 | 6 |
| supplemental（诊断对照） | 8 | 8 | 5 | 4 | 2 | 3 |

完整计划判分要求意图、能力及全部非空参数都符合预先固定的 expected；允许可选空字符串与缺省等价。基线为 **26/40（65.0%）**，剔除无模型输出的 1 条传输错误后为 **26/39（66.7%）**。39 条输出均可解析为 JSON，最大 prompt/completion usage 为 2464/30 tokens；这不能单独证明整个 8192 预算在所有输入下安全。

finalPass 只比较最终 capability 或 Notice.code，属于粗粒度观察项，**不可当成功能正确率**。例如 24/48 即使查询了错误对象类型也会返回 object.related；32 虽然因错误类型走到澄清，仍会碰巧符合预期状态码。

基线有输出的 39 条端到端耗时中位数 14909ms、P95 18903ms，受默认传输超时和重试影响。首条 01 在 90559ms 超时；预热并明确配置 4s connect / 85s read / 85s reactive response 后，该条 10898ms 正常返回。复测中位数 11066.5ms、P95 14943ms，补充中位数 11433ms、P95 12090ms，后两批日志未见 ReadTimeoutException。预热与传输配置同时变化，未做冷启动消融；不能将首条超时直接归因于模型语义、框架缺陷或完整 Spring Boot 部署默认行为。

## 关键失败与保护行为

| 样例 | 真实观察 | 判断 |
| --- | --- | --- |
| 23 / 24 / 32，复测再次一致；补充 48 | 中文“机台配方”被映射为 equipment；24/48 发送 EQ01 + Equipment_Report，预期应为 EQ11 + Machine_Recipe_Report | 错对象类型会静默查错领域；格式与白名单校验无法识别语义错配 |
| 47 与 48 对照 | 纯英文 Machine Recipe 正确；增加“机台配方”后仍错为 equipment | 术语映射不稳定，不能靠附上英文括注解决 |
| 07 / 43；42 正确 | 设备列表被当作 assistant.capabilities；更明确“当前账号可见的设备主数据列表”可以命中 | 业务列表与能力发现区分不稳 |
| 17，复测一致 | 设备配方总览被路由 edc.spec.detail，实际适配请求 /api/EQ13/SvcGetObjectInfo | 跨业务域误路由 |
| 44 / 45 | 能力正确，但 EQP01 被改成 ACME_MESA_EQP01，返回 QUERY_CLARIFY、没有 MDS 请求 | 参数抽取违反逐字复制；业务校验成功拦截 |
| 41 / 46 | 明确步骤字段或主数据后仍选 object.related(step) 或 flow.detail | 不能仅将 05 失败解释为原问句模糊；41 甚至按步骤类型查流程标识 |
| 29，复测一致 | “部署逻辑配方”被当作 lrcp.detail，发出只读详情请求 | 未执行写入，但应明确拒绝，不能静默改成读查询 |
| 28 / 40，复测一致 | 模型捏造设备能力，被目录拦为 QUERY_UNSUPPORTED | 白名单守卫有效；规划器仍未正确识别写意图 |
| 30 / 31，复测一致 | 多标识被缩成一个；缺标识时编造 PROD_A.0；均被拦为 QUERY_CLARIFY | 入站校验有效；严格规划仍失败 |
| 38 / 39，复测一致 | EDC 详情被选成公式总览；知识关闭后的术语问题被当作能力发现 | 前者为相近能力边界，需业务确认；后者不符合拒绝预期 |

05“操作和步骤总览”以及 38“当前量测项配置”有相邻能力覆盖范围重叠，保留原 expected 与分数并标注该限制，未事后修改答案提高分数。I03 等明确问题独立于这两条的标注争议。

## 证据文件与重放

- `cases.json` / `recheck-cases.json` / `supplemental-cases.json`：固定输入与预期；后两者不覆盖基线。
- `results*.jsonl`：逐条原始模型 JSON、预期、耗时、usage、实际适配请求、最终结果和逐项判分。
- `summary*.json`：harness 原始汇总；其中 results 的绝对路径指向首次运行临时目录。
- `metadata.json`：模型、运行边界、源码与证据哈希、各批次统计及原始日志哈希。
- `LivePlannerProbe-baseline.java.txt`：原始默认传输 harness；`LivePlannerProbe.java`：明确传输超时、支持独立输出后缀的复测 harness。
- `replay.ps1`：重放至样例 target/live-model-replay，不覆盖此处历史证据；请确认本地模型服务已运行且安装了相同 digest。

在仓库根目录先使用 JDK 25 执行 `mvn -B -ntp -o -pl samples/mds-assistant -am test` 生成测试类路径（离线模式要求本机依赖齐全），再执行：

~~~powershell
& ./docs/validation/mds-planner-live-2026-12-02/replay.ps1 -Mode recheck -JavaHome 'C:/Users/roggie/.jdks/temurin-25.0.4.1'
# -Mode baseline 或 supplemental 可重放对应批次；-Model 可选，但不应把不同模型结果混入本次分数。
~~~

Java harness 退出 2 表示至少一个用例未达到 expected，0 表示全符合；PowerShell 包装与执行环境可能以非零状态转报，须同时查看 summary 与逐条结果。重放不自动启动服务或下载模型。

## 操作记录

1. 读取最新审核记录、项目状态与 ub-mode / codegraph / cn-repo-guardrails；以 CodeGraph 核对生产调用入口。
2. 发现本地 Ollama 容器原本停止，启动已有容器，复用已安装模型；没有下载模型。
3. 固定 40 条基线并连接真实 Ollama，记录生产规划链与合成 MDS 适配结果。
4. 保存原始失败；仅调整测试传输超时，复测 14 条，再执行 8 条预先固定的诊断对照。
5. 核验 6 个关键源码 / 配置哈希未变化；期间仓库存在其他协作者提交，本轮未提交或改写其内容。
6. 完成全部 62 条后停止 Ollama，恢复容器原停止状态。追加设计第 24 节并保存上述证据。encoding_guard 检查 11 个文本文件通过；3 个 JSONL 与 1 个 PS1 因扩展名被跳过，已另对全部证据执行严格 UTF-8 解码、NUL 检查，并对 PS1 执行 PowerShell AST 语法检查。
