package quick.start.boot.agentplatform.sample.booking;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.state.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;

/** 无网络、无支付的可重复演示；确定性模型用于展示原生工具循环。 */
public final class BookingDemo {

    private BookingDemo() {
    }

    public static void main(String[] args) throws Exception {
        Path workspace = Path.of("target", "booking-demo").toAbsolutePath().normalize();
        Files.createDirectories(workspace);
        Clock clock = Clock.systemUTC();
        var json = new ObjectMapper().findAndRegisterModules();
        var store = new JdbcTaskStateStore<>(database(workspace.resolve("tasks"), "task-state-schema.sql"), json,
                BookingTask.class);
        var airline = new JdbcAirlineSimulator(database(workspace.resolve("airline"), "airline-schema.sql"), clock);
        var key = new TaskKey("demo-tenant", "demo-user", "demo-trip");
        var service = new BookingService(store, airline, clock);
        var trip = new Trip(LocalDate.now(clock).plusDays(30), "SHA", "PEK");
        var state = service.create(key, new Constraints(trip, new BigDecimal("1800.00")));
        if (state.state().operationKey() == null) {
            var offer = new Offer("demo-flight", state.state().constraints().trip(), new BigDecimal("1600.00"),
                    clock.instant().plusSeconds(3600));
            airline.publish(offer);
            var quote = service.select(key, new Selection(state.version(), offer.offerId()));
            System.out.println("演示程序模拟用户确认方案；此步骤不交给模型。");
            service.confirm(key, quote.version());
            var agent = new BookingAgent(new BookingAgent.Dependencies(key, store, service), scriptedModel());
            agent.answer("demo-conversation", "提交已确认方案");
        }
        var result = service.reconcile(key);
        System.out.println(json.writeValueAsString(
                Map.of("workspace", workspace.toString(), "version", result.version(), "state", result.state())));
    }

    private static ChatModel scriptedModel() {
        return prompt -> {
            boolean completed = prompt.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance);
            var message = completed ? new AssistantMessage("已调用工具，请以服务端任务状态为准。")
                    : AssistantMessage.builder()
                        .content("")
                        .toolCalls(
                                List.of(new AssistantMessage.ToolCall("demo-call", "function", BookingTool.NAME, "{}")))
                        .build();
            return new ChatResponse(List.of(new Generation(message)));
        };
    }

    private static JdbcTemplate database(Path file, String schema) {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + file);
        new ResourceDatabasePopulator(new ClassPathResource(schema)).execute(source);
        return new JdbcTemplate(source);
    }

}
