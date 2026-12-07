package quick.start.boot.mdsassistant;

import java.util.Map;

/** 回答与无依据拒答的显式模型输出协议；不通过回答措辞猜测结果。 */
final class MdsKnowledgeAnswerProtocol {

    private static final MdsJsonProtocol PROTOCOL = new MdsJsonProtocol("/mds-knowledge-answer-schema.json");

    static Map<String, Object> schema() {
        return PROTOCOL.schema();
    }

    static String instructions() {
        return PROTOCOL.instructions();
    }

    static Response convert(String source) {
        var node = PROTOCOL.parse(source);
        return new Response(Status.valueOf(node.get("status").asString()), node.get("answer").asString());
    }

    enum Status {

        GROUNDED, NO_EVIDENCE

    }

    record Response(Status status, String answer) {
    }

}
