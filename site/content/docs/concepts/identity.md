---
title: "身份与结果投影"
description: "可信身份、下游业务会话和统一查询结果。"
weight: 20
---

本仓库已经把 MDS 助手验证过的两类共性能力放进框架模块：可信 OIDC 身份解析和下游业务会话租约在 `quick-start-boot-identity`；稳定的结构化查询结果 envelope 在 `quick-start-boot-core`。MDS 助手是当前真实业务消费者，具体适配可参照 `samples/mds-assistant`。

## 可复用范围与兼容性

- 当前坐标版本为 `org.dw:quick-start-boot-identity:0.2.0-SNAPSHOT` 和 `org.dw:quick-start-boot-core:0.2.0-SNAPSHOT`。它们属于本仓库 Maven reactor；安装后可供其他本机 Maven 项目依赖，不代表已经发布到 Maven Central 或企业制品库。
- 模块遵循本仓库基线：JDK 25+、Spring Boot 4.1.2。身份模块面向 Spring Security OIDC principal 和 Servlet `HttpSession`；应用需自行配置 OAuth2/OIDC 登录、issuer/JWK、客户端、过滤器链及 CSRF/CORS。
- 该模块不能直接加入仍运行 JDK 8 的 MDS 后端。可由兼容当前基线的助手/适配服务使用，再通过现有受控业务接口访问 MDS；不得绕过 MDS 的账号映射和数据权限。

在仓库根目录安装 reactor 与这两个 SNAPSHOT 依赖到当前 Maven 本地仓库：

~~~powershell
mvn -B -ntp -DskipTests install
~~~

也可按需只安装身份和 core 模块及其 reactor 前置依赖：

~~~powershell
mvn -B -ntp -pl agent-platform-identity,agent-platform-core -am -DskipTests install
~~~

然后在兼容的业务项目中声明依赖：

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-identity</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-core</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
~~~

如业务项目与框架源码处于同一个 Maven reactor，无需先安装；直接将业务模块加入 reactor 并依赖相同版本即可。

## 身份解析与下游会话租约

应用指定唯一可信 issuer 和承载业务账号映射键的 OIDC claim。模块拒绝 issuer 不匹配、subject 缺失或 claim 缺失的 principal：

~~~java
var identities = new OidcAgentIdentityResolver(URI.create(configuredIssuer), "userId");
~~~

把下游系统创建/撤销会话的协议封装为 `BusinessSessionIssuer<T>`，其中 `T` 必须可序列化，因为租约和身份绑定存放在 Servlet session 中：

~~~java
BusinessSessionIssuer<BusinessLease> issuer = new BusinessSessionIssuer<>() {
    @Override
    public BusinessLease create(AgentIdentity identity) {
        return businessGateway.issueSession(identity);
    }

    @Override
    public void revoke(AgentIdentity identity, BusinessLease lease) {
        businessGateway.revokeSession(identity, lease);
    }
};
var sessions = new OidcBusinessSessions<>("orders", identities, issuer);
~~~

在已认证请求中用 `sessions.getOrCreate(oidcUser, httpSession)` 获取当前浏览器会话对应的租约；身份变化时旧租约先撤销再创建新租约。登出流程应调用 `sessions.revoke(httpSession)`，再失效本地浏览器 session 并按业务需要退出 IdP。模块不替应用决定哪些 URL 需要认证、哪些角色可访问、账号如何映射到业务权限；这些必须继续由应用和下游系统执行。

在 MDS 助手中，`MdsSessions` 就是适配示例：它把 OIDC 的 `userId` 映射到 MDS 账号，并通过 HMAC 签名的内部会话接口创建/撤销下游租约；映射和签名密钥属于业务适配配置，不在公共模块里硬编码。

## 结构化查询结果

`AgentQueryResult<T>` 是业务查询结果 envelope，字段为 `total`、`rows`、`source`、`capability` 和 `displayMode`：

~~~java
var result = new AgentQueryResult<>(total, rows, "mds-flows", "flow.latest", "table");
~~~

构造时要求 `total >= rows.size()`、`source`、`capability` 和 `displayMode` 非空，并将 `rows` 复制为不可变列表。三参数构造器保留并默认使用 `generic.query` 和 `table`，方便已有查询逐步迁移。业务 API 返回的行仍应使用业务 DTO；应用负责数据权限、脱敏、分页和来源标识。此类型不自动查询数据库，也不承载登录主体或授权决定。

MDS 助手用该类型承载真实流程查询结果。SSE `mds-result` 额外携带实际查询条件 `criterion`，页面据此显示本次查询条件、数量、来源和返回时间。

## 按业务能力接入只读查询

`BusinessQueryCatalog<C>` 放在 `quick-start-boot-core`，可供 MDS、OMS 等应用复用。接入时为业务能力注册稳定 ID、业务描述、业务提供的路由提示、带类型约束的参数定义和调用领域查询服务的 handler。`descriptions()` 从目录生成不含 handler 和参数校验器的不可变结构化说明，供 planner、能力清单或界面投影复用；`plannerDescription()` 也从这份说明生成包含路由提示和必填/可选参数的文本，避免应用各自重建元数据。路由提示中的领域含义、能力分类和面向用户的解释仍由业务应用决定。单参数能力可使用 `Capability.singleParameter(...)`，将已校验的参数直接绑定到业务查询方法，省去从字符串 Map 中重复取值。目录执行时校验能力 ID、参数名及其值，再由调用方按当前认证身份提供业务凭据。下游服务仍负责真实权限和数据范围。

跨接口只读查询可用 `BusinessQueryPlanExecutor<C>` 声明有依赖顺序的查询步骤。应用在服务端固定步骤、步骤间的输入映射和最终结果组装器，执行器只把每一步声明的前置结果传给它，并在一次计划执行中复用同一业务凭据。计划定义时会拒绝重复步骤 ID 和未满足的依赖。Planner 仍只选择 `BusinessQueryCatalog` 中的组合能力，不能传入步骤图、接口地址或 SQL；每个查询节点和最终 `AgentQueryResult` 仍由业务应用定义，权限由下游系统执行。

MDS 的 `flow.step.overview` 是当前组合示例：先读取流程详情，再按详情中返回的步骤标识读取步骤主数据，最后由 MDS 适配层按真实标识关联结果。流程字段、步骤字段和缺失值均来自真实接口响应。

MDS 示例在 `MdsBusinessQuery` 中注册最新版流程、流程详情、版本、部署状态、设备主数据及 CPO 查询能力，planner 提案使用显式六字段协议 `intent + capability + arguments + scope + page + reason`。能力咨询由模型按语义路由到 `assistant.capabilities`，业务查询能力 ID 和参数仍由目录白名单校验；框架不靠枚举用户问法，也不代替业务判断查询权限。`flow.step.overview` 和 `cpo.operation.overview` 是跨接口组合能力。流程列表、版本和部署状态共用 MDS 列表接口。CPO 流程详情调用 MDS 页面使用的 `/utility/cpo-flow/searchDetail`，读取对应操作、route、step、recipe、EDC 和对应 operation 配置；组合能力再用详情返回的 `stepIdent` 调用步骤主数据接口并关联。设备主数据调用 MDS 页面使用的设备读取事务，并复用 `Equipment_Search` 和下游数据权限。业务查询服务返回真实结果，缺参和未接入通过 `mds-notice` 反馈。模型输入包含能力说明和问题，业务凭据和数据由执行阶段处理。

MDS 助手的查询审计是应用适配，不是框架权限或审计平台。每次已认证查询追加 request ID、MDS 账号、planner 意图、能力、结果状态、接口来源、返回数量、耗时和错误码，不保存问题正文、模型输出、token 或业务行。现行审计存储为公共 PostgreSQL 的 `quick_ai_local.mds_audit`，与会话、知识库共用 `spring.datasource.url/username/password`；连接及 schema 配置以[数据库管理](/docs/reference/database/)为准，原独立审计库连接入口已退役。生产保留期限、访问授权、备份、删除和告警由部署及业务方配置；审计存储失败会记录错误类型和 request ID，但不改变 MDS 查询结果。

查询运行指标使用 Micrometer 记录能力、结果状态、耗时和结果数量，未知能力统一标记为 `unknown`，避免模型文本形成高基数标签。`/actuator/prometheus` 只在管理端口 `MDS_MANAGEMENT_PORT`（默认 `9095`）的 loopback 地址 `MDS_MANAGEMENT_BIND`（默认 `127.0.0.1`）开放；只暴露 `health` 和 `prometheus`，不返回 health 组件细节。指标异常同样不会改变查询响应。

MDS 业务指标额外按 `intent` 和受控 `source_group` 聚合。`source_group` 只使用 `flow`、`equipment`、`step`、`cpo`、`composite` 和 `unknown`，不会把具体接口路径作为标签。

流程定向搜索把 processId 发送给 MDS，并对返回值精确匹配；上游失败时不得改用空过滤读取全集。旧环境曾出现 Oracle Text `DRG-10599`，新契约下应如实失败并修复上游，不能扩大范围绕过。现有返回后截断 20 行不构成服务端分页保障，因此当前全局查询关闭。账号能力授权配置见[提案设计](/docs/reference/proposal-design/)。

同一进程可直接注册领域服务。已有多个消费者或独立服务边界时，可以用现有 MCP adapter 发布经过筛选的领域能力，并沿用下游授权。设备运行状态、工单进度和告警需要各自核对业务数据源与权限，再各加一组注册和验收用例。

## 当前边界

| 能力 | 模块提供 | 业务应用仍负责 |
| --- | --- | --- |
| OIDC 身份识别 | issuer/subject/账号 claim 校验；身份模型 | OIDC 登录配置、可信 issuer 配置、业务账号映射 |
| 下游会话生命周期 | 按浏览器 session 隔离租约；身份切换/显式登出时调用撤销适配器 | 下游接口协议、重试/失败告警、资源与角色授权、IdP 全局退出策略 |
| 查询结果协议 | `total / rows / source / capability / displayMode` 稳定 DTO | SQL/API 查询、租户/行级权限、脱敏、分页语义 |
| 只读能力目录 | 能力定义的结构化说明投影、planner 文本生成、白名单参数校验和调度 | 路由提示与能力分类的业务含义、意图与参数语义、执行身份、领域服务和业务权限 |
| 跨能力只读计划 | 按应用声明的依赖顺序传递步骤结果；一次执行复用业务凭据 | 业务步骤、数据映射、聚合结果、失败补偿策略和业务权限 |

下游撤销接口不可用时，应用应清除本地浏览器会话并告警，避免用户被困在登录态；但远端令牌是否已失效不能据此保证，须由下游令牌 TTL、撤销审计或持久化重试机制兜底。MDS 适配当前会继续登出并记录撤销失败日志，受限角色的真实权限矩阵仍需用受限账号另行验收。

当前 MDS 助手接入步骤主数据查询；设备列表因缺少有界服务端分页契约已移出现役目录与 HTTP 路径。历史验收曾返回设备列表 691 条、步骤主数据 811 条，这些历史结果不代表当前全局查询可用。设备实时运行状态、工单进度和告警仍需要各自的真实业务接口和权限验证。

使用或扩展前先运行：

~~~powershell
mvn -B -ntp -pl samples/mds-assistant -am verify
~~~
