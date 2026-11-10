# 来源机制四项判断复核（2026-11-10）

## 结论

用户要求按 ub-mode 判断前次提出的四点是否为问题，有实际问题再修复。逐项核对后，未确认这四点存在违反当前契约的运行时缺陷；前次将设计限制和接入风险统一列为框架问题，定性过重。

| 前次判断 | 本轮依据与处理 |
| --- | --- |
| 严格策略粒度粗 | 实现及 README 明确只检查成功来源存在性，EvidencePolicy 可扩展领域判断；不新增通用事实核验器。类注释误写成必须来自工具，实际也接受检索来源，已修正注释。 |
| 默认正常返回记为成功 | ToolResultPolicy.DEFAULT 明确不解释业务协议，已有 SPI、装配和行为测试；不在框架猜测 code/status 等业务字段。 |
| 来源记录可能包含敏感数据 | 确认参数与成功结果可进入 Answer/SSE，但没有发现本次所查路径泄露了工具上下文或应被隐藏的实际业务数据。属于接入边界，补充文档说明成功结果、已有证据与错误文案的不同处理责任，不新增字段猜测或自动脱敏策略。 |
| 快照不是深度不可变 | snapshot 复制列表，记录内对象不深复制；CODE_REVIEW 已明确该边界，框架不承诺不可篡改审计。补充面向接入者的说明，不改变 Object 类型契约或引入通用深复制。 |

## 操作日志

1. 读取 ub-mode、cn-repo-guardrails、最新相关 session 和扩展边界文档，检查 Git 状态、最近提交与 remote。原有未跟踪 `.codegraph/` 和 `target-platform-install.log` 保持不变。
2. 按 CodeGraph 规则查询来源策略、回调、结果策略与记录形状；对提示待同步及未展示的文件定向读取，核对现有测试和默认 SSE mapper。
3. 确认 Maven 默认 JDK 为 17，命令内切换 JDK 22。首次测试命令因 PowerShell 拆分未加引号的 Maven 属性失败，未进入测试；修正参数引号后重跑，不将命令错误算作缺陷复现。
4. 执行 EvidencePolicyTest、ToolResultPolicyTest、EvidenceToolCallbackTest、AgentFlowTest，验证来源分类、严格门禁、业务失败扩展、原生回调契约、同步/流式交付和错误路径。
5. 修正 StrictEvidencePolicy 的错误注释，在扩展文档说明来源门禁、敏感结果交付与浅快照边界。没有修改可执行语句，不为文字修正编写不能验证文字准确性的运行时测试。

## 验证

- JDK 22 下定向 reactor 测试共 **54 项通过**：EvidencePolicyTest 4、ToolResultPolicyTest 5、EvidenceToolCallbackTest 5、AgentFlowTest 40；0 失败、错误或跳过。日志：`target/evidence-boundary-review-tests.log`。
- JDK 22 执行 spring-ai 及其上游模块的 `spring-javaformat:validate` 通过。此次只有注释及文档变化，未重复执行不受影响的运行时测试。
- 对所查的 StrictEvidencePolicy、ToolResultPolicy、EvidenceTrace 运行 crapper 的复杂度模式，最高 CC 为 2；未生成新覆盖率，不声称通过 CRAP 覆盖率门禁。dryer 在相同范围、0.8 阈值下无重复候选。mutator 对 StrictEvidencePolicy 扫描报告 0 个可识别位点，本轮未运行实际变异，不将扫描当作检出或测试充分性的证据。日志均在 `target/evidence-boundary-review/`。
- 交付只暂存本轮三份文件，使用全局 `encoding_guard.py --check-question-runs --staged` 和 `git diff --cached --check` 检查；不修改已有未跟踪文件，不提交 target 产物。

## 范围

本次没有新增来源核验、自动脱敏、审计持久化或深复制机制。测试使用现有协议替身，不代表真实模型事实准确率或生产数据安全评估。仓库只有主工作树，没有本轮可回收的临时工作树；无 remote，无法 push。
