package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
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
import org.springframework.ai.openai.OpenAiChatOptions.StreamOptions;
import org.springframework.ai.openai.OpenAiChatModel.ResponseFormat;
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
        var model = TestChatModels.create();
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
        var options = OpenAiChatOptions.builder().streamUsage(includeUsage).build();

        var prepared = AgentPreparationResult.builder().options(options).build();
        var snapshot = (OpenAiChatOptions) prepared.options();
        assertThat(snapshot.getStreamOptions().includeUsage()).isEqualTo(includeUsage);

        snapshot = snapshot.mutate().streamOptions(null).build();
        options = options.mutate().streamOptions(null).build();
        assertThat(snapshot.getStreamOptions()).isNull();
        assertThat(options.getStreamOptions()).isNull();
        assertThat(((OpenAiChatOptions) prepared.options()).getStreamOptions().includeUsage()).isEqualTo(includeUsage);
    }

    @Test
    void preparedOpenAiNestedValuesAreIsolatedAcrossSourceAndReturnedSnapshots() {
        var choice = new ArrayList<>(List.of("original-choice"));
        var body = new ArrayList<>(List.of("original-body"));
        var stream = new ArrayList<>(List.of("original-stream"));
        var options = OpenAiChatOptions.builder()
            .toolChoice(Map.of("nested", choice))
            .extraBody(Map.of("nested", body))
            .streamOptions(new StreamOptions(false, true, Map.of("nested", stream)))
            .build();
        var prepared = AgentPreparationResult.builder().options(options).build();
        choice.clear();
        body.clear();
        stream.clear();
        var first = (OpenAiChatOptions) prepared.options();
        ((List<?>) ((Map<?, ?>) first.getToolChoice()).get("nested")).clear();
        ((List<?>) first.getExtraBody().get("nested")).clear();
        ((List<?>) first.getStreamOptions().additionalProperties().get("nested")).clear();

        var actual = (OpenAiChatOptions) prepared.options();
        assertThat((Map<?, ?>) actual.getToolChoice()).isEqualTo(Map.of("nested", List.of("original-choice")));
        assertThat(actual.getExtraBody()).containsEntry("nested", List.of("original-body"));
        assertThat(actual.getStreamOptions().additionalProperties()).containsEntry("nested",
                List.of("original-stream"));
        assertThat(actual.getStreamOptions().includeUsage()).isTrue();
        assertThat(actual.getStreamOptions().includeObfuscation()).isFalse();
    }

    @Test
    void preparedOpenAiConfigurationIsIsolatedFromSourceAndReturnedSnapshots() throws Exception {
        var schema = new LinkedHashMap<String, Object>(Map.of("type", "object", "properties",
                new LinkedHashMap<>(Map.of("answer", Map.of("type", "string")))));
        var format = new ResponseFormat();
        format.setType(ResponseFormat.Type.JSON_SCHEMA);
        format.setJsonSchema(new ObjectMapper().valueToTree(schema).toString());
        format.setStrict(true);
        var bias = new LinkedHashMap<>(Map.of("1", -5));
        var metadata = new LinkedHashMap<>(Map.of("source", "original"));
        var headers = new LinkedHashMap<>(Map.of("X-Request", "original"));
        var options = OpenAiChatOptions.builder()
            .logitBias(bias)
            .stop(List.of("STOP"))
            .outputModalities(List.of("text"))
            .customHeaders(headers)
            .metadata(metadata)
            .responseFormat(format)
            .build();
        var prepared = AgentPreparationResult.builder().options(options).build();
        bias.clear();
        metadata.clear();
        headers.clear();
        format.setJsonSchema("{}");
        var first = (OpenAiChatOptions) prepared.options();
        first.getResponseFormat().setJsonSchema("{}");

        var actual = (OpenAiChatOptions) prepared.options();
        assertThat(actual.getLogitBias()).containsExactlyEntriesOf(Map.of("1", -5));
        assertThat(actual.getMetadata()).containsExactlyEntriesOf(Map.of("source", "original"));
        assertThat(actual.getStop()).containsExactly("STOP");
        assertThat(actual.getOutputModalities()).containsExactly("text");
        assertThat(actual.getCustomHeaders()).containsExactlyEntriesOf(Map.of("X-Request", "original"));
        assertThat(actual.getResponseFormat().getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
        assertThat(actual.getResponseFormat().getStrict()).isTrue();
        assertThat(new ObjectMapper().readTree(actual.getResponseFormat().getJsonSchema()))
            .isEqualTo(new ObjectMapper().valueToTree(schema));
    }

}
