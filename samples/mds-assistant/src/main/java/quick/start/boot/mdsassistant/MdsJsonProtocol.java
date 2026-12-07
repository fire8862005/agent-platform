package quick.start.boot.mdsassistant;

import java.io.IOException;
import java.util.Map;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 原生生成与服务端转换共用的严格 JSON Schema 边界；不解释自然语言。 */
final class MdsJsonProtocol {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private final JsonNode schema;

    MdsJsonProtocol(String resource) {
        try (var input = MdsJsonProtocol.class.getResourceAsStream(resource)) {
            if (input == null)
                throw new IllegalStateException("Missing JSON schema: " + resource);
            schema = JSON.readTree(input);
        }
        catch (IOException error) {
            throw new IllegalStateException("Cannot load JSON schema: " + resource, error);
        }
    }

    Map<String, Object> schema() {
        return JSON.convertValue(schema, new TypeReference<Map<String, Object>>() {
        });
    }

    String instructions() {
        return JSON.writeValueAsString(schema);
    }

    JsonNode parse(String source) {
        var node = JSON.readTree(source);
        validate(node, schema);
        return node;
    }

    // 这里只实现当前协议使用的 Schema 约束；不做标量转换、字段补全或 JSON 文本修复。
    private static void validate(JsonNode value, JsonNode schema) {
        if (schema.has("oneOf")) {
            validateChoice(value, schema.get("oneOf"));
            return;
        }
        var type = schema.get("type");
        boolean matches = type.isArray() ? java.util.stream.StreamSupport.stream(type.spliterator(), false)
            .anyMatch(t -> matchesType(value, t.asString())) : matchesType(value, type.asString());
        if (!matches)
            throw new IllegalArgumentException("Invalid protocol JSON type");
        if (schema.has("enum") && !java.util.stream.StreamSupport.stream(schema.get("enum").spliterator(), false)
            .anyMatch(value::equals))
            throw new IllegalArgumentException("Invalid protocol enum");
        if (value.isObject())
            validateObject(value, schema);
    }

    private static void validateChoice(JsonNode value, JsonNode alternatives) {
        long matches = java.util.stream.StreamSupport.stream(alternatives.spliterator(), false)
            .filter(schema -> matchesSchema(value, schema))
            .count();
        if (matches != 1) {
            throw new IllegalArgumentException("JSON must match exactly one intent schema");
        }
    }

    private static boolean matchesSchema(JsonNode value, JsonNode schema) {
        try {
            validate(value, schema);
            return true;
        }
        catch (IllegalArgumentException error) {
            return false;
        }
    }

    private static boolean matchesType(JsonNode value, String type) {
        if (value == null)
            return false;
        return switch (type) {
            case "null" -> value.isNull();
            case "string" -> value.isString();
            case "object" -> value.isObject();
            case "integer" -> value.isIntegralNumber() && value.canConvertToInt();
            default -> throw new IllegalStateException("Unsupported JSON schema type: " + type);
        };
    }

    private static void validateObject(JsonNode value, JsonNode schema) {
        if (schema.has("required")) {
            for (var key : schema.get("required")) {
                if (!value.has(key.asString()))
                    throw new IllegalArgumentException("Missing protocol field: " + key);
            }
        }
        for (var entry : value.properties()) {
            var properties = schema.get("properties");
            var rule = properties == null ? null : properties.get(entry.getKey());
            if (rule == null)
                rule = schema.get("additionalProperties");
            if (rule == null || !rule.isObject())
                throw new IllegalArgumentException("Unknown protocol field: " + entry.getKey());
            validate(entry.getValue(), rule);
        }
    }

}
