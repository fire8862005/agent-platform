package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan;

final class MdsBusinessQuery {

    private static final Logger log = LoggerFactory.getLogger(MdsBusinessQuery.class);

    private static final Pattern IDENT = Pattern.compile("[A-Za-z0-9_.-]+");

    private static final Map<String, String> DEPLOYMENT_STATES = Map.of("", "未返回状态", "Deployed", "已部署", "WaitForDeploy",
            "待部署", "Deploying", "部署中", "FailToDeploy", "部署失败");

    private static final String SCOPE = "当前可查 MDS 的最新版流程、指定版本详情、CPO 流程及操作、流程步骤总览、历史版本、部署状态、设备主数据、设备列表和步骤主数据。";

    private static final String CAPABILITIES_CAPABILITY = "assistant.capabilities";

    static final String KNOWLEDGE_QA_CAPABILITY = "knowledge.qa";

    private static final String KNOWLEDGE_CAPABILITY_PROMPT = """

            - knowledge.qa: 依据已授权的 MDS 设计文档与建模规范回答概念、字段定义、校验规则、异常处理与术语缩写问题（参数：无）
              routing hints: 询问 MDS/MES 建模规范、对象属性定义、异常处理规则、术语缩写释义或设计文档说明""";

    private final BusinessQueryCatalog<String> catalog;

    private final HistoryPlanner historyPlanner;

    private final MdsKnowledgeQa knowledgeQa;

    private final String instructions;

    MdsBusinessQuery(MdsQueries queries, Planner planner) {
        this(queries, (catalog, message, history) -> planner.propose(catalog, message), null);
    }

    MdsBusinessQuery(MdsQueries queries, HistoryPlanner planner) {
        this(queries, planner, null);
    }

    MdsBusinessQuery(MdsQueries queries, HistoryPlanner planner, MdsKnowledgeQa knowledgeQa) {
        this.historyPlanner = planner;
        this.knowledgeQa = knowledgeQa;
        var queryCatalog = MdsCapabilityCatalog.create(queries);
        var queryCapabilities = queryCatalog.capabilities();
        var supportedCapabilities = queryCatalog.descriptions()
            .stream()
            .map(MdsBusinessQuery::supportedCapability)
            .toList();
        var capabilities = new java.util.ArrayList<>(queryCapabilities);
        capabilities.add(new Capability<>(CAPABILITIES_CAPABILITY, "说明当前助手支持的 MDS 查询能力", List.of(),
                List.of("了解助手的能力范围、可查询业务范围和跨接口组合场景"),
                (token, args) -> new AgentQueryResult<>(supportedCapabilities.size(), supportedCapabilities,
                        "assistant-capabilities", CAPABILITIES_CAPABILITY, "table")));
        this.catalog = new BusinessQueryCatalog<>(capabilities);
        this.instructions = knowledgeQa == null ? catalog.plannerDescription()
                : catalog.plannerDescription() + KNOWLEDGE_CAPABILITY_PROMPT;
    }

    boolean knowledgeEnabled() {
        return knowledgeQa != null;
    }

    Reply run(String message, Supplier<String> credential) {
        return run(message, credential, List.of(), null);
    }

    Reply run(String message, Supplier<String> credential, List<JdbcMdsConversationStore.Turn> history) {
        return run(message, credential, history, null);
    }

    Reply run(String message, Supplier<String> credential, List<JdbcMdsConversationStore.Turn> history,
            MdsKnowledgeRetriever.Reader reader) {
        var proposal = resolve(message.strip(), history);
        logProposal(proposal);
        validateProposal(proposal);
        if (proposal.intent() == Intent.KNOWLEDGE_QA) {
            return executeKnowledgeQa(message.strip(), history, reader);
        }
        var arguments = new java.util.LinkedHashMap<>(proposal.arguments());
        String resolvedIdent = resolveIdent(message, proposal, arguments, history);
        return executePlan(proposal, arguments, resolvedIdent, credential);
    }

    private static void logProposal(Proposal proposal) {
        if (proposal == null) {
            log.debug("MDS planner proposal intent=null capability=null argumentNames=[]");
            return;
        }
        log.debug("MDS planner proposal intent={} capability={} argumentNames={}", proposal.intent(),
                proposal.capability(), proposal.arguments().keySet());
    }

    private void validateProposal(Proposal proposal) {
        if (proposal == null || proposal.intent() == null || proposal.intent() == Intent.UNSUPPORTED
                || proposal.capability() == null || "unsupported".equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE, null, null);
        }
        boolean capabilityDiscovery = proposal.intent() == Intent.CAPABILITY_DISCOVERY;
        if (capabilityDiscovery != CAPABILITIES_CAPABILITY.equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE, proposal.intent(), proposal.capability());
        }
        boolean knowledgeQuery = proposal.intent() == Intent.KNOWLEDGE_QA;
        if (knowledgeQuery != KNOWLEDGE_QA_CAPABILITY.equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE, proposal.intent(), proposal.capability());
        }
        if (knowledgeQuery && knowledgeQa == null) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE, proposal.intent(), proposal.capability());
        }
    }

    private Reply executeKnowledgeQa(String message, List<JdbcMdsConversationStore.Turn> history,
            MdsKnowledgeRetriever.Reader reader) {
        if (reader == null) {
            throw new IllegalStateException("authenticated reader is required for knowledge QA");
        }
        MdsKnowledgeQa.Outcome outcome = knowledgeQa.ask(reader, message, history);
        return switch (outcome) {
            case MdsKnowledgeQa.Outcome.Grounded grounded -> {
                var data = new AgentQueryResult<>(grounded.references().size(), grounded.references(),
                        MdsKnowledgeQa.SOURCE_NAME, KNOWLEDGE_QA_CAPABILITY, "table");
                yield new Reply(data, "", grounded.answer(), Intent.KNOWLEDGE_QA);
            }
            case MdsKnowledgeQa.Outcome.Refused refused ->
                throw new Notice(refused.code(), refused.message(), Intent.KNOWLEDGE_QA, KNOWLEDGE_QA_CAPABILITY);
        };
    }

    private String resolveIdent(String message, Proposal proposal, Map<String, String> arguments,
            List<JdbcMdsConversationStore.Turn> history) {
        if (MdsCapabilityCatalog.VERSIONED_IDENT_PATTERN.matcher(message).results().count() > 1) {
            throw new Notice("QUERY_CLARIFY", "请只提供一个业务标识。", proposal.intent(), proposal.capability());
        }
        var ident = arguments.getOrDefault("ident", "").strip();
        Optional<String> previousIdent = previousIdent(history);
        boolean mayInherit = !containsVersionedIdent(message) && previousIdent.isPresent();
        if (ident.isEmpty() && requiresIdent(proposal.capability()) && mayInherit) {
            ident = previousIdent.get();
            arguments.put("ident", ident);
        }
        if (!ident.isEmpty() && !identAuthorized(message, ident, mayInherit, previousIdent)) {
            throw new Notice("QUERY_CLARIFY", "请提供准确的业务标识。", proposal.intent(), proposal.capability());
        }
        return ident;
    }

    private static boolean identAuthorized(String message, String ident, boolean mayInherit,
            Optional<String> previousIdent) {
        boolean inMessage = IDENT.matcher(message).results().anyMatch(match -> match.group().equals(ident));
        return inMessage || (mayInherit && previousIdent.filter(ident::equals).isPresent());
    }

    private Reply executePlan(Proposal proposal, Map<String, String> arguments, String resolvedIdent,
            Supplier<String> credential) {
        try {
            Supplier<String> queryCredential = CAPABILITIES_CAPABILITY.equals(proposal.capability()) ? () -> ""
                    : credential;
            var data = catalog.execute(new Plan(proposal.capability(), arguments), queryCredential);
            return new Reply(data, criterion(arguments), answer(data, resolvedIdent), proposal.intent());
        }
        catch (BusinessQueryCatalog.InvalidPlan error) {
            if ("UNKNOWN_CAPABILITY".equals(error.code())) {
                throw new Notice("QUERY_UNSUPPORTED", SCOPE, proposal.intent(), proposal.capability());
            }
            throw new Notice("QUERY_CLARIFY", "请提供" + error.getMessage() + "。", proposal.intent(),
                    proposal.capability());
        }
    }

    private Proposal resolve(String message, List<JdbcMdsConversationStore.Turn> history) {
        return historyPlanner.propose(instructions, message, List.copyOf(history));
    }

    private boolean requiresIdent(String capabilityId) {
        return catalog.capabilities()
            .stream()
            .filter(capability -> capability.id().equals(capabilityId))
            .flatMap(capability -> capability.parameters().stream())
            .anyMatch(parameter -> "ident".equals(parameter.name()) && parameter.required());
    }

    private static boolean containsVersionedIdent(String message) {
        return MdsCapabilityCatalog.VERSIONED_IDENT_PATTERN.matcher(message).find();
    }

    private static Optional<String> previousIdent(List<JdbcMdsConversationStore.Turn> history) {
        if (history.isEmpty()) {
            return Optional.empty();
        }
        var previousQuestion = history.getLast().question();
        var identifiers = MdsCapabilityCatalog.VERSIONED_IDENT_PATTERN.matcher(previousQuestion).results().toList();
        return identifiers.size() == 1 ? Optional.of(identifiers.getFirst().group()) : Optional.empty();
    }

    private static SupportedCapability supportedCapability(CapabilityDescription capability) {
        var kind = MdsCapabilityCatalog.FLOW_STEP_OVERVIEW.equals(capability.id())
                || MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW.equals(capability.id()) ? "跨接口组合" : "单项查询";
        var parameters = capability.parameters()
            .stream()
            .map(parameter -> parameter.name() + (parameter.required() ? "（必填）" : "（选填）") + "："
                    + parameter.description())
            .collect(Collectors.joining("；"));
        return new SupportedCapability(capability.id(), kind, capability.description(), parameters,
                String.join("；", capability.routingHints()));
    }

    private static String criterion(Map<String, String> arguments) {
        if (arguments.size() == 1) {
            return arguments.values().iterator().next().strip();
        }
        return arguments.entrySet()
            .stream()
            .filter(argument -> !argument.getValue().isBlank())
            .sorted(Map.Entry.comparingByKey())
            .map(argument -> argument.getKey() + "=" + argument.getValue().strip())
            .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String answer(AgentQueryResult<?> data, String ident) {
        if (CAPABILITIES_CAPABILITY.equals(data.capability())) {
            return capabilitiesAnswer(data);
        }
        if (data.total() == 0) {
            return "MDS 未返回匹配记录，请核对查询条件。";
        }
        var first = data.rows().stream().findFirst().orElse(null);
        String detail = answerDetailRow(first);
        if (detail != null) {
            return detail;
        }
        return answerFlowList(data, first, ident);
    }

    private static String capabilitiesAnswer(AgentQueryResult<?> data) {
        var combined = data.rows()
            .stream()
            .map(SupportedCapability.class::cast)
            .filter(capability -> "跨接口组合".equals(capability.kind()))
            .map(capability -> capability.capability() + "（" + capability.description() + "）")
            .collect(Collectors.joining("；"));
        return "当前支持 " + data.total() + " 项查询能力。跨接口组合查询有 " + combined + "，完整清单见下方。";
    }

    private static String answerDetailRow(Object first) {
        return switch (first) {
            case MdsQueries.Equipment equipment -> "找到设备 " + equipment.ident() + " 的主数据，资料见下方。";
            case MdsQueries.StepMaster step -> "找到步骤 " + step.ident() + " 的主数据，资料见下方。";
            case MdsQueries.FlowDetail detail -> "流程 " + detail.ident() + " 包含 " + detail.operationCount() + " 个操作。";
            case MdsQueries.FlowStepOverview overview -> "流程 " + overview.flowIdent() + " 的步骤和步骤主数据见下方。";
            case MdsQueries.CpoFlowDetail detail ->
                "CPO 流程 " + detail.ident() + " 包含 " + detail.operationCount() + " 个对应操作。";
            case MdsQueries.CpoOperationOverview overview -> "CPO 流程 " + overview.flowIdent() + " 的操作配置与步骤主数据见下方。";
            case null, default -> null;
        };
    }

    private static String answerFlowList(AgentQueryResult<?> data, Object first, String ident) {
        if (MdsCapabilityCatalog.FLOW_DEPLOYMENT.equals(data.capability()) && first instanceof MdsQueries.Flow flow) {
            return "流程 " + flow.ident() + " 的部署状态为" + DEPLOYMENT_STATES.getOrDefault(flow.state(), flow.state()) + "。";
        }
        if (MdsCapabilityCatalog.FLOW_VERSIONS.equals(data.capability())) {
            return "流程 " + ident + " 有 " + data.total() + " 个可见版本。";
        }
        return "找到 " + data.total() + " 条最新版流程。";
    }

    record Reply(AgentQueryResult<?> data, String criterion, String answer, Intent intent) {
    }

    record SupportedCapability(String capability, String kind, String description, String parameters, String examples) {
    }

    public enum Intent {

        CAPABILITY_DISCOVERY, BUSINESS_QUERY, KNOWLEDGE_QA, UNSUPPORTED

    }

    public record Proposal(Intent intent, String capability, Map<String, String> arguments) {

        public Proposal {
            arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        }

        Proposal(String capability, Map<String, String> arguments) {
            this("assistant.capabilities".equals(capability) ? Intent.CAPABILITY_DISCOVERY
                    : KNOWLEDGE_QA_CAPABILITY.equals(capability) ? Intent.KNOWLEDGE_QA
                            : "unsupported".equals(capability) ? Intent.UNSUPPORTED : Intent.BUSINESS_QUERY,
                    capability, arguments);
        }

    }

    @FunctionalInterface
    interface Planner {

        Proposal propose(String catalog, String message);

    }

    @FunctionalInterface
    interface HistoryPlanner {

        Proposal propose(String catalog, String message, List<JdbcMdsConversationStore.Turn> history);

    }

    static final class Notice extends RuntimeException {

        private final String code;

        private final Intent intent;

        private final String capability;

        Notice(String code, String message, Intent intent, String capability) {
            super(message);
            this.code = code;
            this.intent = intent;
            this.capability = capability;
        }

        String code() {
            return code;
        }

        Intent intent() {
            return intent;
        }

        String capability() {
            return capability;
        }

    }

}
