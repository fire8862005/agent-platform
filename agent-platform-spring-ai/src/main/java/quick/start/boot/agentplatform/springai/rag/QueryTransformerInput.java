package quick.start.boot.agentplatform.springai.rag;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.ai.rag.Query;
import org.springframework.util.MimeType;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.springai.AgentRequestContext;

/** 每个改写步骤独享一份输入视图，历史与请求参数的共享节点只复制一次。 */
final class QueryTransformerInput {

    private static final Object COPYING = new Object();

    private static final Set<Class<?>> IMMUTABLE_VALUE_TYPES = Set.of(String.class, Boolean.class, Byte.class,
            Short.class, Character.class, Integer.class, Long.class, Float.class, Double.class, BigDecimal.class,
            BigInteger.class, UUID.class, URI.class, Locale.class, Currency.class, Pattern.class, Class.class,
            Instant.class, LocalDate.class, LocalTime.class, LocalDateTime.class, ZonedDateTime.class,
            OffsetDateTime.class, OffsetTime.class, Duration.class, Period.class, ZoneOffset.class, Year.class,
            YearMonth.class, MonthDay.class, MimeType.class, MessageType.class, EvidenceRecord.Status.class,
            ExecutionMetadata.class, AssistantMessage.ToolCall.class, ToolResponseMessage.ToolResponse.class);

    private static final Set<Class<?>> STANDARD_MAP_TYPES = Set.copyOf(List.of(HashMap.class, LinkedHashMap.class,
            Collections.emptyMap().getClass(), Collections.singletonMap("", "").getClass(), Map.of().getClass(),
            Map.of("a", 1).getClass(), Map.of("a", 1, "b", 2).getClass()));

    private static final Set<Class<?>> STANDARD_LIST_TYPES = Set.copyOf(List.of(ArrayList.class,
            Arrays.asList("").getClass(), Collections.emptyList().getClass(), Collections.singletonList("").getClass(),
            List.of().getClass(), List.of("a").getClass(), List.of("a", "b", "c").getClass()));

    private static final Set<Class<?>> STANDARD_SET_TYPES = Set.copyOf(List.of(HashSet.class, LinkedHashSet.class,
            Collections.emptySet().getClass(), Collections.singleton("").getClass(), Set.of().getClass(),
            Set.of("a").getClass(), Set.of("a", "b", "c").getClass()));

    private static final Set<Class<?>> STANDARD_MESSAGE_TYPES = Set.of(UserMessage.class, AssistantMessage.class,
            SystemMessage.class, ToolResponseMessage.class);

    private final IdentityHashMap<Object, Object> copies = new IdentityHashMap<>();

    Query snapshot(Query original, String text, AgentRequestContext expected) {
        return Query.builder()
            .text(text)
            .context(copyContextPreservingExecution(original.context(), expected))
            .history(isolateHistory(original.history()))
            .build();
    }

    private Map<String, Object> copyContextPreservingExecution(Map<String, Object> originalContext,
            AgentRequestContext expected) {
        var copy = new LinkedHashMap<String, Object>(originalContext.size());
        for (Map.Entry<String, Object> entry : originalContext.entrySet()) {
            if (AgentRequestContext.ADVISOR_CONTEXT_KEY.equals(entry.getKey())) {
                copy.put(entry.getKey(), expected);
            }
            else {
                copy.put(entry.getKey(), copyValue(entry.getValue()));
            }
        }
        return copy;
    }

    private List<Message> isolateHistory(List<Message> history) {
        var isolated = new ArrayList<Message>(history.size());
        for (Message message : history) {
            isolated.add((Message) copyValue(message, message.getClass() == AssistantMessage.class));
        }
        return isolated;
    }

    private Message rebuildMessage(Message message, Map<String, Object> metadata) {
        Class<?> type = message.getClass();
        if (type == UserMessage.class) {
            var user = (UserMessage) message;
            return UserMessage.builder()
                .text(user.getText())
                .media(copyMediaList(user.getMedia()))
                .metadata(metadata)
                .build();
        }
        if (type == AssistantMessage.class) {
            var assistant = (AssistantMessage) message;
            return AssistantMessage.builder()
                .content(assistant.getText())
                .properties(metadata)
                .toolCalls(new ArrayList<>(assistant.getToolCalls()))
                .media(copyMediaList(assistant.getMedia()))
                .build();
        }
        if (type == SystemMessage.class) {
            return SystemMessage.builder().text(message.getText()).metadata(metadata).build();
        }
        var toolResponse = (ToolResponseMessage) message;
        return ToolResponseMessage.builder()
            .responses(new ArrayList<>(toolResponse.getResponses()))
            .metadata(metadata)
            .build();
    }

    private List<Media> copyMediaList(List<Media> media) {
        var copy = new ArrayList<Media>(media.size());
        for (Media item : media) {
            copy.add((Media) copyValue(item));
        }
        return copy;
    }

    private Media copyMedia(Media media) {
        if (media.getMimeType().getClass() != MimeType.class) {
            throw new UnsupportedValue(media.getMimeType());
        }
        Object data = media.getData();
        if (data instanceof byte[]) {
            return buildByteMedia(media, (byte[]) copyValue(data));
        }
        if (IMMUTABLE_VALUE_TYPES.contains(data.getClass())) {
            return media;
        }
        throw new UnsupportedValue(data);
    }

    private static Media buildByteMedia(Media media, byte[] bytes) {
        var builder = Media.builder().mimeType(media.getMimeType()).data(bytes).name(media.getName());
        if (media.getId() != null) {
            builder.id(media.getId());
        }
        return builder.build();
    }

    private Map<String, Object> copyTopLevelMetadata(Map<String, Object> metadata, boolean assistantHistory) {
        if (!STANDARD_MAP_TYPES.contains(metadata.getClass())) {
            throw new UnsupportedValue(metadata);
        }
        var copy = new LinkedHashMap<String, Object>(metadata.size());
        for (Map.Entry<String, Object> entry : metadata.entrySet()) {
            try {
                copy.put(entry.getKey(), copyValue(entry.getValue()));
            }
            catch (UnsupportedValue ex) {
                // 模型可能附带 SDK 专属对象。仅从助手历史的改写视图中省略该字段。
                if (!assistantHistory) {
                    throw ex;
                }
            }
        }
        return copy;
    }

    /** 封闭数据模型隔离契约：仅放行确定不可变标量、标准容器/数组与标准消息/媒体，DAG 线性复用副本，其余类型及循环引用明确拒绝。 */
    private Object copyValue(Object value) {
        return copyValue(value, false);
    }

    private Object copyValue(Object value, boolean assistantHistory) {
        if (value == null || IMMUTABLE_VALUE_TYPES.contains(value.getClass())) {
            return value;
        }
        Object cached = copies.get(value);
        if (cached == COPYING) {
            throw new IllegalStateException("cyclic reference is not supported in query transformer isolation");
        }
        if (cached != null) {
            return cached;
        }
        copies.put(value, COPYING);
        try {
            Object copy = copyComposite(value, assistantHistory);
            copies.put(value, copy);
            return copy;
        }
        catch (UnsupportedValue ex) {
            copies.remove(value);
            throw ex;
        }
    }

    private Object copyComposite(Object value, boolean assistantHistory) {
        Class<?> type = value.getClass();
        if (type.isArray()) {
            return copyArray(value);
        }
        if (STANDARD_MESSAGE_TYPES.contains(type)) {
            Message message = (Message) value;
            return rebuildMessage(message, copyTopLevelMetadata(message.getMetadata(), assistantHistory));
        }
        if (type == Media.class) {
            return copyMedia((Media) value);
        }
        return copyStandardContainer(value, type);
    }

    private Object copyStandardContainer(Object value, Class<?> type) {
        if (STANDARD_MAP_TYPES.contains(type)) {
            return copyNestedMap((Map<?, ?>) value);
        }
        if (STANDARD_LIST_TYPES.contains(type)) {
            return copyCollection((List<?>) value, new ArrayList<>(((List<?>) value).size()));
        }
        if (STANDARD_SET_TYPES.contains(type)) {
            return copyCollection((Set<?>) value, new LinkedHashSet<>(((Set<?>) value).size()));
        }
        if (value instanceof Optional<?> optional) {
            return optional.map(this::copyValue);
        }
        throw new UnsupportedValue(value);
    }

    private Object copyArray(Object array) {
        Class<?> componentType = array.getClass().getComponentType();
        int length = Array.getLength(array);
        if (componentType.isPrimitive()) {
            Object copy = Array.newInstance(componentType, length);
            System.arraycopy(array, 0, copy, 0, length);
            return copy;
        }
        Object[] source = (Object[]) array;
        Object[] copy = (Object[]) Array.newInstance(componentType, length);
        for (int i = 0; i < length; i++) {
            Object copiedElement = copyValue(source[i]);
            if (copiedElement != null && !componentType.isInstance(copiedElement)) {
                throw new UnsupportedValue(array);
            }
            copy[i] = copiedElement;
        }
        return copy;
    }

    private Map<Object, Object> copyNestedMap(Map<?, ?> source) {
        var copy = new LinkedHashMap<Object, Object>(source.size());
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            copy.put(copyValue(entry.getKey()), copyValue(entry.getValue()));
        }
        return copy;
    }

    private <T extends Collection<Object>> T copyCollection(Collection<?> source, T target) {
        for (Object element : source) {
            target.add(copyValue(element));
        }
        return target;
    }

    private static final class UnsupportedValue extends IllegalStateException {

        UnsupportedValue(Object value) {
            super("unsupported value type in query transformer isolation: " + value.getClass().getName());
        }

    }

}
