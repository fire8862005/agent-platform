package quick.start.boot.agentplatform.sample.booking;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.core.JacksonException;
import java.util.Map;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import quick.start.boot.agentplatform.state.TaskAgentSupport;

/** 工具只提交服务端绑定任务；身份、预算和确认均不接受模型参数。 */
public final class BookingTool {

    public static final String NAME = "submit_confirmed_booking";

    private static final int MAX_INPUT_CHARS = 128;

    private static final int MAX_OUTPUT_CHARS = 1024;

    private static final ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private BookingTool() {
    }

    public static ToolCallback create(BookingService service, TaskAgentSupport<BookingTask> support) {
        ToolCallback tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                    .name(NAME)
                    .description("提交服务端已确认的当前订票方案；不能确认或修改约束")
                    .inputSchema("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}")
                    .build();
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                long version = support.observedVersion(context);
                var result = service.submit(support.owner(context), version);
                return encode(Map.of("phase", result.state().phase().name(), "version", result.version(), "orderId",
                        java.util.Objects.requireNonNullElse(result.state().orderId(), "")));
            }
        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS),
                        BookingTool::authorize, java.util.function.UnaryOperator.identity()));
    }

    private static void authorize(String input, ToolContext context) {
        BookingTask.require(context != null, "task context required");
        try {
            var parsed = JSON.readTree(input);
            BookingTask.require(parsed.isObject() && parsed.isEmpty(), "only an empty JSON object is accepted");
        }
        catch (JacksonException invalid) {
            throw new IllegalArgumentException("invalid tool JSON", invalid);
        }
    }

    private static String encode(Map<String, Object> value) {
        try {
            return JSON.writeValueAsString(value);
        }
        catch (JacksonException invalid) {
            throw new IllegalStateException("cannot encode result", invalid);
        }
    }

}
