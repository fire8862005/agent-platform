# 未提交改动代码审查

本轮审查当前工作区内全部已修改和未跟踪的项目文件，并保留原有工作区内容。

1. 按 `ub-mode` 先读取任务状态、SSE、订票业务与控制器调用链，检查状态一致性、访问边界、证据交付和前端续传行为。
2. 修复 SSE 浏览器响应泄露原始执行 evidence 的问题：完成事件只投影用户回答与执行 ID，失败事件及治理示例只交付安全提示；保留服务端 evidence，并同步更新过时协议说明和测试断言。
3. 发现浏览器把 SSE 游标写入跨会话的 `localStorage`，且任务存储重建、游标回退后不会恢复续传。改用标签页作用域的 `sessionStorage`，并在服务端游标小于本地游标时清除失效游标。
4. 运行全仓 `mvn verify` 时发现 `AgentFlowTest` 格式校验失败，使用 demo 模块的 `spring-javaformat:apply` 修正。
5. 用 Corretto 22 运行全仓 `mvn --% -o -B -ntp -Dspring-boot.repackage.skip=true verify`。14 个 reactor 模块均通过测试与格式校验；只跳过 Spring Boot repackage，避免 IDEA 占用默认 jar 时尝试改名为 `.original`。
6. 对当前已修改和未跟踪文本文件运行 `encoding_guard.py --check-question-runs`；对前端脚本运行 `node --check`，对差异运行 `git diff --check`。
7. 尝试 CRAP 和 Dryer。二者在解析 Java 时都需要下载 Tree-sitter grammar manifest，GitHub 连接被拒，未生成有效指标。Mutator 扫描执行因外部 source root 不在隔离 root 中而未发现可变异源码；未运行 mutation tests。

剩余验证限制：本次没有验证 Spring Boot 可执行 jar 的 repackage 产物；CRAP 与 Dryer 因 Java grammar 下载失败没有有效指标，Mutator 没有成功纳入项目源码扫描。
