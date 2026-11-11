package quick.start.boot.agentplatform.sample.context;

import java.nio.file.Path;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ContextRagApplicationTest {

    @TempDir
    Path workspace;

    @Test
    void helpNeedsNoModelCalls(CapturedOutput output) throws Exception {
        run("help", "rag", prompt -> {
            throw new AssertionError("model must not run");
        });
        assertThat(output).contains("--sample.mode=memory|rag|handoff");
    }

    @Test
    void memoryCommandReloadsItsFileStore(CapturedOutput output) throws Exception {
        ChatModel model = prompt -> response("messages=" + prompt.getInstructions().size());
        run("memory", "first", model);
        run("memory", "second", model);
        assertThat(output).contains("messages=1", "messages=3");
    }

    @Test
    void ragCommandReportsRetrievedSources(CapturedOutput output) throws Exception {
        run("rag", "rag", prompt -> response("sample answer"));
        assertThat(output).contains("sample answer", "rag-guide", "retrievedSources");
    }

    @Test
    void handoffCommandUsesTheConfiguredRuntimeAndStructuredBrief(CapturedOutput output) throws Exception {
        ChatModel model = prompt -> {
            if (prompt.getUserMessage().getText().startsWith("{")) {
                try {
                    String id = new ObjectMapper().readTree(prompt.getUserMessage().getText())
                        .get("references")
                        .get(0)
                        .get("id")
                        .asText();
                    return response("{\"summary\":\"research result\",\"sourceIds\":[\"" + id + "\"]}");
                }
                catch (Exception error) {
                    throw new AssertionError(error);
                }
            }
            if (prompt.getInstructions().getLast() instanceof ToolResponseMessage result) {
                return response(result.getResponses().getFirst().responseData());
            }
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("sample-call", "function", "research_brief", "{}")))
                .build())));
        };
        run("handoff", "rag", model);
        assertThat(output).contains("research result", "sourceIds");
    }

    @Test
    void handoffCommandStopsWhenNoReferenceMatches(CapturedOutput output) throws Exception {
        run("handoff", "unknown", prompt -> {
            throw new AssertionError("model must not run");
        });
        assertThat(output).contains("未找到");
    }

    private void run(String mode, String question, ChatModel model) throws Exception {
        var environment = new MockEnvironment().withProperty("sample.mode", mode)
            .withProperty("sample.question", question)
            .withProperty("sample.workspace", workspace.toString());
        new ContextRagApplication()
            .sample(environment, model, new KnowledgeIndexTest.LexicalEmbeddings(), new ObjectMapper())
            .run();
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

}
