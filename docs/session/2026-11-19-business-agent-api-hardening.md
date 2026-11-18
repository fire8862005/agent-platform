# 业务 Agent API 续做：失败恢复与接入验收

1. **复现订票状态误报。** `BookingAssistantServiceTest` 用真实 JDBC 状态、补丁工具和可控模型复现预算已经写成 2200 元、随后模型调用失败。旧版测试仅在 SSE 文案处失败。修复后回包不承诺回滚或提示直接重试，当前预算与待交互以快照为准。
2. **补齐浏览器续传。** Node 测试先复现旧实现只读一页；现在页面以快照游标为目标连续补页，重复游标不重复渲染，无进展或超时则保留游标留待下次同步。Java 端以 MockMvc 和真实 JDBC 事件库验证跨页、无权限拒绝、恢复待交互及不启动模型。生产项目仍自行实现身份解析与授权。
3. **验证图片到 HTTP JSON。** `OpenAiImageIntegrationTest` 用真实 `OpenAiChatModel` 调本机回环服务，验证同步和流式请求携带准备后的文本、顺序正确的 PNG/JPEG data URL 和原始字节。测试不需要 API key，不验证外部模型的视觉能力。
4. **区分实体转换失败。** 先复现 `entity(...)` 只暴露 Jackson 解析异常。只在 Spring AI 转换器的反序列化边界标记 JSON 读取和类型不匹配；外层继续是 `AgentExecutionException`。测试确认转换失败触发 `onError/close`，provider 和业务回调的 Jackson 异常不被误分类，调用不重试。DTO 字段校验仍由业务负责。
5. **接入记录。** Quickstart 提供类型化错误映射和 Web 恢复步骤；方案交付追踪补入上述能力及测试入口。未引入通用自动重试、审批或流取消回停。
6. **工具边界。** 本机回环冒烟检查通过（静态脚本、任务快照、事件页）。`crapper`、`dryer`、`mutator --scan` 尝试运行，但 Tree-sitter Java grammar manifest 下载被拒绝，无可用评分或变异结果。
7. **最终验收。** Corretto 22 运行 `mvn -o -B -ntp -Dspring-boot.repackage.skip=true -Djava.io.tmpdir=target/junit-tmp verify`，14 个模块成功，登记 716 项测试，0 失败、3 跳过；未做可执行包重打包。`node --test agent-platform-demo-app/src/test/js/booking-replay.test.cjs` 两项通过。全局 `encoding_guard --check-question-runs` 检查了 11 个 Java/Markdown 文件，工具跳过的两个 JS 文件另用严格 UTF-8 解码检查；本地文档链接和 Git 差异检查通过。
8. **代码提交。** `9c2c931` 修复订票失败和断线恢复，`e3d8065` 验证图片 HTTP 协议，`37edc6e` 区分结构化输出转换失败。Quickstart 与方案追踪有既存工作区修改，保留在工作区，没有打包进代码提交。仓库未配置远端。
