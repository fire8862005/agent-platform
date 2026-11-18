# 订票约束提议与字段级澄清

本次重构移除了订票 Agent 调用模型前的关键词预检，也移除了 task-state 的通用关键词意图类。有限词表只能覆盖已想到的句式，无法可靠判断新字段、否定、代词和跨轮语义；自然语言理解交给模型，服务端只相信结构化提议和用户原文证据。

订票模型调用 `amend_booking_constraints` 时提交 `ConstraintProposal`。`fields` 只包含本轮涉及的字段；每个字段有 `status`、`value` 和 `evidence`：`PROVIDED` 表示明确值，`MISSING` 表示缺少值，`AMBIGUOUS` 表示存在多个解释，`UNCHANGED` 表示明确保留。`BookingPatchTool` 从可信 ToolContext 读取原始用户消息，`BookingService` 校验字段白名单、证据是否为原文子串、值类型和订票领域规则。缺失或歧义会返回字段级 `clarification_required`，非法值返回 `rejected`；只有全部字段明确且合法时才转换为现有 `ConstraintPatch`，继续使用补丁审核、冲突检测、版本校验和 CAS。

相对日期由模型结合 `BookingAgent` 提供的当前日期和时区解释，代码不再把“下周五”等词替换成固定日期。服务端仍校验模型提交的 ISO-8601 日期不能早于当前业务日期；离线相对日期数据保留为独立评测材料，不参与线上关键词预检。

验证重点：完整预算/日期提议能提交；目的地、预算缺值由模型提议后分别澄清；多字段歧义合并澄清；原文证据缺失、未知字段和非法值不会写入任务；同步和流式请求仍执行基础请求校验。

## 收尾记录

1. 按“无需兼容旧调用方”的要求，移除 `AgentStreamEvent.Delta` 与默认 SSE payload 保留的旧构造器，现有调用点显式传递内容格式；不再维护隐式默认的旧参数入口。
2. 使用 Corretto 22 执行 `mvn -o -B -ntp -pl agent-platform-web,agent-platform-demo-app -am test`，10 个 reactor 模块共 422 项测试全部通过；订票依赖模块 `verify` 另通过 39 项订票测试及其依赖测试。全仓 14 个模块的 Spring Java Format 校验通过。
3. 对 14 个本轮相关 Java、Markdown 文件运行全局 `encoding_guard --check-question-runs`，全部通过；`node --check` 和 `git diff --check` 通过。
4. 按用户给定目录执行 CRAP 与 Dryer。工具尝试下载 Java Tree-sitter grammar manifest 时连接 GitHub 失败（WinSock 10061），未生成有效指标；不将其报告为通过。
5. task-state 仍提供通用补丁审查和版本控制；具体可修改字段、工具 schema、领域校验和澄清规则由业务 Agent 注册。框架不猜测未声明的业务字段。

## 2026-11-17 确定性日期归一化与通用字段扩展点

1. 确认补丁协议不是按日期、预算或目的地写死：task-state 根据业务注册的字段生成顶层动态 schema，统一处理状态、证据、字段归一化、澄清和补丁审核。未注册字段不会生效；当前协议的值形状仍是字符串标量。
2. 在 `TaskStatePatchProposalValidator.FieldDefinition` 增加可选纯字段归一化器。它属于通用框架扩展点，业务可将已验证字符串规范化为自己的领域值；框架不维护业务关键词或日期语义。
3. booking-agent 的默认日期 normalizer 只接受 ISO-8601，不自行解释自然语言。模型从用户原话提取字段和 `evidence`；业务通过统一字段 normalizer map 定制日期、金额或地点解析，无法唯一解析则澄清。服务端未来日期、金额、地点、冲突和版本校验继续保留。
4. 将 43 条离线相对日期评测集纳入订票测试资源，全部解析通过；订票 reactor 42 项测试、task-state 50 项测试和 demo reactor 422 项测试通过，相关 `verify -DskipTests` 的格式校验和打包通过。
5. 按用户提供的 CRAP/Dryer 运行 `--changed`。两者均因 Tree-sitter grammar manifest 访问 GitHub 被 WinSock 10061 拒绝而未生成有效指标；CRAP 的默认 JaCoCo 覆盖命令也因 Windows 环境找不到命令而失败，不将其记为通过。`encoding_guard --check-question-runs`（本轮 15 个文件）和 `git diff --check` 通过。

## 2026-11-17 通用提议 Schema 与 Ollama 离线评测

1. 复现 Docker `qwen3:1.7b` 的真实订票调用后发现，模型会按动态 Schema 直接生成注册字段，而旧的外层 `fields` 包装导致反序列化失败。已将通用提议 Schema 改为注册字段的顶层属性，订票工具按同一结构解析；字段仍由业务注册，框架没有增加订票字段分支。
2. 对模型格式错误增加结构化 `rejected` 工具结果，并明确要求 `PROVIDED`、`MISSING`、`AMBIGUOUS`、`UNCHANGED` 四种状态；模型不能提供合法结构时不写入任务，也不把异常直接升级为任务状态变更。
3. 使用 Corretto 22 执行 `mvn -o -B -ntp -pl samples/booking-agent -am test`，订票依赖模块 39 项测试全部通过；使用 `mvn -o -B -ntp -pl agent-platform-demo-app -am package -DskipTests` 打包成功。真实隔离服务运行在 `18183`，数据和日志位于 `target/ollama-eval-v3`。
4. `relative-date-eval.json` 的 43 条表达式使用 Docker `qwen3:1.7b`、当前日期 `2026-11-17`、`Asia/Shanghai` 和 `temperature=0` 离线评测，准确 4/43（9.30%）。失败主要是周计算、月边界和“明天/后天”等日期算术；这证明当前小模型不能单独承担可靠日期归一化。端到端“把出发日期改到下周五”也未写入任务，服务端安全校验保持版本 0 不变。
5. 本轮保持职责边界：LLM 负责从自然语言识别字段和意图，业务 Agent 注册字段并决定是否需要澄清，task-state 负责证据、合法值、补丁审核、版本/CAS；日期可靠性若要上线，应增加业务侧确定性日期解析或更强模型，并继续让服务端校验最终日期，不把订票语义写入框架。
6. 格式化后重新运行相关 reactor `verify -DskipTests`，包含 task-state、booking、web 和 demo-app 的格式校验及打包均通过；此前完整 demo reactor 测试 422 项全部通过。对本次 8 个 Java/Markdown 文件重跑 `encoding_guard --check-question-runs`，`node --check` 与 `git diff --check` 通过。CRAP 与 Dryer 已通过各自 Windows 虚拟环境重试，但 Tree-sitter grammar manifest 仍因 GitHub 连接 WinSock 10061 失败，未产生有效质量指标。
