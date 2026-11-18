package quick.start.boot.agentplatform.springai;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.util.MimeTypeUtils;
import io.micrometer.observation.ObservationRegistry;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentRequestImageTest {

    @Test
    void appendsImagesToPreparedTextAndIsolatesTheBytesAcrossCallsAndSubscriptions() throws IOException {
        byte[] png = image("png", 1);
        byte[] jpeg = image("jpeg", 1);
        byte[] expected = png.clone();
        var request = AgentRequest.builder("original text")
            .toolContextFactory(() -> Map.of("business", true))
            .prepare(
                    (input, context) -> AgentPreparationResult.builder().user(new UserMessage("prepared text")).build())
            .build()
            .withImage(png)
            .withImage(jpeg);
        png[0] = 0;

        var client = client(new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                var user = prompt.getUserMessage();
                assertThat(user.getText()).isEqualTo("prepared text");
                assertThat(user.getMedia()).hasSize(2);
                var first = user.getMedia().get(0);
                var second = user.getMedia().get(1);
                assertThat(first.getMimeType()).isEqualTo(MimeTypeUtils.IMAGE_PNG);
                assertThat(second.getMimeType()).isEqualTo(MimeTypeUtils.IMAGE_JPEG);
                assertThat((byte[]) first.getData()).containsExactly(expected);
                assertThat((byte[]) second.getData()).containsExactly(jpeg);
                ((byte[]) first.getData())[0] = 0;
                return response();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        });

        assertThat(client.answer(request).answer()).isEqualTo("ok");
        var stream = client.answerStream(request);
        assertThat(stream.blockLast()).isInstanceOf(AgentStreamEvent.Complete.class);
        assertThat(stream.blockLast()).isInstanceOf(AgentStreamEvent.Complete.class);
    }

    @Test
    void leavesTheOriginalRequestUnchangedAndDoesNotReplaceTheText() throws IOException {
        var base = AgentRequest.of("original text");
        var withImage = base.withImage(image("png", 1));
        var client = client(prompt -> {
            assertThat(prompt.getUserMessage().getText()).isEqualTo("original text");
            return new ChatResponse(List
                .of(new Generation(new AssistantMessage(Integer.toString(prompt.getUserMessage().getMedia().size())))));
        });

        assertThat(client.answer(withImage).answer()).isEqualTo("1");
        assertThat(client.answer(base).answer()).isEqualTo("0");
    }

    @Test
    void rejectsUnreadableUnsupportedAndOversizedImagesAtTheRequestBoundary() throws IOException {
        var request = AgentRequest.of("question");
        byte[] png = image("png", 1);
        byte[] gif = image("gif", 1);
        byte[] wide = image("png", 4097);
        assertThatIllegalArgumentException().isThrownBy(() -> request.withImage(new byte[0]));
        assertThatIllegalArgumentException().isThrownBy(() -> request.withImage(new byte[] { 1, 2, 3 }));
        assertThatIllegalArgumentException().isThrownBy(() -> request.withImage(Arrays.copyOf(png, 24)));
        assertThatIllegalArgumentException().isThrownBy(() -> request.withImage(gif));
        assertThatIllegalArgumentException().isThrownBy(() -> request.withImage(wide)).withMessageContaining("pixels");
        assertThatIllegalArgumentException().isThrownBy(() -> request.withImage(new byte[5 * 1024 * 1024 + 1]))
            .withMessageContaining("5 MiB");
    }

    @Test
    void rejectsMoreThanFourImagesOrMoreThanTenMebibytesPerRequest() throws IOException {
        byte[] png = image("png", 1);
        var four = AgentRequest.of("question").withImage(png).withImage(png).withImage(png).withImage(png);
        assertThatIllegalArgumentException().isThrownBy(() -> four.withImage(png)).withMessageContaining("4 images");

        byte[] fiveMebibytes = Arrays.copyOf(png, 5 * 1024 * 1024);
        var full = AgentRequest.of("question").withImage(fiveMebibytes).withImage(fiveMebibytes);
        assertThatIllegalArgumentException().isThrownBy(() -> full.withImage(png)).withMessageContaining("10 MiB");
    }

    @Test
    void textOnlyBudgetRejectsAnImageBeforeCallingTheModel() throws IOException {
        ChatModel model = prompt -> {
            throw new AssertionError("multimodal prompt reached the model with a text-only estimator");
        };
        var budget = new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()));
        var client = client(ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(100))
            .defaultAdvisors(budget)
            .build());
        var request = AgentRequest.of("question").withImage(image("png", 1));

        assertThatThrownBy(() -> client.answer(request)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("multimodal prompt requires a model-specific estimator");
    }

    private static byte[] image(String format, int width) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(new BufferedImage(width, 1, BufferedImage.TYPE_INT_RGB), format, bytes)) {
            throw new IllegalStateException("missing image encoder: " + format);
        }
        return bytes.toByteArray();
    }

    private static ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
    }

    private static AgentClient client(ChatModel model) {
        return client(ChatClient.builder(model).build());
    }

    private static AgentClient client(ChatClient client) {
        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties).create(AgentDefinition.builder("vision", client).build());
    }

}
