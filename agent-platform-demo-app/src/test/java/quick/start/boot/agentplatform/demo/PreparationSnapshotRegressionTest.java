package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletionRequest.StreamOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.util.MimeTypeUtils;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PreparationSnapshotRegressionTest {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void preparedUrlMediaReachesBothModelEntrypoints(boolean streaming) {
        var url = URI.create("https://example.com/image.png");
        var media = Media.builder().mimeType(MimeTypeUtils.IMAGE_PNG).data(url).id("image").name("image.png").build();
        var result = AgentPreparationResult.builder()
            .user(UserMessage.builder().text("describe").media(List.of(media)).build())
            .build();
        var model = mock(ChatModel.class);
        var captured = new AtomicReference<Prompt>();
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return response;
        });
        when(model.stream(any(Prompt.class))).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return Flux.just(response);
        });
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var client = new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("media", ChatClient.builder(model).build()).build());
        var request = AgentRequest.builder("question").prepare((input, context) -> result).build();

        if (streaming) {
            assertThat(client.chatResponseStream(request).blockLast().chatResponse()).isEqualTo(response);
        }
        else {
            assertThat(client.chatResponse(request).chatResponse()).isEqualTo(response);
        }

        var actual = captured.get().getUserMessage().getMedia().getFirst();
        assertThat(actual.getData()).isEqualTo(url.toString());
        assertThat(actual.getId()).isEqualTo("image");
        assertThat(actual.getName()).isEqualTo("image.png");
        assertThat(actual.getMimeType()).isEqualTo(MimeTypeUtils.IMAGE_PNG);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void preparedOpenAiOptionsPreserveExplicitStreamUsage(boolean includeUsage) {
        var options = OpenAiChatOptions.builder().build();
        options.setStreamOptions(new StreamOptions(includeUsage));

        var prepared = AgentPreparationResult.builder().options(options).build();
        var snapshot = (OpenAiChatOptions) prepared.options();
        assertThat(snapshot.getStreamOptions().includeUsage()).isEqualTo(includeUsage);

        snapshot.setStreamOptions(null);
        options.setStreamOptions(null);
        assertThat(((OpenAiChatOptions) prepared.options()).getStreamOptions().includeUsage()).isEqualTo(includeUsage);
    }

    @Test
    void preparedOpenAiConfigurationIsIsolatedFromSourceAndReturnedSnapshots() {
        var schema = new LinkedHashMap<String, Object>(Map.of("type", "object", "properties",
                new LinkedHashMap<>(Map.of("answer", Map.of("type", "string")))));
        var format = new ResponseFormat();
        format.setType(ResponseFormat.Type.JSON_SCHEMA);
        format.setJsonSchema(ResponseFormat.JsonSchema.builder().name("answer").schema(schema).strict(true).build());
        var options = OpenAiChatOptions.builder()
            .logitBias(new LinkedHashMap<>(Map.of("1", -5)))
            .stop(List.of("STOP"))
            .outputModalities(List.of("text"))
            .httpHeaders(new LinkedHashMap<>(Map.of("X-Request", "original")))
            .metadata(new LinkedHashMap<>(Map.of("source", "original")))
            .responseFormat(format)
            .build();
        var prepared = AgentPreparationResult.builder().options(options).build();
        options.getLogitBias().clear();
        options.getMetadata().clear();
        options.getHttpHeaders().clear();
        format.getJsonSchema().getSchema().clear();
        var first = (OpenAiChatOptions) prepared.options();
        first.getResponseFormat().getJsonSchema().getSchema().clear();
        first.getHttpHeaders().clear();

        var actual = (OpenAiChatOptions) prepared.options();
        assertThat(actual.getLogitBias()).containsExactlyEntriesOf(Map.of("1", -5));
        assertThat(actual.getMetadata()).containsExactlyEntriesOf(Map.of("source", "original"));
        assertThat(actual.getStop()).containsExactly("STOP");
        assertThat(actual.getOutputModalities()).containsExactly("text");
        assertThat(actual.getHttpHeaders()).containsExactlyEntriesOf(Map.of("X-Request", "original"));
        assertThat(actual.getResponseFormat().getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
        assertThat(actual.getResponseFormat().getJsonSchema().getName()).isEqualTo("answer");
        assertThat(actual.getResponseFormat().getJsonSchema().getStrict()).isTrue();
        assertThat(actual.getResponseFormat().getJsonSchema().getSchema()).containsExactlyInAnyOrderEntriesOf(
                Map.of("type", "object", "properties", Map.of("answer", Map.of("type", "string"))));
    }

}
