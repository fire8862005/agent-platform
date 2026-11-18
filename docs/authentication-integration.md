# 认证主体接入

框架不创建登录系统，也不读取或验证 JWT。认证由现有业务应用完成，Agent 框架只接收认证成功后的主体，并把它绑定到任务所有者。

当前接入点分成两层：

1. `TaskOwnerResolver` 是 HTTP 边界的身份映射 SPI。它把 Spring MVC 的 `Principal` 映射成 `TaskKey(tenant, subject, taskId)`。
2. `TaskAccessAuthorizer` 是任务 ACL 钩子。它在 owner 映射后执行，应用可以调用现有权限服务、租户策略或资源授权接口；拒绝时抛出应用自己的安全异常。

业务 Agent 也可以绕过 HTTP，直接在已认证服务层用 `TaskKey` 创建 `BookingAgent`/`TaskAgentSupport`。模型不能传入 owner、tenant 或 subject；工具上下文只由服务端构造。

## Spring Security JWT 示例

业务应用自行引入 Spring Security Resource Server，然后替换 demo 的固定 owner Bean：

```java
@Bean
TaskOwnerResolver taskOwnerResolver() {
    return principal -> {
        if (!(principal instanceof JwtAuthenticationToken authentication)
                || !authentication.isAuthenticated()) {
            throw new AccessDeniedException("authenticated principal is required");
        }
        Jwt jwt = authentication.getToken();
        String tenant = Objects.requireNonNull(jwt.getClaimAsString("tenant_id"), "tenant_id");
        return new TaskKey(tenant, jwt.getSubject(), "booking-assistant");
    };
}

@Bean
TaskAccessAuthorizer taskAccessAuthorizer(BookingAcl acl) {
    return (principal, task) -> acl.requireCanReadAndAmend(principal, task.tenant(), task.subject(), task.taskId());
}
```

## Sa-Token 接入

框架不直接依赖 Sa-Token。业务应用先按自己的 Sa-Token Filter/Interceptor 完成登录态、Token、踢人和权限校验，再在 resolver 中读取当前主体即可：

```java
@Bean
TaskOwnerResolver taskOwnerResolver(TenantDirectory tenants) {
    return ignored -> {
        if (!StpUtil.isLogin()) {
            throw new NotLoginException("login required");
        }
        String subject = StpUtil.getLoginIdAsString();
        return new TaskKey(tenants.tenantOf(subject), subject, "booking-assistant");
    };
}

@Bean
TaskAccessAuthorizer taskAccessAuthorizer(BookingAcl acl) {
    return (ignored, task) -> acl.requireCanReadAndAmend(task.tenant(), task.subject(), task.taskId());
}
```

如果企业使用自建认证，只需把 `StpUtil` 换成应用自己的 `AuthContext.current()`、网关主体解析器或会话服务；若调用链已经在认证后的业务服务中，也可以跳过 HTTP SPI，直接用认证服务返回的 `TaskKey` 创建 `BookingAgent`/`TaskAgentSupport`。不需要修改 `TaskStateStore`、补丁工具或 Agent Runtime。

生产应用还应在数据库查询和外部副作用入口重复执行租户/任务 ACL，不能只依赖 UI 或模型提示。

demo 使用固定 owner 和 `allowAll()` 仅为了本地演示；它不代表生产认证配置。
