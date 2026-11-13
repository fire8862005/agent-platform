package quick.start.boot.agentplatform.sample.ruoyi;

import tools.jackson.databind.JsonNode;
import quick.start.boot.agentplatform.mcp.LocalDelegationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.client.RestClient;

/** 仅在用户指定的本机 sample 实例中，通过业务 API 创建并清理权限验证账号。 */
final class RuoyiLiveUsers implements AutoCloseable {

    private final RestClient admin;

    private final String baseUrl;

    private final List<String> users = new ArrayList<>();

    private final List<String> roles = new ArrayList<>();

    RuoyiLiveUsers(String baseUrl, JsonNode adminEntry) {
        this.baseUrl = baseUrl;
        admin = RestClient.builder()
            .baseUrl(baseUrl)
            .defaultHeader("Authorization", adminEntry.path("headers").path("Authorization").asString())
            .defaultHeader("clientid", adminEntry.path("headers").path("clientid").asString())
            .build();
    }

    JsonNode departments() {
        return data(admin.get().uri("/system/dept/list").retrieve().body(JsonNode.class));
    }

    Map<String, Object> create(String department, boolean allowed, String clientId, String mcpToken) {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String name = "mcp_" + suffix;
        String password = "Aa1!" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        var menuIds = new ArrayList<String>();
        if (allowed) {
            for (JsonNode menu : data(admin.get().uri("/system/menu/list").retrieve().body(JsonNode.class))) {
                if (List.of("system:dept:list", "system:dept:query").contains(menu.path("perms").asString())) {
                    menuIds.add(menu.path("menuId").asString());
                }
            }
            if (menuIds.size() != 2)
                throw new IllegalStateException("Department permissions unavailable");
        }
        data(admin.post()
            .uri("/system/role")
            .body(Map.of("roleName", name, "roleKey", name, "roleSort", 99, "dataScope", "3", "status", "0", "menuIds",
                    menuIds, "deptCheckStrictly", true, "menuCheckStrictly", true))
            .retrieve()
            .body(JsonNode.class));
        String roleId = data(admin.get().uri("/system/role/list?roleName={name}", name).retrieve().body(JsonNode.class))
            .path("rows")
            .get(0)
            .path("roleId")
            .asString();
        roles.add(roleId);
        data(admin.post()
            .uri("/system/user")
            .body(Map.of("userName", name, "nickName", name, "password", password, "deptId", department, "roleIds",
                    List.of(roleId), "status", "0", "userType", "sys_user"))
            .retrieve()
            .body(JsonNode.class));
        String userId = data(admin.get().uri("/system/user/list?userName={name}", name).retrieve().body(JsonNode.class))
            .path("rows")
            .get(0)
            .path("userId")
            .asString();
        users.add(userId);
        JsonNode login = data(RestClient.create(baseUrl)
            .post()
            .uri("/auth/login")
            .body(Map.of("username", name, "password", password, "clientId", clientId, "grantType", "password",
                    "tenantId", "000000"))
            .retrieve()
            .body(JsonNode.class));
        return Map.of("subject", userId, "tokenHash", LocalDelegationStore.tokenHash(mcpToken), "resource", "ruoyi-api",
                "headers",
                Map.of("Authorization", "Bearer " + login.path("access_token").asString(), "clientid", clientId),
                "expiresAt", java.time.Instant.now().plusSeconds(300).toString());
    }

    private JsonNode data(JsonNode response) {
        if (response == null || response.path("code").asInt() != 200) {
            throw new IllegalStateException("Live permission fixture API failed, code="
                    + (response == null ? -1 : response.path("code").asInt()));
        }
        return response.path("data");
    }

    @Override
    public void close() {
        try {
            for (String id : users)
                data(admin.delete().uri("/system/user/{id}", id).retrieve().body(JsonNode.class));
        }
        finally {
            for (String id : roles)
                data(admin.delete().uri("/system/role/{id}", id).retrieve().body(JsonNode.class));
        }
    }

}
