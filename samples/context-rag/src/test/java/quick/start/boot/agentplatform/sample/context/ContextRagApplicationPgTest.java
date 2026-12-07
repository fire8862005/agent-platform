package quick.start.boot.agentplatform.sample.context;

import java.util.List;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
@EnabledIfEnvironmentVariable(named = "MDS_STORAGE_PG_TEST", matches = "true")
class ContextRagApplicationPgTest {

    @Test
    void memoryCommandReopensPostgresHistory(CapturedOutput output) throws Exception {
        String prefix = System.getenv("AGENT_PG_TEST_SCHEMA");
        if (prefix == null || !prefix.matches("agent_test_[a-f0-9]{8}"))
            throw new IllegalArgumentException("Dedicated test schema required");
        var environment = new MockEnvironment().withProperty("sample.mode", "memory")
            .withProperty("spring.datasource.url", System.getenv("AGENT_PG_TEST_URL"))
            .withProperty("spring.datasource.username", System.getenv("AGENT_PG_TEST_USER"))
            .withProperty("spring.datasource.password", System.getenv("AGENT_PG_TEST_PASSWORD"))
            .withProperty("sample.memory.schema", prefix + "_memory");
        ChatModel model = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage("messages=" + prompt.getInstructions().size()))));
        for (String question : List.of("first", "second")) {
            environment.withProperty("sample.question", question);
            new ContextRagApplication()
                .sample(environment, model, new KnowledgeIndexTest.LexicalEmbeddings(), new ObjectMapper())
                .run();
        }
        assertThat(output).contains("messages=1", "messages=3");
    }

}
