package quick.start.boot.agentplatform.springai;

import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiChatModel.ResponseFormat;
import org.springframework.ai.openai.OpenAiChatOptions.StreamOptions;

/** 复制 OpenAI options 中仍然可变的嵌套值，隔离准备结果与每次请求。 */
final class OpenAiPreparationOptions {

    private OpenAiPreparationOptions() {
    }

    static ChatOptions copy(ChatOptions source) {
        var original = (OpenAiChatOptions) source;
        var copy = original.mutate().toolChoice(PreparationSnapshots.value(original.getToolChoice()));
        if (original.getExtraBody() != null) {
            copy.extraBody(PreparationSnapshots.map(original.getExtraBody()));
        }
        if (original.getResponseFormat() != null) {
            var format = original.getResponseFormat();
            var snapshot = new ResponseFormat();
            snapshot.setType(format.getType());
            snapshot.setJsonSchema(format.getJsonSchema());
            snapshot.setStrict(format.getStrict());
            copy.responseFormat(snapshot);
        }
        if (original.getStreamOptions() != null) {
            var stream = original.getStreamOptions();
            copy.streamOptions(new StreamOptions(stream.includeObfuscation(), stream.includeUsage(),
                    stream.additionalProperties() == null ? null
                            : PreparationSnapshots.map(stream.additionalProperties())));
        }
        return copy.build();
    }

}
