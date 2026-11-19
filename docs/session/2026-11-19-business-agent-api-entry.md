# 业务 Agent API 续做：安全 Web、多轮会话与输入消费

1. **公开交付 (`b430244`)。** 真实工具循环先复现默认同步响应公开原始证据，再改为 `AgentPublicAnswer.from(...)`，同时移除默认入口的 `toolGroup` 接线。旧 DTO 只接受一个分组字段，不是任意客户端 Map；专用分组示例继续演示场景选择，不用来授权。应用可通过自己的 advice 继承 `AgentHttpExceptionHandler`，不会因引入依赖自动注册错误处理。内部证据仍用于判断和诊断，应用仍负责工具权限及输入到模型的数据最小化。
2. **普通会话 (`c693290`)。** 用一份 `AgentConversations.Key` 接现有 `AgentClient`，业务不再手工拼记忆键或逐入口添加 Advisor。应用选配 `ChatMemory` 并校验会话访问；框架没有引入历史库、完整轮次事务或保留和删除策略。离线客服样例用 MockMvc、确定性模型和文件型 H2 验证无身份拒绝、同步到流式再回同步的历史、关闭连接并重建后的续聊、不同用户相同会话 ID 隔离，以及默认响应不暴露工具参数及结果。
3. **消费输入 (`4c3e959`)。** 红测复现相同事件重放可让二次调用看似都成功。`TaskRunLifecycle.resumeInput` 加载当前交互，为消费生成独立事件并用 CAS 决出唯一胜者，Booking 和 Legal 都删掉重复校验和调用方事件 ID。JDBC 竞争测试让两次请求都观察到同一输入，验证只落库一条消费事件。Legal 的流式适配在工作区基于既有未提交的 `TaskRunStreamSupport` 改造并通过测试，没有把先前的迁移打包进提交。审批及错误、取消后的恢复仍由业务负责。
4. **验收。** `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify` 验证工作区 14 个模块，720 项 Java 测试通过、无失败，3 项 RuoYi 实机联调测试跳过；不包含 Boot 可执行包重打包。任务改动另导出暂存快照，11 项定向回归通过；前端续传 3 项通过。格式、UTF-8、文档本地路径和差异检查通过；编码工具跳过的 `.http` 文件单独做严格 UTF-8 解码。三项 ub-mode 分析工具因 Tree-sitter 解析器清单下载超时没有产出。Quickstart 和方案追踪保留既有工作区改动，仓库未配置 Git 远端。

在仓库根目录单独运行客服接入样例，不需要登录服务、API key 或在线模型：

```powershell
mvn -o -B -ntp -pl agent-platform-demo-app -am '-Dtest=SupportConversationHttpExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
```
