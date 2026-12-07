package quick.start.boot.mdsassistant;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;

/** 显式导出命令；普通单元测试不会写评测产物。 */
@EnabledIfSystemProperty(named = "mds.export-planner-fixture", matches = "true")
class MdsPlannerFixtureExportTest {

    @Test
    void exportProductionPlannerMessages() throws Exception {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                "{\"intent\":\"CAPABILITY_DISCOVERY\",\"capability\":\"assistant.capabilities\",\"arguments\":{},\"scope\":\"NONE\",\"page\":null,\"reason\":null}")))));
        var history = new JdbcMdsConversationStore.Turn("__HISTORY_QUESTION__", "__HISTORY_ANSWER__", Instant.EPOCH);
        MdsPlannerContextTest.business(model, 8192)
            .run("__EVAL_QUESTION__", () -> "", List.of(history), null, capability -> {
            });
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        var messages = prompt.getValue()
            .getInstructions()
            .stream()
            .map(message -> Map.of("role", message.getMessageType().name().toLowerCase(Locale.ROOT), "content",
                    message.getText()
                        .replace("用户：" + history.question() + "\n助手：" + history.answer(), "__EVAL_HISTORY__")))
            .toList();
        var output = Path.of("target/mds-proposal-eval/planner-fixture.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, new ObjectMapper().writeValueAsString(Map.of("messages", messages)),
                java.nio.charset.StandardCharsets.UTF_8);
    }

}
