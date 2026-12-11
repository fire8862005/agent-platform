---
title: RuoYi MCP：把已有业务能力交给 Agent
description: 跟着一次部门查询，接通 Agent、MCP 适配服务与 RuoYi，并保留当前用户的业务权限。
weight: 70
linkTitle: RuoYi MCP 适配
---

> 用户：查一下研发部门的基本信息。

如果 RuoYi 已经能查询部门，就不必再造一套业务服务。这个样例在它外面增加一个 MCP 适配层，把固定的部门操作介绍给 Agent；真正的数据和权限仍由 RuoYi 处理。

阅读前，建议先看[HTTP 客户工具](/docs/samples/remote-sample/)理解服务适配。这里再增加 MCP 的工具发现、调用协议，以及当前用户凭据的桥接。

## 一次查询经过三个应用

Agent 应用运行模型，负责理解用户和选择工具。适配服务不运行模型，它把工具发布出来、验证入站身份，并带着对应用户的 RuoYi 凭据请求原 API。原 RuoYi 继续检查接口权限和部门数据范围。

~~~mermaid
flowchart TD
  U[用户] --> A[Agent 理解问题并选工具]
  A -->|MCP| P[适配服务验证身份与桥接凭据]
  P -->|HTTP| R[RuoYi 查询部门并执行权限]
  R --> D[允许公开的部门字段]
  D --> A
~~~

服务端的 `MethodToolCallbackProvider` 发布本地方法；Agent 端的 `SyncMcpToolCallbackProvider` 接收远程工具。它们在协议两端，职责不同。

工具只开放两个业务操作，集中通过 `RuoyiApiClient` 请求下游：

| 工具 | 固定接口 | 原有权限 |
| --- | --- | --- |
| ruoyi_list_departments(deptName?) | GET /system/dept/list | system:dept:list |
| ruoyi_get_department(deptId) | GET /system/dept/{deptId} | system:dept:query，并检查数据范围 |

结果仅投影 `deptId/parentId/deptName/status`，不返回电话、邮箱或完整 VO。列表最多交付 50 条，并说明 `total/truncated`；上游接口没有分页，因此仍会读取完整列表。扩展组合工具时，要另外设计读取预算，不能把显示截断当作读取上限。

## 先准备能直接访问的 RuoYi {#启动已有-ruoyi}

已有服务可以直接进入下一节，只需调整地址和账号。需要使用仓库的本地实例时，下面的终端用对应 RuoYi 项目的 JDK 构建；后续平台和适配器终端使用 JDK 25。

~~~powershell
$env:JAVA_HOME = 'C:/Users/roggie/.jdks/corretto-22.0.2'
$env:Path = "$env:JAVA_HOME/bin;$env:Path"
$env:RUOYI_PROJECT_ROOT = 'D:/code/java/personal/RuoYi-Vue-Plus'
docker compose -f samples/ruoyi-mcp-adapter/compose.yml up -d --wait
mvn -f "$env:RUOYI_PROJECT_ROOT/pom.xml" -pl ruoyi-admin -am package '-DskipTests'
./samples/ruoyi-mcp-adapter/start-ruoyi.ps1 -RuoyiRoot $env:RUOYI_PROJECT_ROOT
~~~

Compose 创建专用 MySQL 13306 和 Redis 16379，仅绑定本机、使用独立卷。启动脚本让 RuoYi 监听 `127.0.0.1:18080`，覆盖只作用于本例进程，不修改原项目源码或配置；日志在 `target/ruoyi-live/`。

这个本地实例关闭验证码和接口加密，保留登录、clientid、权限和数据范围检查。测试库使用固定凭据 `ruoyi_sample`；现有 RuoYi 可以继续采用自己的版本，不要求与平台共用 Spring AI 或 Boot。

## 登录一次，建立用户委托 {#认证并运行适配服务}

在另一个 PowerShell 7 终端配置 JDK 25，例如先运行 `. ./scripts/use-jdk25.ps1`。初始化实例可用 `admin/admin123`；脚本也支持 `-Username/-TenantId/-ClientId` 选择已有身份。

~~~powershell
$password = Read-Host 'RuoYi password' -AsSecureString
./samples/ruoyi-mcp-adapter/connect-ruoyi.ps1 -Password $password
mvn -pl samples/ruoyi-mcp-adapter -am package '-DskipTests'
java -jar samples/ruoyi-mcp-adapter/target/quick-start-boot-agent-ruoyi-mcp-adapter-sample-0.2.0-SNAPSHOT.jar
~~~

这里有两个凭据：RuoYi 登录返回的业务 token 用于访问原 API；脚本另生成随机 MCP Bearer token，用于进入适配服务。它们不会混用，RuoYi 凭据也不会进入模型参数。

适配进程默认以 `local` profile 读取委托文件。每个 HTTP 请求由 Spring Security Resource Server 验证身份，再绑定官方 transport context；工具参数里伪造 `_meta.userId` 或 authorization 不会改变身份。共享 RestClient 不保存用户凭据，出站认证头按请求设置。

委托最多有效十五分钟，不超过业务 token 期限。到期后重新运行登录脚本；旧 MCP token 随即撤销，适配服务不必重启。Agent Demo 在 JVM 启动时读取环境变量，所以重新登录后要从同一终端重启它。

> [!DETAILS] 本机委托文件怎样保存与撤销
> 默认文件为 ignored 的 `target/ruoyi-live/delegations.json`，ACL 仅允许当前 Windows 用户。记录包含 MCP token 的 SHA-256、可信主体、对应资源凭据及有效期；脚本用互斥锁和文件替换更新。
>
> MCP token 只写入当前终端 `RUOYI_MCP_TOKEN/SAMPLE_MCP_TOKEN`，不打印。该文件由可信本机操作员维护，不对终端用户开放。旧 authorization/clientId 平铺格式已改成 resource/headers，升级后重新登录生成。
>
> 委托缺失、未知、过期或撤销返回 401。删除记录在下一次调用生效，已在执行的请求不会被追溯撤回。RuoYi token 提前失效或权限变化时，以其当前授权为准，不回退管理员、不自动用密码重登或重试越权请求。

## 让平台 Agent 发现并调用工具 {#接入平台-agent-服务}

在登录脚本已设置环境变量的终端安装 demo 依赖，启动已有 MCP profile：

~~~powershell
mvn -pl agent-platform-app -am install '-DskipTests'
mvn -f agent-platform-app/pom.xml spring-boot:run '-Dspring-boot.run.profiles=mcp-example'
~~~

这个 Demo 沿用 Ollama 配置，需要自己的模型地址和名称。服务启动后，在同一登录环境中提交部门问题：

~~~powershell
$body = @{message = '使用工具查询研发部门，说明查询结果'} | ConvertTo-Json
Invoke-RestMethod http://127.0.0.1:18180/api/examples/mcp -Method Post `
  -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
~~~

若模型实际调用工具，响应应包含 `executionId`、`TOOL_RESULT_AVAILABLE` 和成功的 `ToolEvidence`。模型也可能不调用；此时不能把一段自然语言回答当作已经完成部门查询。

公共 MCP 客户端按可信主体获取 token、创建连接，在执行结束或取消时回收。地址默认 `http://127.0.0.1:18081`，可由 `SAMPLE_MCP_BASE_URL` 覆盖；工具白名单为两个部门工具，名称带 `business__` 前缀，流式入口为 `/api/examples/mcp/stream`。

这个本机 Demo 是单操作者模型。多用户应用要从认证入口建立身份，用自己的 `McpTokenResolver` 按次解析凭据，并隔离会话记忆；不能把固定操作者提供给所有 HTTP 用户。

## 分别验证协议和真实权限 {#确定性验证}

先运行不依赖在线大模型的契约测试。下游 HTTP 和模型响应使用替身，MCP 两端、Spring AI 客户端、工具循环和平台治理使用真实实现：

~~~powershell
mvn -pl samples/ruoyi-mcp-adapter -am test '-Dtest=RuoyiMcpAdapterTest,RuoyiAdapterConfigurationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
~~~

真实 RuoYi 启动并登录后，再运行集成测试：

~~~powershell
mvn -pl samples/ruoyi-mcp-adapter -am test '-Dtest=RuoyiLiveIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
~~~

测试读取 `RUOYI_BASE_URL/MCP_DELEGATIONS_FILE/RUOYI_MCP_TOKEN`，检查部门查询及错误 clientid。未设置地址会跳过，设置后连接或认证失败则报错；真实模型理解能力仍需另验。

> [!DETAILS] 仅对独立本地实例：权限夹具
> 可设置 `$env:RUOYI_LIVE_PERMISSION_FIXTURES='true'`，测试临时创建两组角色和用户，检查本部门范围、跨部门详情拒绝和接口权限拒绝，结束时删除本轮账号与角色。该开关会修改测试实例，不能对未知业务系统启用。

停止 Java 服务用其终端 Ctrl+C；停止容器并保留数据：

~~~powershell
docker compose -f samples/ruoyi-mcp-adapter/compose.yml stop
~~~

## 接企业环境时，替换凭据来源 {#生产接入链路}

本机委托文件便于联调；生产改由可信 issuer 验证 JWT，再向凭据 broker 取得同一用户的 RuoYi token。显式启用 production profile：

~~~powershell
# 由企业部署配置与 Secret 注入，不提交真实凭据。
$env:MCP_ISSUER = 'https://identity.example'
$env:MCP_AUDIENCE = 'ruoyi-mcp'
$env:MCP_CREDENTIAL_BROKER_URI = 'https://credentials.example/delegations/resolve'
$env:RUOYI_BASE_URL = 'https://business.example'
# MCP_CREDENTIAL_BROKER_TOKEN 由 Secret 注入。
java -jar samples/ruoyi-mcp-adapter/target/quick-start-boot-agent-ruoyi-mcp-adapter-sample-0.2.0-SNAPSHOT.jar --spring.profiles.active=production
~~~

JWT 需要 `mcp.invoke` scope，broker 的请求资源固定为 `ruoyi-api`，返回身份绑定、期限及 `headers.Authorization/headers.clientid`。生产不读本机文件或使用本机随机 token，也不回退管理员；企业 IdP、broker、授权与 TLS 由部署提供。

默认仅监听本机，由可信 HTTPS 入口转发；容器场景显式设置 `MCP_BIND_ADDRESS`。完整契约见[通用 MCP 适配模块](/docs/architecture/modules/mcp-adapter/#生产接入)，Agent 侧接线见[MCP 客户端模块](/docs/architecture/modules/mcp-client/)与[MCP 架构](/docs/architecture/request-lifecycle/#mcp-接入)。

扩展新的业务域时，共用 `RuoyiApiClient`，为每项工具固定接口、输入、输出及预算。HTTP 错误、重定向、HTTP 200 中的业务失败、缺失数据与结构异常都应作为工具失败；不增加接收任意 URI 的通用工具。这样 MCP 连接起来的，才是一项含义明确且权限可核对的业务能力。
