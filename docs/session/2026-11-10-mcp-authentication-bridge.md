# MCP 认证框架桥接（2026-11-10）

## 判断与范围

用户要求仅在有实际收益且可行时实施。检查确认：原业务系统使用 Sa-Token/Shiro 不受影响，但 MCP 服务自身复用这些框架时，原 transport 强制要求 Spring Security `Authentication`，单独替换 `BusinessCredentialResolver` 不能解除限制。这是实际接入障碍。

本轮提供一个请求认证桥接 SPI，保留现有默认安全实现。没有新增统一用户/角色模型，没有为每种认证框架编写一套登录实现，也没有拆分更多 Maven 制品。前次错误治理与默认 HTTP broker 诊断见 [上一轮记录](2026-11-10-mcp-error-boundaries.md)。

## 操作与依据

1. 读取 `ub-mode`、`cn-repo-guardrails` 与最新相关 session，通过 CodeGraph 检查配置、可信委托、凭据 resolver 和生产协议测试。保留原有 `.codegraph/`、`target-platform-install.log`，不修改 RuoYi 服务、数据或运行环境，不执行根目录 clean。
2. 先写普通 Servlet Principal 的真实 HTTP MCP 测试。首次测试被默认安全链拦截，不能证明类型耦合；调整测试安全链顺序，仅让测试请求到达旧 transport，再实际运行失败，服务端明确报 `Authenticated MCP principal is required`。行为红灯见 `target/mcp-auth-neutral-red.log`，没有用缺 API 的编译失败代替。
3. 引入 `McpRequestAuthenticator.authenticate(HttpServletRequest)`，返回 `Supplier<BusinessCredentials>`。业务在请求阶段完成登录与 MCP 调用授权，返回捕获可信身份快照的延迟解析函数。通用层不再读取 Spring Authentication，也不通过模型参数或 `_meta` 建立身份。
4. `BusinessDelegation` 改为包内的延迟函数绑定，仍保持脱敏 `toString`。拒绝 null 函数与 null 凭据；`BusinessCredentials.from(context)` 和所有业务工具保持原用法，凭据有效期、请求头限制及 `applyTo` 检查继续使用原实现。
5. 默认安全链、JWT decoder、本机委托库和默认凭据 resolver 移入 `McpSpringSecurityConfiguration`，业务提供认证器 Bean 时整组退让。默认桥接捕获请求内 Authentication，延迟调用旧 resolver。原 `BusinessCredentialResolver(Authentication)` 和公共 `jwtValidator` 保留，避免为了中立身份模型迫使已有应用迁移。
6. 增加显式 `mode: custom`，该模式不要求伪造本机文件或企业 JWT 配置；缺少认证器时启动失败并提示 Bean 名。原 `local / production` 校验、JWT scope、委托与失败策略保持原行为。自定义模式不自动关闭 Spring Boot 自身的安全自动配置，应用继续拥有其入口安全配置。
7. 行为验证覆盖：无 Spring Security 安全链/decoder/resolver 的真实 MCP 初始化、发现和工具调用；发现不取业务凭据；伪造元数据不换身份；双用户重叠执行；未登录、未知/过期会话和调用权限拒绝；下一请求撤销检查；默认桥接拒绝未验证身份并捕获本次身份；空解析器/空凭据拒绝与跨线程延迟解析；本机既有委托 resolver 拒绝错误认证。
8. 运行适配模块全量测试、格式、JaCoCo、crapper、dryer。再运行客户端及 RuoYi 配置/权限契约回归，验证默认路径没有因装配迁移受损。未调用在线模型或企业身份系统。
9. 使用实际 mutator。首次扫描的三个 `&& → ||` 位点破坏 Java pattern variable 的作用域，无法编译；审计 runner 后剔除，不算检出，也不为配合工具改写生产代码。最终工具运行仅选择可编译位点；另对编译器约束不允许工具直接生成的认证检查、延迟解析、默认退让和 custom 配置做隔离语义变异。每次验证被测类 CodeSource，基线先通过，编译/基础设施错误均不算检出。
10. 更新模块 README 与统一接入指南，提供认证入口合约、原生框架的接入形态、线程上下文约束及 Spring Boot 安全自动配置的处理。明确自定义凭据服务的授权、网络预算和安全诊断由其实现负责，不能把默认 HTTP resolver 的能力当作自动包裹所有业务实现的策略。
11. 检查本轮编码、空白与变更范围，质量工具产物移至 ignored target，本地提交；仓库无 remote，不 push。

## 验证结果

- 适配模块全量 **32 项通过**，含本轮新增 9 项，0 失败/错误/跳过，格式及 JaCoCo 通过，见 `target/mcp-auth-neutral-adapter-final.log`。
- 相关 reactor 回归：客户端 **37**、适配模块 **32**、RuoYi 配置与权限契约 **28**，合 **97 项不同测试通过**，格式检查通过，见 `target/mcp-auth-neutral-regression.log`。重复执行不重复计数；未执行真实企业 IdP/broker、外部 RuoYi 或在线模型联调。
- `crapper --use-existing-coverage --threshold 9.99` 通过，模块最高 CRAP 9；默认请求桥接方法 3、移出的默认凭据方法 5，报告指令覆盖率均为 100%，不等同全分支覆盖。`dryer --threshold 0.8` 无重复候选，日志为 `target/mcp-auth-neutral-crapper.log` 与 `target/mcp-auth-neutral-dryer.log`。
- 实际 mutator 最终定向 **2 个可编译位点全部检出**，覆盖 local/production 凭据及安全链选择，日志 `target/mcp-auth-neutral-mutator-final.log`。另有 **9 个隔离语义变异全部检出**，覆盖认证拒绝、认证状态检查、延迟解析、custom 配置/默认退让及空值边界，日志 `target/mcp-auth-contract-mutator.log`。两类合计 11 个不同变异；不将编译失败或基础设施失败算作检出，不声称全模块 mutation 覆盖。
- runner 位于 ignored `target/mcp-auth-neutral-mutation.py`、`target/mcp-auth-contract-mutations.py`，使用独立编译输出并校验 CodeSource；逐次结果保留在 `target/mcp-auth-neutral-final-tool-mutations/`、`target/mcp-auth-neutral-final-mutations/` 与对应 overlay。最终工具基线通过，语义变异前的基线同样通过。首次无效扫描与旧 snapshot 单独保留在 target，最终报告已隔离，不沿用其错误的 killed 数字。
- 交付仅 stage 本轮 12 个文件，运行全局 `encoding_guard.py --check-question-runs --staged`、`git diff --cached --check` 和范围复核。`.metrics` 移至 `target/mcp-auth-neutral-review/`，不提交临时 runner 或用户原有未跟踪文件。

## 使用边界

自定义 SPI 面向现有的 Servlet/WebMVC 无状态 MCP 服务；应用负责认证和调用授权、固定资源与租户/账号绑定，返回有效 BusinessCredentials，并用自身框架将拒绝映射为 401/403。通用层无法验证业务实现是否真的检查了登录、权限或是否错误回退管理员。

返回函数可能晚于认证阶段执行，不能捕获请求对象继续读取，或在执行时重新依赖 StpUtil/SecurityUtils 等 ThreadLocal。模块仍带默认 Spring Security 路径的依赖；自定义非 Spring Security 应用应按自己启动配置排除相关 Boot 安全自动配置，模块不擅自关闭其他接口的安全链。

验证使用普通 Principal 与 Servlet Filter 作为非 Spring 认证替身，证明中立入口可用；没有声称已联调所有 Sa-Token/Shiro 版本，也没有把协议测试当企业 IdP、凭据 broker 或生产 TLS 的环境验收。RuoYi sample 继续采用独立 MCP 服务与原业务 Sa-Token 的部署方式，无需因新增 SPI 改写 sample。
