package quick.start.boot.agentplatform.demo;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.util.MimeTypeUtils;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TextPromptTokenEstimatorTest {

    private final TextPromptTokenEstimator estimator = new TextPromptTokenEstimator(new CharacterEstimator());

    @Test
    void countsTextAndCompleteToolProtocolIncludingSchemas() {
        var assistant = AssistantMessage.builder()
            .content("answer")
            .toolCalls(List.of(new AssistantMessage.ToolCall("id", "function", "lookup", "arguments")))
            .build();
        var response = ToolResponseMessage.builder()
            .responses(List.of(new ToolResponseMessage.ToolResponse("id", "lookup", "result")))
            .build();
        ToolCallback callback = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("description").inputSchema("schema").build();
            }

            public String call(String input) {
                return "unused";
            }
        };
        var options = ToolCallingChatOptions.builder().toolCallbacks(callback).build();
        // 回复开销 3，三条消息各 4；文本及协议字段合计 73。
        assertThat(estimator.applyAsLong(new Prompt(List.of(new UserMessage("hello"), assistant, response), options)))
            .isEqualTo(88);
        assertThat(estimator.applyAsLong(new Prompt("hello", ChatOptions.builder().build()))).isEqualTo(12);
        assertThat(estimator.applyAsLong(new Prompt(AssistantMessage.builder().content("").build()))).isEqualTo(7);
    }

    @Test
    void refusesUnresolvedSchemasAndMultimodalInputs() {
        assertThatThrownBy(() -> estimator
            .applyAsLong(new Prompt("hello", ToolCallingChatOptions.builder().toolNames("lookup").build())))
            .hasMessageContaining("resolve toolNames");
        var media = Media.builder().mimeType(MimeTypeUtils.IMAGE_PNG).data(new byte[] { 1 }).build();
        assertThatThrownBy(
                () -> estimator.applyAsLong(new Prompt(UserMessage.builder().text("image").media(media).build())))
            .hasMessageContaining("model-specific estimator");
    }

    @Test
    void refusesNegativeTokenizerResults() {
        var invalid = new TextPromptTokenEstimator(new CharacterEstimator() {
            public int estimate(String text) {
                return -1;
            }
        });
        assertThatThrownBy(() -> invalid.applyAsLong(new Prompt("hello"))).hasMessageContaining("negative tokenizer");
    }

    private static class CharacterEstimator implements TokenCountEstimator {

        public int estimate(String text) {
            return text.length();
        }

        public int estimate(MediaContent media) {
            throw new UnsupportedOperationException();
        }

        public int estimate(Iterable<MediaContent> media) {
            throw new UnsupportedOperationException();
        }

    }

}
