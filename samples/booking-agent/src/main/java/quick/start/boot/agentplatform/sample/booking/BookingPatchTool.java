package quick.start.boot.agentplatform.sample.booking;

import java.util.Objects;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import quick.start.boot.agentplatform.sample.booking.BookingTask.ConstraintPatch;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import quick.start.boot.agentplatform.state.TaskStatePatchAccess;
import quick.start.boot.agentplatform.state.TaskStatePatchToolSupport;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;

/**
 * Only proposes booking constraint updates; trusted owner, version, and domain review
 * stay server-side.
 */
public final class BookingPatchTool {

    public static final String NAME = "amend_booking_constraints";

    private static final int MAX_INPUT_CHARS = 1024;

    private static final int MAX_OUTPUT_CHARS = 2048;

    private static final ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    private BookingPatchTool() {
    }

    public static ToolCallback create(BookingService service, TaskAgentSupport<BookingTask> support) {
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(support, "support");
        TaskStatePatchAccess<BookingTask, ConstraintPatch> patches = support.statePatches(BookingTask.class,
                service.amendmentReviewer());
        return TaskStatePatchToolSupport.proposalTool(NAME,
                "Propose only the booking fields explicitly mentioned by the user; include verbatim evidence for every field.",
                service.amendmentProposalValidator(), JSON, support, patches,
                new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS));
    }

}
