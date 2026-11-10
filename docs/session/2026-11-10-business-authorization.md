# Agent 业务身份与 RuoYi 权限接入（2026-11-10）

> 历史记录：本机委托现已迁移到通用适配模块，并补充生产 JWT/凭据 broker 实现；最新状态见 [双链路接入记录](2026-11-10-generic-mcp-adapter.md)。本文件保留当时的类名与验证结论。

## 判断与边界

代表用户执行的 Agent 应遵循业务系统对该用户的接口权限和数据范围。工具选择只能缩小模型可见能力，不能代替最终授权；后台服务账号则必须有独立、明确的授权范围，不能隐式回退管理员。

当前框架已有 `AgentRequest` 的可信上下文、`AgentToolResolver`、原生 MCP ToolCallback、独立执行上下文及 evidence，未发现必须修改核心才能完成身份隔离的障碍。本次没有修改 core/spring-ai/web。认证登录、IdP、MCP token 校验、用户凭据映射、业务角色和数据范围由应用、适配服务及 RuoYi 负责；框架不复制 RuoYi 权限模型。

## 实现与操作记录

1. 按 `ub-mode`、`cn-repo-guardrails` 读取最新会话与适配代码，通过 CodeGraph 确认框架上下文、resolver 和原生工具扩展点。保留用户原有 `.codegraph/`、`target-platform-install.log`，未动独立 PostgreSQL。
2. 先添加匿名 MCP 请求应被 401 拒绝的测试；实际得到 400，说明请求已进入协议处理而没有入口认证。红灯证据：`target/ruoyi-auth-red.log`。没有用这一个测试替代后续用户隔离和授权验证。
3. sample 引入 Spring Security OAuth2 Resource Server 的 Bearer/opaque token 校验。新增 `RuoyiDelegationStore`，从受信任服务端文件读取 token 哈希、主体、业务凭据和有效期；每个请求重新读取，未知、过期、撤销、损坏或缺失记录均拒绝，不保留含凭据的原始异常。这个本机映射不是完整 OAuth 授权服务，生产须替换为既有 IdP 校验与凭据库。
4. MCP 使用官方无状态 Streamable HTTP，每次 HTTP 请求认证后，由原生 transport context 传递不可变 `RuoyiCredentials`。模型参数和 `_meta` 无法覆盖身份。业务工具从该上下文读取凭据，`RuoyiApiClient` 逐请求设置头；共享客户端不再存放固定账号。工具 Schema、模型消息和 evidence 不含认证 token。
5. Windows PowerShell 7 登录脚本通过 `/auth/login`、`/system/user/getInfo` 建立真实业务主体，生成独立 256-bit MCP token；业务 token 不跨服务充当 MCP token。MCP token 仅放入当前终端环境；RuoYi 凭据落到 ignored 的私有文件。写入前设置单用户 ACL，命名 Mutex 串行写入，以文件替换发布。有效期最多 15 分钟且不超过登录返回有效期；同一主体重登撤销旧 MCP token，适配进程无需重启。
6. demo 的原生 MCP Client 支持 `SAMPLE_MCP_TOKEN`，补充协议测试确认 Bearer 位于 HTTP 头，不进入 JSON-RPC/模型上下文。这个 demo 仍是当前终端单主体配置，不是多用户 HTTP 登录应用；多用户应用应先认证，再按主体选 Client/Provider，并绑定租户、用户、记忆与会话。
7. 添加未知/过期/业务 token 冒用、伪造 `_meta`、并发双用户、业务拒绝、凭据撤销和错误脱敏测试。并发测试用 barrier 验证两个真实出站请求重叠，分别返回 Alice/Bob 范围，避免只验证顺序执行。
8. 在独立 sample RuoYi 中通过既有业务 API 创建两组临时角色及用户，验证本部门范围、跨部门详情拒绝、缺少接口权限拒绝，随后通过业务 API 删除。初次夹具登录使用超长随机密码被业务校验拒绝，按实际登录契约缩短密码后通过；未修改业务系统源码或现有用户权限。只读 SQL 确认没有存活的 `mcp_*` 夹具账号/角色。
9. 更新框架与 sample 文档，区分平台执行治理、应用认证、MCP 资源鉴权和最终业务授权；说明生产 IdP 的 issuer/audience/scope 校验、HTTPS、凭据库及多用户会话隔离要求。校正此前把 Async Provider 与整个执行链是否异步简单等同的表述，未为此引入新的框架封装。

## 验证

- JDK 22、Maven offline 全量 `verify`、Java 格式和 JaCoCo 通过：web 15、demo 393、sample 35，共 **443 项，无失败、错误或跳过**。包含真实 RuoYi 3 项；额外角色夹具由 `RUOYI_LIVE_PERMISSION_FIXTURES=true` 显式启用。日志：`target/ruoyi-auth-final-verify.log`。
- 后续增强 demo Bearer 头断言，单独重跑该模块 `McpIntegrationTest` 和依赖模块 verify，通过。日志：`target/ruoyi-auth-demo-verify.log`。没有把测试后的文档编辑误记为再次执行全仓测试。
- `crapper --root samples/ruoyi-mcp-adapter --use-existing-coverage --threshold 9.99`：最高 CRAP 6.0；委托读取、有效期和凭据提取方法指令覆盖率 100%。main 和 SHA-256 不可用异常分支未覆盖，不声称全部分支覆盖。`dryer --threshold 0.8` 无重复候选。
- 实际 `mutator` 执行委托到期判断的 1 个位点，基线通过、1 个测试检出、0 存活；隔离 javac 输出位于 classpath 首位，JUnit launcher 核验 CodeSource。日志：`target/ruoyi-auth-mutator.log`；逐轮记录：`target/ruoyi-auth-mutations/`。不把其余扫描结果算成执行数。
- 最终打包服务实际 MCP 调用返回 RuoYi 的 10 个部门；无 token 及重登后的旧 token 返回 401，新增 token 立即可用，无需重启服务。登录脚本实际运行通过，PowerShell 语法通过；凭据文件 ACL 禁止继承且只有当前 Windows 用户的一条显式规则。
- 交付对本次所有变更执行全局 `encoding_guard.py --check-question-runs` 和 `git diff --check`；工具按扩展名跳过 `.ps1`，另严格 UTF-8 解码及 PowerShell 语法检查。工具 `.metrics` 输出移入 ignored `target/ruoyi-auth-review/metrics/`，不纳入源码。

## 实际限制

本机凭据文件由可信操作员维护，不是终端用户可编辑的授权目录，不提供公网 OAuth 发现或授权服务器。生产应用仍需接已有 IdP、用户授权/凭据委托与秘密管理设施。业务 token 到期不会自动刷新或改用服务账号；请求已经开始后的撤销不保证中止远端执行。框架的工具预算只统计 MCP 工具调用，不自动统计工具内部的 HTTP 次数。

完整运行方式见 [RuoYi sample](../../samples/ruoyi-mcp-adapter/README.md)。RuoYi、MySQL/Redis 和新版有认证的适配服务保留本机运行，在线模型 Agent HTTP 服务未启动；模型响应仍是固定协议替身，未评估真实大模型的工具选择准确率。
