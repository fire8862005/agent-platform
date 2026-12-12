package quick.start.boot.agentplatform.sample.booking;

import java.util.Map;
import java.util.Objects;
import org.springframework.ai.tool.ToolCallback;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import quick.start.boot.agentplatform.state.TaskOperationTool;

public final class BookingTool {

    public static final String NAME = "submit_confirmed_booking";

    private BookingTool() {
    }

    public static ToolCallback create(BookingService service, TaskAgentSupport<BookingTask> support) {
        return TaskOperationTool.create(NAME, "提交服务端已确认的当前订票方案；不能确认或修改约束", support, service::submit,
                result -> Map.of("phase", result.state().phase().name(), "version", result.version(), "orderId",
                        Objects.requireNonNullElse(result.state().orderId(), "")),
                1024);
    }

}
