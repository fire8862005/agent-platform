package quick.start.boot.mdsassistant;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.ai.converter.StructuredOutputConverter;
import tools.jackson.databind.JsonNode;

/** 模型输出的唯一结构边界；只验证 JSON 协议，不解释用户语言。 */
final class MdsProposalProtocol implements StructuredOutputConverter<MdsBusinessQuery.Proposal> {

    private static final MdsJsonProtocol PROTOCOL = new MdsJsonProtocol("/mds-proposal-schema.json");

    @Override
    public String getFormat() {
        return "Return only one JSON object with intent, capability, arguments, scope, page and reason; follow the native response schema.";
    }

    static Map<String, Object> schema() {
        return PROTOCOL.schema();
    }

    @Override
    public MdsBusinessQuery.Proposal convert(String source) {
        var node = PROTOCOL.parse(source);
        var arguments = new LinkedHashMap<String, String>();
        node.get("arguments").properties().forEach(entry -> arguments.put(entry.getKey(), entry.getValue().asString()));
        var page = node.get("page");
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.valueOf(node.get("intent").asString()),
                nullableString(node.get("capability")), arguments,
                MdsBusinessQuery.Scope.valueOf(node.get("scope").asString()),
                page.isNull() ? null
                        : new MdsBusinessQuery.Page(page.get("offset").intValue(), page.get("limit").intValue()),
                nullableString(node.get("reason")));
    }

    private static String nullableString(JsonNode value) {
        return value.isNull() ? null : value.asString();
    }

}
