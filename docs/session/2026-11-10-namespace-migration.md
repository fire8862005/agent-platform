# Maven 坐标与 Java 包名迁移（2026-11-10）

> 后续 MCP 通用接入与最新验证见 [统一接入范式记录](2026-11-10-mcp-integration-pattern.md)。

## 迁移规则

按用户指定保留 `groupId=org.dw`，全部项目的 `artifactId` 统一为 `quick-start-boot-*`。父工程为 `quick-start-boot-parent`；子模块保留职责后缀，如 `quick-start-boot-core`、`quick-start-boot-spring-ai`、`quick-start-boot-mcp-adapter`，业务样例为 `quick-start-boot-ruoyi-mcp-adapter-sample`。完整目录/坐标映射见根 README。

包名严格按前缀替换：`com.example.xx` → `quick.start.boot.xx`，因此当前代码为 `quick.start.boot.agentplatform.*`，保留原有 `agentplatform` 及各模块的包层次。工程目录不随发布坐标改名，`mvn -pl` 路径选择仍可使用原目录。旧二进制调用方必须同步升级依赖、import 并重新编译。

## 操作记录

1. 延续最新 MCP 适配会话，读取 CodeGraph 与 Maven/资源/脚本引用，使用 `cn-repo-guardrails` 管理 UTF-8 批量迁移。保留用户已有 `.codegraph/`、`target-platform-install.log`，未重建用户代码索引。
2. 用落盘 UTF-8 Python 脚本修改 9 个项目的坐标、父引用和内部依赖；迁移 174 个 Java 文件的包声明、import、全限定类型名及源码目录。脚本记录在 ignored `target/rename-platform-namespace.py`、`target/namespace-migration.json`。
3. 同步两个 `AutoConfiguration.imports`、格式门禁脚本、当前使用文档的源码链接、依赖声明及新 JAR 启动路径。历史 `docs/session/` 保留当时名称，只在上一份记录标明后续迁移。
4. 编译前仅删除各模块的 classes/test-classes、生成源码、增量编译状态与测试报告，避免旧包类掩盖缺陷；没有运行根 `mvn clean`，保留根 `target` 内联调凭据与运行数据。命名和包路径一致性检查见 `target/check-namespace-migration.py`。
5. 首轮 verify 的业务测试通过，Java 格式检查发现新包名变长使两处测试代码需要换行；运行官方 formatter 修正。格式门禁的独立仓库验证同时发现缺少空测试包目录，增加显式 mkdir，避免依赖工作区残留目录。
6. MCP 生产测试发现原装配依赖类名排序：包名前缀从 `com` 变为 `quick` 后，官方默认 transport 先注册，与自定义 transport 冲突。为 `McpAdapterConfiguration` 显式声明 `before=McpServerStatelessWebMvcAutoConfiguration.class`，不启用 Bean 覆盖、不绕过认证。原生产协议测试先报 BeanDefinitionOverrideException，修正后通过；定向真实 RuoYi 测试也通过，记录 `target/namespace-mcp-verify.log`。
7. 业务协议、配置前缀、执行治理和权限逻辑保持原有行为；不增加仅断言替换字符串的实现镜像测试。

## 验证

- JDK 22、Maven offline 全量 `install` 通过，9 个项目均安装为 `org.dw:quick-start-boot-*`。web 15、demo 393、MCP 适配 17、RuoYi sample 31，共 **456 项，0 失败/错误/跳过**，包含真实 RuoYi 权限夹具。日志 `target/namespace-migration-accepted.log`。
- 检查 8 个 JAR 的 Maven 元数据、包路径、Boot Start-Class 与自动配置注册：新制品不含旧包类或旧内部依赖名。两个新 JAR 分别通过 demo `/actuator/health` 与真实 MCP→RuoYi 调用（10 个部门）；冒烟使用临时端口和进程，结束后清理本次进程，既有服务保持运行。脚本 `target/namespace-packaged-smoke.py`，各应用日志 `target/quick-start-boot-*-namespace-smoke.log`。
- `scripts/verify-format-guards.py` 在独立临时仓库验证三项行为通过：verify 拒绝错误格式且不改源码；hook 格式化 main/test 暂存版本且保留未暂存改动；修正后 verify 通过。日志 `target/namespace-format-guards-final.log`。
- 对全部本次暂存文件执行全局 `encoding_guard.py --check-question-runs --staged`，并执行 `git diff --cached --check`；迁移脚本严格 UTF-8 解码全部迁移文件，通过命名、旧引用和包路径一致性检查。旧名称仅保留在明确的升级示例、历史记录及 ignored 历史运行产物中。
