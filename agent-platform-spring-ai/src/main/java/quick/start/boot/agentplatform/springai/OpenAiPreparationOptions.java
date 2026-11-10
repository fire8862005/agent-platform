package quick.start.boot.agentplatform.springai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.ai.openai.api.OpenAiApi.FunctionTool;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletionRequest.StreamOptions;
import reactor.core.publisher.Flux;

/** 可选 provider 适配，只有确实提供 OpenAI options 时才加载。 */
final class OpenAiPreparationOptions {

    private OpenAiPreparationOptions() {
    }

    static void validate(ChatOptions options) {
        var nativeOptions = (OpenAiChatOptions) options;
        if (nativeOptions.getTools() != null && !nativeOptions.getTools().isEmpty()) {
            throw new IllegalArgumentException("prepared options cannot attach native tools; use resolver");
        }
    }

    static void clearNativeTools(ChatOptions options) {
        ((OpenAiChatOptions) options).setTools(List.of());
    }

    static void preserveStreamOptions(ChatClient.ChatClientRequestSpec prompt, ChatOptions options) {
        var streamOptions = ((OpenAiChatOptions) options).getStreamOptions();
        if (streamOptions != null) {
            prompt.advisors(new StreamOptionsAdvisor(streamOptions));
        }
    }

    static ChatOptions copy(ChatOptions source) {
        var original = (OpenAiChatOptions) source;
        var copy = original.copy();
        // 原生 copy 按 StreamOptions 是否存在重建开关，会把 includeUsage=false 改成 true。
        copy.setStreamOptions(original.getStreamOptions());
        if (original.getLogitBias() != null)
            copy.setLogitBias(new LinkedHashMap<>(original.getLogitBias()));
        if (original.getStop() != null)
            copy.setStop(new ArrayList<>(original.getStop()));
        if (original.getOutputModalities() != null)
            copy.setOutputModalities(new ArrayList<>(original.getOutputModalities()));
        if (original.getMetadata() != null)
            copy.setMetadata(new LinkedHashMap<>(original.getMetadata()));
        if (original.getExtraBody() != null)
            copy.setExtraBody(PreparationSnapshots.map(original.getExtraBody()));
        copy.setToolChoice(PreparationSnapshots.value(original.getToolChoice()));
        copy.setToolCallbacks(new ArrayList<>(original.getToolCallbacks()));
        copy.setToolNames(new LinkedHashSet<>(original.getToolNames()));
        copy.setToolContext(new LinkedHashMap<>(original.getToolContext()));
        if (original.getTools() != null) {
            copy.setTools(original.getTools().stream().map(tool -> {
                var function = tool.getFunction();
                return new FunctionTool(tool.getType(), new FunctionTool.Function(function.getDescription(),
                        function.getName(), PreparationSnapshots.map(function.getParameters()), function.getStrict()));
            }).toList());
        }
        if (original.getResponseFormat() != null) {
            copy.setResponseFormat(copyResponseFormat(original.getResponseFormat()));
        }
        // AudioParameters、StreamOptions、WebSearchOptions 是只含标量/不可变 record 的值。
        return copy;
    }

    private static ResponseFormat copyResponseFormat(ResponseFormat format) {
        var snapshot = new ResponseFormat();
        snapshot.setType(format.getType());
        snapshot.setSchema(format.getSchema());
        if (format.getJsonSchema() != null) {
            var schema = format.getJsonSchema();
            snapshot.setJsonSchema(ResponseFormat.JsonSchema.builder()
                .name(schema.getName())
                .schema(PreparationSnapshots.map(schema.getSchema()))
                .strict(schema.getStrict())
                .build());
        }
        return snapshot;
    }

    /** 在原生模型入口恢复值，覆盖 ChatClient 和其他 Advisor 中后续发生的原生 copy。 */
    private record StreamOptionsAdvisor(StreamOptions streamOptions) implements StreamAdvisor {

        public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
            var options = ((OpenAiChatOptions) request.prompt().getOptions()).copy();
            options.setStreamOptions(streamOptions);
            var prompt = new org.springframework.ai.chat.prompt.Prompt(request.prompt().getInstructions(), options);
            // mutate() 自身会 copy Prompt；直接构造，保证恢复后的值不再经过有缺陷的 copy。
            return chain.nextStream(new ChatClientRequest(prompt, request.context()));
        }

        public String getName() {
            return "PreparedOpenAiStreamOptions";
        }

        public int getOrder() {
            return Integer.MAX_VALUE - 1;
        }

    }

}
