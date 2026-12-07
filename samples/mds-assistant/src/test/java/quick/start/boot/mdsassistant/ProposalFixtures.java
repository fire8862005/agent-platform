package quick.start.boot.mdsassistant;

import java.util.Map;

/** 测试显式构造模型结果；这里不解析用户问题。 */
final class ProposalFixtures {

    private ProposalFixtures() {
    }

    static MdsBusinessQuery.Proposal targeted(String capability, Map<String, String> arguments) {
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, capability, arguments,
                MdsBusinessQuery.Scope.TARGETED, null, null);
    }

    static MdsBusinessQuery.Proposal discovery() {
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                Map.of(), MdsBusinessQuery.Scope.NONE, null, null);
    }

    static MdsBusinessQuery.Proposal knowledge() {
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.KNOWLEDGE_QA, "knowledge.qa", Map.of(),
                MdsBusinessQuery.Scope.NONE, null, null);
    }

    static MdsBusinessQuery.Proposal global(String capability, MdsBusinessQuery.Page page) {
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, capability, Map.of(),
                MdsBusinessQuery.Scope.GLOBAL, page, null);
    }

    static MdsBusinessQuery.Proposal clarify() {
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CLARIFY, null, Map.of(),
                MdsBusinessQuery.Scope.NONE, null, "请提供具体对象标识");
    }

    static MdsBusinessQuery.Proposal unsupported() {
        return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.UNSUPPORTED, null, Map.of(),
                MdsBusinessQuery.Scope.NONE, null, "请求不支持");
    }

}
