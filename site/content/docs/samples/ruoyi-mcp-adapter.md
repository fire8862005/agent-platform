---
title: "普通 RuoYi 业务服务接入 MCP sample"
weight: 70
---

本例验证 `Agent 服务 → MCP 适配服务 → RuoYi REST API → 数据库`。RuoYi 保持普通业务服务，只调用现有部门 API；适配服务独立运行，不加载模型，也不依赖平台核心。模型及 Agent 治理仍在 Agent 服务中。

适配服务端用 `MethodToolCallbackProvider` 发布本地业务工具；Agent 服务端用官方 `SyncMcpToolCallbackProvider` 接收远程 MCP 工具。两者处在协议两端，不能互换。适配服务将所有 RuoYi HTTP 调用收敛到 `RuoyiApiClient`，业务工具只保留业务参数和输出白名单。

```mermaid
flowchart LR
  User[用户] --> Agent[平台 AgentClient / Runtime]
  Agent -->|Streamable HTTP /mcp| Adapter[独立 RuoYi MCP 适配服务]
  Adapter -->|HTTP + Authorization + clientid| Ruoyi[普通 RuoYi 业务服务]
  Ruoyi --> DB[(MySQL / Redis)]
```

两个固定只读工具映射到项目 `SysDeptController` 的既有接口：

| MCP 工具 | HTTP 接口 | 原有业务权限 |
| --- | --- | --- |
| `ruoyi_list_departments(deptName?)` | `GET /system/dept/list` | `system:dept:list` |
| `ruoyi_get_department(deptId)` | `GET /system/dept/{deptId}` | `system:dept:query`，并检查部门数据范围 |

目标地址由适配服务配置，业务凭据由每次请求的可信身份解析，不作为模型参数。输出仅含 `deptId / parentId / deptName / status`，不透传电话、邮箱或完整 VO。列表最多交付 50 条，返回 `total / truncated` 明示截断；该接口本身不分页，适配服务仍会读取上游完整列表。HTTP 错误、重定向、HTTP 200 中的业务失败、缺失数据和结构异常均作为 MCP 工具失败处理。

扩展时按业务域增加工具类，共用 `RuoyiApiClient`；不要增加一个接收任意 URI 的通用工具。多个接口的组合应建模为有业务含义的组合工具，固定允许调用的接口、输入输出和预算，再由服务端完成编排。

## 启动已有 RuoYi

已有普通 RuoYi 服务可直接跳到认证步骤，只需调整 URL 和账号。本例不使用 RuoYi 自带的 AI/MCP 功能，不要求 RuoYi 与平台使用相同 Spring AI/Boot 版本。

在平台根目录运行，Java/Maven 使用 JDK 25：

```powershell
$env:JAVA_HOME = 'C:/Users/roggie/.jdks/corretto-22.0.2'
$env:Path = "$env:JAVA_HOME/bin;$env:Path"
$env:RUOYI_PROJECT_ROOT = 'D:/code/java/personal/RuoYi-Vue-Plus'
docker compose -f samples/ruoyi-mcp-adapter/compose.yml up -d --wait
mvn -f "$env:RUOYI_PROJECT_ROOT/pom.xml" -pl ruoyi-admin -am package '-DskipTests'
./samples/ruoyi-mcp-adapter/start-ruoyi.ps1 -RuoyiRoot $env:RUOYI_PROJECT_ROOT
```

Compose 创建本例专用 MySQL `13306` 和 Redis `16379`，仅绑定本机，使用独立数据卷。原项目 SQL 只读挂载，以 UTF-8 导入；不使用已有 PostgreSQL 容器。启动脚本让 RuoYi 监听 `127.0.0.1:18080`，关闭它的 MCP Server/Client、Snail AI、任务及工作流定时扫描。日志位于平台 `target/ruoyi-live/`。所有覆盖仅针对本例进程，不修改 RuoYi 源码或配置。

该实例关闭验证码和接口加密以便本机脚本登录，保留登录、`clientid`、权限与数据范围检查。样例数据库使用固定测试凭据 `ruoyi_sample`，仅用于此独立本机环境。

## 认证并运行适配服务

在另一个 PowerShell 7（Windows）终端配置 JDK，使用初始化数据的 `admin / admin123` 登录；也可用 `-Username / -TenantId / -ClientId` 选择自己的账号、租户和客户端：

```powershell
$password = Read-Host 'RuoYi password' -AsSecureString
./samples/ruoyi-mcp-adapter/connect-ruoyi.ps1 -Password $password
mvn -pl samples/ruoyi-mcp-adapter -am package '-DskipTests'
java -jar samples/ruoyi-mcp-adapter/target/quick-start-boot-agent-ruoyi-mcp-adapter-sample-0.2.0-SNAPSHOT.jar
```

登录脚本通过 RuoYi `/auth/login` 和 `/system/user/getInfo` 建立业务身份，生成独立的随机 MCP Bearer token；**RuoYi token 不用作 MCP token**。服务端委托文件只保存 MCP token 的 SHA-256、已登录主体、对应 RuoYi 凭据及有效期，默认位于 ignored `target/ruoyi-live/delegations.json`，ACL 仅允许当前 Windows 用户访问。脚本使用互斥锁和文件替换更新记录。MCP token 只放入当前终端 `RUOYI_MCP_TOKEN / SAMPLE_MCP_TOKEN`，不会打印；RuoYi 凭据存储于这个受保护的本机文件，不进入模型。

适配进程默认使用 `local` profile，读取脚本设置的 `MCP_DELEGATIONS_FILE`。身份与凭据委托由可复用的 [通用 MCP 适配模块](/docs/architecture/modules/mcp-adapter/) 提供，RuoYi 只保留登录脚本、部门接口映射和响应解析。每个 MCP HTTP 请求经 Spring Security Resource Server 校验，通过官方 transport context 绑定可信主体。缺失、未知、过期或撤销的委托返回 401；伪造 `_meta.userId/authorization` 不影响身份。出站请求逐次设置认证头，共享 `RestClient` 不保存用户凭据。

委托最多有效 15 分钟，不超过登录返回的 token 有效期。到期后重新运行登录脚本；同一主体旧 MCP token 随即撤销，适配服务无需重启。demo 的环境变量在 JVM 启动时读取，重新登录后需从该终端重启 demo；生产应用的 resolver 则应从实际凭据服务按次获取新 token。删除委托记录会在下一次请求生效；已在执行的请求不会被追溯撤回。RuoYi token 提前失效或权限变更时，仍以 RuoYi 当前授权结果为准，不回退管理员身份、不自动用密码重登或重试越权请求。

本机文件是受信任操作员维护的联调凭据库，不能开放给终端用户编辑。旧的 `authorization/clientId` 平铺格式已替换为通用 `resource/headers` 格式；升级后重新运行登录脚本。

## 生产接入链路

同一个 JAR 显式启用 `production` profile：

```powershell
# 由企业部署配置与 Secret 注入，不提交真实凭据。
$env:MCP_ISSUER = 'https://identity.example'
$env:MCP_AUDIENCE = 'ruoyi-mcp'
$env:MCP_CREDENTIAL_BROKER_URI = 'https://credentials.example/delegations/resolve'
$env:RUOYI_BASE_URL = 'https://business.example'
# MCP_CREDENTIAL_BROKER_TOKEN 由 Secret 注入。
java -jar samples/ruoyi-mcp-adapter/target/quick-start-boot-agent-ruoyi-mcp-adapter-sample-0.2.0-SNAPSHOT.jar --spring.profiles.active=production
```

链路为 `用户身份 → Agent 持有面向 ruoyi-mcp 的 JWT → MCP 入口 → 凭据 broker → RuoYi 用户 token → 业务 API`。JWT 需含 `scope: mcp.invoke`。broker 的请求资源固定为 `ruoyi-api`，返回该用户对应的 `headers.Authorization / headers.clientid`、有效期及身份绑定字段；完整契约和替换企业 SDK 的扩展点见 [通用模块生产说明](/docs/architecture/modules/mcp-adapter/#%E7%94%9F%E4%BA%A7%E6%8E%A5%E5%85%A5)。RuoYi 最终校验接口与数据权限。

生产模式不读取本机文件，不使用本机随机 MCP token，也不回退管理员。默认仅监听 `127.0.0.1`，由可信 HTTPS 入口转发；容器场景显式设置 `MCP_BIND_ADDRESS`。企业 IdP、用户授权关系、凭据 broker 和 TLS 需部署提供，生产协议测试并不代表已接通企业环境。

## 接入平台 Agent 服务

在平台根目录安装 demo 依赖，再复用已有 MCP profile：

```powershell
mvn -pl agent-platform-app -am install '-DskipTests'
mvn -f agent-platform-app/pom.xml spring-boot:run '-Dspring-boot.run.profiles=mcp-example'
```

demo 使用既有 Ollama 模型配置，按本机环境设置模型地址和名称。调用：

```powershell
$body = @{message = '使用工具查询研发部门，说明查询结果'} | ConvertTo-Json
Invoke-RestMethod http://127.0.0.1:18180/api/examples/mcp -Method Post `
  -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

成功调用应包含 `executionId`、`TOOL_RESULT_AVAILABLE` 和成功的 `ToolEvidence`；是否实际调用工具取决于模型。没有调用工具时不会伪造成功证据。

上面的 demo 已使用公共 `quick-start-boot-agent-mcp-client`，登录脚本同时设置 `MCP_SUBJECT_ID / MCP_TENANT_ID / MCP_TOKEN_EXPIRES_AT`，每次执行/订阅按可信主体重新获取 token 并创建连接，执行结束或取消后回收。地址默认 `http://127.0.0.1:18081`，可用 `SAMPLE_MCP_BASE_URL` 覆盖。工具白名单默认两个部门工具，名称加 `business__` 前缀；`/api/examples/mcp/stream` 提供流式交付。

这是只监听本机的单操作者示例。多用户应用必须从认证入口建立身份，以自己的 `McpTokenResolver` 替换 demo 配置，并隔离会话记忆；不能向所有 HTTP 用户提供固定操作者身份。生产链路见[架构文档](/docs/architecture/request-lifecycle/#mcp-接入)，客户端配置见 [MCP 客户端模块](/docs/architecture/modules/mcp-client/)。RuoYi 登录和角色逻辑不进入框架核心。

## 确定性验证

不需要在线大模型。以下契约测试使用普通 RuoYi HTTP 替身和固定模型 HTTP 响应，MCP Server/Client、Spring AI 模型客户端、工具循环与平台治理都是真实实现：

```powershell
mvn -pl samples/ruoyi-mcp-adapter -am test '-Dtest=RuoyiMcpAdapterTest,RuoyiAdapterConfigurationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

真实 RuoYi 启动后，在已运行 `connect-ruoyi.ps1` 的终端执行：

```powershell
mvn -pl samples/ruoyi-mcp-adapter -am test '-Dtest=RuoyiLiveIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

真实测试读取 `RUOYI_BASE_URL / MCP_DELEGATIONS_FILE / RUOYI_MCP_TOKEN`，验证真实部门查询以及错误 `clientid` 不能绕过业务认证。仅模型 HTTP 响应使用替身，不评估真实模型的理解和工具选择能力。未设置 `RUOYI_BASE_URL` 时真实测试跳过；设置后连接、认证或查询失败均报告测试失败。

对上文独立本机实例，可额外设置 `$env:RUOYI_LIVE_PERMISSION_FIXTURES='true'` 再运行真实测试。该测试通过管理员业务 API 临时创建两组角色和用户，验证本部门范围、跨部门详情拒绝、缺少接口权限拒绝，并在结束时删除本次账号及角色。不要对未知业务实例启用这个夹具开关。

停止 Java 服务使用其终端 `Ctrl+C`。停止 sample 容器并保留数据库：

```powershell
docker compose -f samples/ruoyi-mcp-adapter/compose.yml stop
```
