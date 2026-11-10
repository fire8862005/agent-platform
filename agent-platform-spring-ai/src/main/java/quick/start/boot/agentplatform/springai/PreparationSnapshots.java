package quick.start.boot.agentplatform.springai;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.DefaultChatOptions;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;

/** 只复制已明确了解的值结构；不通过反射或 JSON 猜测 provider 配置。 */
final class PreparationSnapshots {

    private static final List<Class<?>> SCALAR_TYPES = List.of(String.class, Boolean.class, Character.class, Byte.class,
            Short.class, Integer.class, Long.class, Float.class, Double.class, BigDecimal.class, BigInteger.class,
            Enum.class, URI.class);

    private PreparationSnapshots() {
    }

    static SystemMessage system(SystemMessage message) {
        return message == null ? null
                : SystemMessage.builder().text(message.getText()).metadata(map(message.getMetadata())).build();
    }

    static UserMessage user(UserMessage message) {
        if (message == null) {
            return null;
        }
        var media = message.getMedia().stream().map(PreparationSnapshots::media).toList();
        return UserMessage.builder().text(message.getText()).metadata(map(message.getMetadata())).media(media).build();
    }

    private static Media media(Media media) {
        Object data = media.getData();
        var builder = Media.builder().mimeType(media.getMimeType());
        if (data instanceof byte[] bytes) {
            builder.data(bytes.clone());
        }
        else if (data instanceof String || data instanceof URI) {
            builder.data(data);
        }
        else {
            throw new IllegalArgumentException("unsupported prepared media data: " + data.getClass().getName());
        }
        if (media.getId() != null) {
            builder.id(media.getId());
        }
        if (media.getName() != null) {
            builder.name(media.getName());
        }
        return builder.build();
    }

    static ChatOptions options(ChatOptions source) {
        if (source == null) {
            return null;
        }
        if (source.getClass() == DefaultChatOptions.class) {
            return source.copy();
        }
        if (source.getClass() == DefaultToolCallingChatOptions.class) {
            DefaultToolCallingChatOptions copy = source.copy();
            copy.setStopSequences(
                    source.getStopSequences() == null ? null : new ArrayList<>(source.getStopSequences()));
            copy.setToolCallbacks(new ArrayList<>(copy.getToolCallbacks()));
            copy.setToolNames(new LinkedHashSet<>(copy.getToolNames()));
            copy.setToolContext(new LinkedHashMap<>(copy.getToolContext()));
            return copy;
        }
        if (source.getClass().getName().equals("org.springframework.ai.openai.OpenAiChatOptions")) {
            return OpenAiPreparationOptions.copy(source);
        }
        throw new IllegalArgumentException("unsupported prepared options: " + source.getClass().getName());
    }

    static Map<String, Object> map(Map<String, Object> source) {
        var copy = new LinkedHashMap<String, Object>();
        source.forEach((key, value) -> copy.put(key, value(value)));
        return copy;
    }

    static Object value(Object value) {
        if (value == null || SCALAR_TYPES.stream().anyMatch(type -> type.isInstance(value))) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<Object, Object>();
            map.forEach((key, item) -> copy.put(value(key), value(item)));
            return copy;
        }
        if (value instanceof List<?> list) {
            return list.stream()
                .map(PreparationSnapshots::value)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        }
        if (value instanceof byte[] bytes) {
            return bytes.clone();
        }
        throw new IllegalArgumentException("unsupported mutable prepared value: " + value.getClass().getName());
    }

}
