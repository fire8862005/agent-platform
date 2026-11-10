package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.DefaultChatOptions;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.util.MimeTypeUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PreparationSnapshotBoundaryTest {

    static Stream<Object> scalarValues() {
        return Stream.of(null, "text", true, 'a', (byte) 1, (short) 2, 3, 4L, 0.5F, 0.25D, new BigDecimal("1.25"),
                BigInteger.TEN, DayOfWeek.MONDAY, URI.create("https://example.com"));
    }

    @ParameterizedTest
    @MethodSource("scalarValues")
    void supportedMetadataScalarsKeepTheirValues(Object value) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("value", value);
        var prepared = AgentPreparationResult.builder()
            .system(SystemMessage.builder().text("prepared").metadata(metadata).build())
            .build();

        assertThat(prepared.system().getMetadata()).containsEntry("value", value);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void standardOptionsOwnTheirMutableStopSequences(boolean toolCalling) {
        ChatOptions source = toolCalling
                ? ToolCallingChatOptions.builder()
                    .temperature(0.25)
                    .stopSequences(new ArrayList<>(List.of("STOP")))
                    .build()
                : ChatOptions.builder().temperature(0.25).stopSequences(new ArrayList<>(List.of("STOP"))).build();
        var prepared = AgentPreparationResult.builder().options(source).build();
        replaceStops(source);
        replaceStops(prepared.options());

        assertThat(prepared.options().getStopSequences()).containsExactly("STOP");
        assertThat(prepared.options().getTemperature()).isEqualTo(0.25);
    }

    private void replaceStops(ChatOptions options) {
        if (options instanceof DefaultChatOptions standard) {
            standard.setStopSequences(List.of("CHANGED"));
        }
        else {
            ((DefaultToolCallingChatOptions) options).setStopSequences(List.of("CHANGED"));
        }
    }

    @Test
    void metadataCollectionsAndBytesAreCopiedAtBothSnapshotBoundaries() {
        var bytes = new byte[] { 1, 2 };
        var nested = new LinkedHashMap<>(Map.of("bytes", bytes));
        var list = new ArrayList<>(List.of(nested));
        var prepared = AgentPreparationResult.builder()
            .system(SystemMessage.builder().text("prepared").metadata(Map.of("nested", list)).build())
            .build();
        bytes[0] = 9;
        nested.clear();
        list.clear();
        var first = (List<?>) prepared.system().getMetadata().get("nested");
        ((byte[]) ((Map<?, ?>) first.getFirst()).get("bytes"))[0] = 8;
        first.clear();

        var actual = (List<?>) prepared.system().getMetadata().get("nested");
        assertThat(actual).hasSize(1);
        assertThat((byte[]) ((Map<?, ?>) actual.getFirst()).get("bytes")).containsExactly(1, 2);
    }

    @Test
    void unknownMutableMetadataAndMediaFailAtThePreparationBoundary() {
        assertThatThrownBy(() -> AgentPreparationResult.builder()
            .system(SystemMessage.builder()
                .text("prepared")
                .metadata(Map.of("bad", new StringBuilder("mutable")))
                .build())
            .build()).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unsupported mutable prepared value");
        var media = Media.builder().mimeType(MimeTypeUtils.IMAGE_PNG).data(new Object()).build();
        assertThatThrownBy(() -> AgentPreparationResult.builder()
            .user(UserMessage.builder().text("prepared").media(List.of(media)).build())
            .build()).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unsupported prepared media data");
    }

}
