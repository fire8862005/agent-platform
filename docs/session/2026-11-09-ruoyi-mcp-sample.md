# 普通 RuoYi 业务服务接入验证（2026-11-09）

这是初始接入记录；单账号凭据方案已由 [2026-11-10 身份与业务授权接入](2026-11-10-business-authorization.md) 替代，当前运行方式以新记录及 sample README 为准。

## 结果与边界

实现 `平台 Agent → 独立 MCP 适配服务 → RuoYi 现有 HTTP API → MySQL`。RuoYi 是普通业务服务，不使用其已有 AI/MCP 示例，不修改其源码或配置；平台核心同样没有新增能力。适配服务仅运行 Spring AI 官方 MCP Server WebMVC，采用 Streamable HTTP；平台相关依赖只用于验证。

新增 `samples/ruoyi-mcp-adapter`，提供部门列表、部门详情两个只读工具。固定目标及认证配置不进入模型参数；复用 RuoYi 原有登录、clientid、权限和数据范围检查，白名单输出业务字段，并明确列表 50 条截断。样例使用单个可信本机账号，不包含多用户身份委托或公共 MCP 鉴权。

真实 RuoYi 查询和错误 clientid 拒绝均已验证，平台分别记录成功、失败 evidence 和 executionId。模型 HTTP 响应使用固定本地替身；真实 Spring AI 模型客户端、工具循环、MCP Server/Client、RuoYi、数据库均参与执行。此结果不代表在线模型理解、工具选择准确率或各角色数据范围已完整验收。

## 操作记录

1. 读取相关会话及 `ub-mode`、`cn-repo-guardrails`，通过 CodeGraph CLI 确认 RuoYi 现有接口与认证机制。保留双方原有 `.codegraph/` 和平台 `target-platform-install.log`。
2. 按用户澄清撤回依赖 RuoYi 自带 MCP 的错误接入方案，改为独立 REST 适配服务；添加契约测试和真实可选测试。初次测试失败涉及测试序列化，并非完整的业务 TDD 红灯，不将其计作行为缺陷复现。
3. 用户授权自行启动后，使用独立 Compose 项目创建 MySQL 8.4.3（13306）和 Redis 7（16379）。原项目 SQL 只读挂载；排查 Windows 配置文件权限和初次导入编码问题后，改用 shell 初始化脚本显式 utf8mb4 导入。只重建本例刚创建的失败数据卷，未动原 PostgreSQL。
4. 使用 JDK 22 构建 RuoYi，以命令行覆盖启动本机 sample 实例（18080）；关闭其 AI/MCP、任务扫描、验证码及接口加密，保留业务认证授权。未修改 RuoYi 工作区文件。日志及临时产物写入平台 ignored `target/`。
5. 初始化账号登录后运行真实链路测试；补充错误 clientid 的真实失败测试及配置校验测试。增加 Compose、启动脚本和不保存 token 的登录脚本，实际验证登录脚本返回 10 个部门。
6. 根 POM 纳入 sample 模块；根 README、场景指南链接到样例说明。复用已有 Agent demo profile，未增加通用代理、原生 API 包装或新的框架抽象。
7. 执行下述验证，将工具 `.metrics` 输出移入 ignored `target/ruoyi-review/metrics/`。打包后的独立适配服务启动在 18081；RuoYi 和本例容器保留运行，在线模型 Agent HTTP 服务未启动。
8. 复核适配服务结构后，将 RuoYi HTTP Client、认证边界和 MCP ToolCallback Bean 从启动类移到 `RuoyiMcpAdapterConfiguration`；`RuoyiMcpAdapterApplication` 只保留 Spring Boot 启动入口。这样保留 Spring 的依赖注入，同时隔离启动、配置装配和业务工具职责。
9. 进一步将出站 REST 协议处理收敛到 `RuoyiApiClient`。部门工具不再直接操作 `RestClient`，以后可按业务域新增工具类并复用同一认证、超时、错误和响应信封治理。没有引入任意 URI 代理，也没有把异步 MCP Provider 用在同步 Agent 执行链中。

## 验证证据

- JDK 22，Maven offline 全量 `verify` 和 Java 格式校验通过，共 **432 项测试，无失败、错误或跳过**（web 15、demo 393、sample 24）。包含真实 RuoYi 正负测试 2 项、配置测试 6 项及 MCP/REST 契约测试 16 项。日志：`target/ruoyi-mcp-verify.log`。
- 契约覆盖官方工具发现、模型工具循环、中文及特殊字符查询编码、认证头、隐私字段白名单、大 ID、HTTP 与业务失败、无效 ID、异常结构和截断结果。
- `crapper --root samples/ruoyi-mcp-adapter --use-existing-coverage --threshold 9.99`：所有方法 CRAP 低于 10，最高 7.0；不将 main 未覆盖算作已覆盖。
- `dryer --root samples/ruoyi-mcp-adapter --threshold 0.8`：无重复候选。
- `mutator` 实际只执行 HTTP 非成功状态判断的 **1 个定向位点，1 个检出、0 存活**。基线通过；独立 javac 输出置于 classpath 首位，JUnit launcher 校验实际 CodeSource，未重写正常构建 class。日志：`target/ruoyi-mutation.log`，逐轮记录：`target/ruoyi-mutation-runs/`。其余扫描位点未执行，不将扫描总数当成变异通过数。
- PowerShell 语法检查、真实登录脚本调用及容器内 `sh -n` 通过；交付对本次 17 个文件执行全局 `encoding_guard.py --check-question-runs`，15 个文本通过，工具按扩展名跳过 2 个 `.ps1`，另对全部 17 个文件严格 UTF-8 解码通过。`git diff --check` 通过。打包后的独立 MCP 服务也通过实际协议请求返回真实 RuoYi 的 10 个部门。
- 结构重构后再次执行 sample 测试 22 项、真实 RuoYi 测试 2 项、打包启动和 MCP 协议请求；全部通过。重建 JaCoCo 后 `crapper` 最高 CRAP 7.0，`dryer` 无重复候选。

## 复现与运行状态

完整步骤见 [样例说明](../../samples/ruoyi-mcp-adapter/README.md)。当前本机 RuoYi 为 `http://127.0.0.1:18080`，独立 MCP 为 `http://127.0.0.1:18081/mcp`，MySQL/Redis 为 13306/16379。token 到期后重新运行登录脚本并重启适配服务。停止 Java 进程使用对应终端 Ctrl+C，停止容器使用样例 Compose 的 `stop`，保留数据库卷。
