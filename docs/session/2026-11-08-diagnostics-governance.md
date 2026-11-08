# 日志关联与异常诊断修复（2026-11-08）

## 范围与结果

按用户明确调用的 `ub-mode` 修复日志评估中的三项实际障碍：清理失败不能关联执行、默认日志难以还原父子执行链、异常类型与单个栈位置不足以定位复杂故障。复用现有日志、异常和生命周期，不新增原生 ChatClient 代理或日志平台。

- `agent.execution.start/end` 增加 `rootExecutionId / parentExecutionId / depth`，根执行 parent 为 null；不自动记录会话、租户、用户、工作目录等业务元数据。
- 准备资源清理和生命周期取消清理失败增加 `executionId`，生命周期在调用工厂前保存关联，启动失败后的关闭也可定位。
- 共用内部 `ExecutionDiagnostics`，执行、工具与清理失败记录异常类型、cause/suppressed 路径和栈位置；不读取异常 message、`toString()` 或业务字段。最多展开 8 个异常，每个异常最多 6 帧，每个栈字符串字段最多 128 字符，控制字符和 Unicode 行分隔符替换为下划线，循环引用及截断有标记。根因定位同样限制为 8 个异常，超深链的 causeType/errorAt 只是边界内最后原因。
- 框架预算失败改用包级 `ExecutionLimitException`，继承 `IllegalStateException` 并保留原消息，以固定 `reason` 区分本轮与 scope 的工具、子调用、深度和轮次预算；不解析业务异常消息。异常实际类型和对应 `error.type` 指标标签因此变为该子类型。
- 原始异常、cause 和 suppressed 的传播保持原契约；公开异常、SSE 事件和观测错误不增加内部诊断正文。执行前的参数校验与 scope 准入失败不伪造执行 ID。第三方日志脱敏、外部日志存储及追踪后端继续由应用与部署设施负责。

## 操作与验证记录

1. 读取最新框架评估、相关源码和 `ub-mode` / `cn-repo-guardrails`，通过 CodeGraph 确认调用位置；工作区原有 `.codegraph/` 和 `target-platform-install.log` 保留。没有 remote，没有创建或清理用户 worktree。
2. 先新增 5 项行为测试，实际运行全部断言失败，分别复现执行链关联、取消与准备清理关联、启动失败后关闭关联、异常链位置及预算原因缺失。证据：`target/diagnostics-red.log`。
3. 完成最小修复，更新两处旧日志断言，首轮 80 项定向测试通过；补充异常环、深 cause 链、suppressed、多帧、空栈和不安全栈元数据测试。文档补充新日志字段及诊断边界。
4. 执行全量构建和 JaCoCo，初次 405 项测试通过；CRAP 全仓最大 9.0，新诊断方法全部低于 10。Dryer 未引入本次新增的相似候选；原有候选处置沿用框架续评记录，不把具名 setter、路由和独立生命周期方法抽象为通用包装。
5. 实际执行 mutator，使用此前经过 CodeSource 核验的隔离 javac/JUnit runner，变异 class 位于 classpath 首位，不并发重写主工程 class。首轮显式执行 23 个诊断位点：17 个断言检出、6 个存活；未执行的字符串加法变异不计检出。根据存活补充刚好 8 个异常、6 帧及 suppressed 组截断边界；删除队列容量恒非负条件下冗余的 Math.max。

最终验证与变异结果见下节，工具运行日志及逐项 JSON/断言输出保存在 `target/diagnostics-review/`。

## 最终验证

- JDK 22、Maven offline：`mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 通过，demo 393 项、web 15 项，共 **408 项**，无失败、错误或跳过，所有模块格式校验通过。日志：`target/diagnostics-review/final-verify.log`。
- 根据最后一次完整测试生成各模块 JaCoCo 报告；`crapper --use-existing-coverage --threshold 9.99` 通过，全仓最高约 9.0，`ExecutionDiagnostics` 的方法指令覆盖率均为 100%，CRAP 最高 5.0。日志：`coverage-final.log`、`crapper-final.log`。
- `dryer --threshold 0.8` 本次实际报告 **53 对**候选，全部位于本次未修改的代码：独立 HTTP 路由、生命周期回调、Client/Runtime 的类型化便捷重载、不同字段的 Builder setter，以及两个独立样例模块的 Bean 装配。它们保持具名职责，通用非空校验已使用标准方法；没有本次新增的重复判断。交付复核发现旧续评记录的 22 对计数已不适用于当前基线，已按本次原始输出校正，没有据旧报告推断数量。日志：`dryer-final.log`。
- 最终定向 mutator 实际执行 **22 个位点，22 个真实测试检出，0 存活、0 无效编译、0 基础设施失败**，基线通过。仅显式选择诊断遍历、循环检测、根因上限、栈帧边界、suppressed 队列边界和字段处理位点；其余 11 个字符串加减法等未执行位点不算检出，工具输出总位点数不代表执行数。`--no-coverage` 表示显式选位点，不代表覆盖率测量。日志：`mutator-final.log`，隔离编译与 JUnit 记录：`mutation-runs/`。
- 全局 `encoding_guard.py --check-question-runs` 检查本轮 12 个源码及文档文件通过，并检查 UTF-8 解码及行尾空白；`git diff --check` 通过。文件范围：`changed-files.txt`，日志：`encoding.log`。
- 工具 `.metrics/` 归档到 `target/diagnostics-review/metrics/`；只提交本次源码、测试、README 和会话记录，不纳入用户已有 `.codegraph/` 和 `target-platform-install.log`。仓库无 remote，完成本地提交，不推送。
