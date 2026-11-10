# 通用 MCP 适配与双链路接入（2026-11-10）

> 后续命名迁移：Maven 坐标与 Java 包名已按用户要求统一，映射和最新验证见 [命名迁移记录](2026-11-10-namespace-migration.md)。本记录保留当时名称。

## 目标与判断

用户要求适配层不定制于 RuoYi，并同时具备本机联调、生产接入链路。选择把可复用的认证与凭据委托边界抽到可选 `agent-platform-mcp-adapter`，保持业务 API、登录与响应信封在业务样例中。没有扩展 Agent 核心，也没有重复封装官方 MCP Client/Server 或业务角色系统。

## 操作与原因

1. 延续最新业务授权会话，读取 `ub-mode` 和 `cn-repo-guardrails`，通过 CodeGraph 定位委托、凭据、工具和 HTTP 边界。保留用户已有 `.codegraph/`、`target-platform-install.log` 和独立 PostgreSQL。
2. 先添加通用凭据的脱敏、不可变、可信上下文、到期和头注入拒绝测试。新类未实现时编译红灯，记录 `target/mcp-generic-red.log`；随后实现并通过。后续补充生产协议和配置测试，不把编译红灯当成所有行为的红灯证据。
3. 新增通用 `BusinessCredentials`、`BusinessCredentialResolver`、本机 `LocalDelegationStore`、默认 HTTP broker resolver 和显式导入装配。凭据使用资源绑定、头白名单和有效期；拒绝路由/会话控制头与控制字符，`toString` 脱敏。
4. 本机模式逐请求读取私有文件，未知、过期、撤销、资源错配与损坏均拒绝。RuoYi 登录脚本仍通过业务登录建立用户，但文件格式改为通用 `resource/headers`，只设置通用 `MCP_DELEGATIONS_FILE`。删除旧的 RuoYi 凭据、store、安全配置及其编译残留；保留部门工具与 RuoYi 信封解析。
5. 生产模式校验标准 JWT 的签名、issuer、audience、时间、主体和 `mcp.invoke` scope。默认从 HTTPS issuer 发现公钥，以独立服务 token 调固定 HTTPS broker，绑定 issuer/subject/resource 后获取短期业务凭据；禁止重定向、设置连接/读取超时，不缓存、不透传 MCP token、不回退本机文件或管理员。
6. 原始实现按请求立即解析业务凭据，会让凭据库故障阻塞工具发现。改为在 transport context 中绑定不可变的可信主体委托，仅执行工具时查询 broker；其错误由 MCP 工具结果交付，异常不保留 broker 正文或凭据。
7. 自定义 resolver/JwtDecoder 的装配最初遇到 Bean 注册顺序冲突，修正为显式 `@ImportAutoConfiguration`，默认 Bean 使用条件退让。已有企业凭据 SDK 可以注册 resolver，不必改框架；已有 decoder 需保持等效验证。模块无自动导入清单，单独加依赖不会接管应用安全链。
8. 增加非 RuoYi 的 orders 测试工具，真实 RSA 签名 JWT + HTTP MCP + broker HTTP 协议替身，验证用户绑定、伪造 `_meta`、双用户并发重叠、签名/issuer/audience/expiry/subject/scope 拒绝，以及 broker 错配、到期、不可用、非法 header 拒绝。服务端凭据从不进入真实工具输出；测试工具仅返回假值以断言身份。
9. 通过原业务 API 创建、验证和删除两组临时角色/用户，保留真实 RuoYi 的接口权限及部门范围测试。没有修改 RuoYi 业务源码、原有用户权限或数据库表结构。
10. 全量检查暴露旧 `PreparationGovernanceTest` 等待竞态：资源关闭 latch 先于终止通知，直接断言通知计数可能抢先。增加通知专属 latch；没有改运行时代码或延长超时。单独提交测试修复。
11. 一次 `mvn clean` 误包含根 `target`，被当前日志句柄阻止；检查确认联调凭据、日志、历史诊断脚本保留。后续仅定向移除已删除源类的编译文件。旧 sample 进程占用 JAR，核对命令行后只停止该进程，重新打包并启动新版；RuoYi 和数据库保持运行。
12. 更新模块/样例/根文档，明确两条运行配置、生产 broker 契约、已有 SDK 扩展点与部署责任。收集工具指标到 ignored `target/mcp-generic-review/`，避免诊断产物入库。

## 验证与证据

- JDK 22、Maven offline 全量 Java 格式/`verify`/JaCoCo 通过：web 15、demo 393、通用适配 17、RuoYi sample 31，共 **456 项，0 失败/错误/跳过**。真实样例测试已设置 `RUOYI_LIVE_PERMISSION_FIXTURES=true`。记录 `target/mcp-generic-final-verify.log`。
- 此前真实 RuoYi 3 项已在 `target/mcp-generic-live-verify.log` 通过，但该次 repackage 被旧进程文件占用阻止；不将该次构建记作成功。
- 新版打包适配服务实际调用 RuoYi 返回 10 个部门，无 token/无效 token 返回 401，伪造主体元数据不能换身份。脚本语法通过，凭据不打印；实际联调仍使用固定模型响应，不声称在线模型验收。
- 最后移除无用 import、停用旧环境变量别名，并让 sample 的 broker 配置可由自定义 resolver 替代；以 `verify -DskipTests` 再编译、格式检查与打包，记录 `target/mcp-generic-final-package.log`，随后再次运行打包服务真实冒烟。未将这次跳过测试的打包算成新增测试执行。
- `crapper`：通用模块最高 CRAP 6.0，sample 最高 6.0；`dryer --threshold 0.8` 两模块均无重复候选。企业 issuer discovery 的 decoder 创建未被协议替身覆盖，不声称全部分支覆盖。
- 实际 `mutator` 执行 broker HTTP 成功判定、空响应及三字段绑定判断共 5 个位点，基线通过、5 检出、0 存活；另 1 位点未选，不把扫描数记作执行数。隔离 javac + JUnit launcher 校验被测类 CodeSource，记录 `target/mcp-generic-mutator.log`、`target/mcp-generic-mutations/`。
- 交付使用全局 `encoding_guard.py --check-question-runs --staged`、严格 UTF-8 解码、PowerShell AST 和 `git diff --check`；`.ps1` 由独立解码/语法检查补足。

## 当前边界

生产实现与协议测试已提供；企业真实 IdP 的发现、公钥轮换、broker 账号授权/租户映射和部署 TLS 仍需环境验收。broker 是受信任服务，必须验证服务及用户的委托关系，不可按任意 subject 无条件发管理员 token。企业已有 Vault/token exchange 可替换 resolver，模块不另建授权服务器。

默认资源每个适配应用固定，工具保持固定业务语义。Agent 多用户 HTTP 登录和每主体 Client/会话由业务应用负责，当前 demo 仍是单操作者配置。JWT 遵循企业有效期策略，本机文件撤销在下一请求生效，均不保证中止已经开始的下游调用。完整运行参数见模块和样例 README。
