package quick.start.boot.agentplatform.springai;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;

/** 本次请求提供给工具选择器的可信输入快照。 */
public record AgentToolRequest(String message, Map<String, Object> context) {

    public AgentToolRequest {
        context = context == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(context));
    }

}
