# 业务 Agent API 续做：错误协议、待交互提交与用量

1. 用 `AgentPublicErrorTest` 复现 HTTP 缺少输出转换错误码；HTTP `ProblemDetail` 和默认 SSE 现复用 `AgentPublicError`。测试验证同一失败的公开字段一致，原始工具 evidence 不进入响应；订票保留领域提示。
2. 用 JDBC 与可控制完成时机的模型复现上一轮请求重发后触发第二次执行。订票请求显式携带快照的 `pendingInteractionId`，旧 ID 或 CAS 竞争失败不启动模型。浏览器测试验证按用户看到的 ID 提交、过期后保留草稿并只刷新快照。
3. `AgentUsageExample` 用原生同步与流式入口离线演示执行 ID 和最后一个有效用量快照，测试明确上报零值、未上报和累计快照。不扩展核心 API，不承诺供应商联调或计费口径。
4. 更新 API Quickstart、Booking demo README 和方案交付追踪。本轮不增加通用幂等中间件、不重放失败请求、不修改取消与跨存储恢复策略。
5. **回归补齐。** 首次全量验证发现旧测试仍依赖错误响应的 `evidence` 或固定提示文案，另有 SSE 断言把 `EXECUTION_FAILED` 的后缀误识别为证据状态。现按错误码和 JSON 字段断言，继续检查敏感内容不泄露、参数错误不启动模型，并补验 `AgentExecutionException` 内部仍保留原始证据。三个受影响的 Java 测试类共 46 项通过。
6. **端到端检查。** 浏览器侧 Node 测试 3 项通过；本机 HTTP 实测过期提交返回 `INTERACTION_STALE`，没有 `start` 事件，任务游标不变。原生用量示例的单元测试和离线 `main` 已运行，未联调外部模型服务。
7. **提交与边界。** `177a619` 统一错误协议并绑定待交互，`57ce64e` 增加模型用量接入样例。`crapper`、`dryer`、`mutator --scan` 均尝试运行，因 Tree-sitter 解析器清单下载超时没有可用结果。Quickstart 和方案追踪含既存修改，保留在工作区，不混入本轮提交；仓库未配置 Git 远端。
8. **最终验收。** Corretto 22 运行 `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify`，14 个模块成功，登记 719 项 Java 测试，716 项通过、无失败，3 项 RuoYi 实机联调测试跳过。Java 格式校验通过；未做 Boot 可执行包重打包。全局 `encoding_guard --check-question-runs`、文档本地文件链接和 `git diff --check` 通过，编码工具未覆盖的两个 JS 文件另做严格 UTF-8 解码校验。
