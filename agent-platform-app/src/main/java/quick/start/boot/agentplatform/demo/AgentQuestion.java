package quick.start.boot.agentplatform.demo;

import java.util.Map;

/** toolGroup 仅选择演示场景，不代表身份或授权。 */
public record AgentQuestion(String message, String toolGroup) {

    public Map<String, Object> toolContext() {
        return toolGroup == null ? Map.of() : Map.of("toolGroup", toolGroup);
    }

}
