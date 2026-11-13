package quick.start.boot.agentplatform.sample.ruoyi;

import tools.jackson.databind.JsonNode;
import quick.start.boot.agentplatform.mcp.BusinessCredentials;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.chat.model.ToolContext;

/** 固定的只读业务接口映射；凭据、目标地址和任意 HTTP 路径均不进入工具参数。 */
public final class RuoyiDepartmentTools {

    private final RuoyiApiClient client;

    public RuoyiDepartmentTools(RuoyiApiClient client) {
        this.client = client;
    }

    @Tool(name = "ruoyi_list_departments", description = "查询当前业务凭据有权访问的 RuoYi 部门，最多返回 50 条；只读")
    public DepartmentList listDepartments(@ToolParam(description = "部门名称筛选，可省略", required = false) String deptName,
            ToolContext context) {
        JsonNode data = client.get(BusinessCredentials.from(context), uri -> {
            var path = uri.path("/system/dept/list");
            if (deptName != null && !deptName.isBlank()) {
                path.queryParam("deptName", "{name}");
                return path.build(deptName);
            }
            return path.build();
        });
        if (!data.isArray()) {
            throw new IllegalStateException("RuoYi department list has an invalid shape");
        }
        var departments = new ArrayList<Department>();
        for (int i = 0; i < Math.min(data.size(), 50); i++) {
            departments.add(department(data.get(i)));
        }
        return new DepartmentList(List.copyOf(departments), data.size(), data.size() > 50);
    }

    @Tool(name = "ruoyi_get_department", description = "按部门 ID 查询 RuoYi 部门详情，保留业务服务的数据权限检查；只读")
    public Department getDepartment(@ToolParam(description = "部门 ID，必须为正整数") long deptId, ToolContext context) {
        if (deptId <= 0) {
            throw new IllegalArgumentException("deptId must be positive");
        }
        return department(client.get(BusinessCredentials.from(context), "/system/dept/{deptId}", deptId));
    }

    private Department department(JsonNode data) {
        if (!data.isObject() || data.path("deptId").asString("").isBlank() || !data.path("deptName").isString()) {
            throw new IllegalStateException("RuoYi department missing or response invalid");
        }
        // 输出字段白名单：不把 phone、email 等原始业务字段自动暴露给模型或平台 evidence。
        return new Department(data.path("deptId").asString(), data.path("parentId").asString(null),
                data.path("deptName").asString(), data.path("status").asString(null));
    }

    public record Department(String deptId, String parentId, String deptName, String status) {
    }

    public record DepartmentList(List<Department> departments, int total, boolean truncated) {
    }

}
