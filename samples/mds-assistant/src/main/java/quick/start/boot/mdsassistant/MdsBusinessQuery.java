package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.InvalidPlan;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan;
import quick.start.boot.agentplatform.core.CapabilityPromptRenderer;
import quick.start.boot.agentplatform.core.PlannerBusinessQueryExecutor;
import quick.start.boot.agentplatform.core.RenderedCandidates;

final class MdsBusinessQuery {

    private static final Logger log = LoggerFactory.getLogger(MdsBusinessQuery.class);

    private static final Pattern IDENT = Pattern.compile("[A-Za-z0-9_.-]+");

    private static final Pattern READ_DEPLOYMENT_STATUS = Pattern
        .compile("部署状态|是否已部署|是否已经部署|已经部署|部署了吗|已部署|待部署|部署失败|部署中|部署情况|部署了|部署到");

    private static final Pattern READ_DISPATCH_STATUS = Pattern.compile("下发了|下发到|已下发|下发状态|下发情况|是否下发|下发了吗");

    private static final Pattern WRITE_ACTION = Pattern.compile("删除|移除|新增|新建|创建|更新|执行命令");

    private static final Pattern HYPOTHETICAL_MODIFICATION = Pattern
        .compile("(?:如果|假如|假设)\\s*(?:要)?修改|修改[^修改。！？]*?(?:会|可能|将会)影响");

    private static final Pattern EQUIPMENT_TARGET = Pattern.compile("(?:设备|机台)[\\s:：]*([A-Za-z0-9_.-]+)");

    private static final Pattern FORMULA_REQUEST = Pattern.compile("计算公式|公式|表达式|formula", Pattern.CASE_INSENSITIVE);

    // 只校验明确的业务约束；冲突时澄清，不以规则重写模型的计划或补造参数。
    private static final List<QueryRequirement> QUERY_REQUIREMENTS = List.of(
            new QueryRequirement("^(?!.*cpo).*流程\\s*[A-Za-z0-9_.-]+[^。！？]*(?:操作和步骤|步骤(?:名称|能力|类型|主数据|总览))",
                    MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "问题要求流程步骤信息，请确认是否查询流程的操作和步骤总览。"),
            new QueryRequirement("(?:设备|机台)\\s*[A-Za-z0-9_.-]+[^。！？]*(?:绑定|挂载)[^。！？]*(?:逻辑配方|机台配方|machine recipe)",
                    MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW, "问题要求设备的配方映射，请确认设备标识与查询范围。"),
            new QueryRequirement("^(?!.*(?:助手|支持|能力范围)).*(?:列出[^。！？]*设备|设备(?:主数据)?(?:列表|清单))",
                    MdsCapabilityCatalog.EQUIPMENT_LIST, "问题要求设备业务列表，请确认是否查询当前账号可见的设备。"),
            new QueryRequirement("(?:设计文档|建模规范|术语|缩写)[^。！？]*(?:什么|含义|释义|定义)", MdsBusinessQuery.KNOWLEDGE_QA_CAPABILITY,
                    "这是文档释义问题，查询能力清单无法回答。请确认是否需要查询设计文档。"));

    private static final String CAPABILITIES_CAPABILITY = "assistant.capabilities";

    static final String KNOWLEDGE_QA_CAPABILITY = "knowledge.qa";

    private static final String CAPABILITIES_PROMPT = "\n" + CAPABILITIES_CAPABILITY
            + ": 说明当前助手支持的 MDS 查询能力; routing hints: 了解助手的能力范围、可查询业务范围和跨接口组合场景; parameters: none";

    private static final String KNOWLEDGE_CAPABILITY_PROMPT = """

            - knowledge.qa: 依据已授权的 MDS 设计文档与建模规范回答概念、字段定义、校验规则、异常处理与术语缩写问题（参数：无）
              routing hints: 询问 MDS/MES 建模规范、对象属性定义、异常处理规则、术语缩写释义或设计文档说明""";

    private final MdsCapabilityCatalog.Metadata metadata;

    private final PlannerBusinessQueryExecutor<String> plannerExecutor;

    private final CapabilityPromptRenderer promptRenderer;

    private final HistoryPlanner historyPlanner;

    private final MdsKnowledgeQa knowledgeQa;

    private final List<SupportedCapability> supportedCapabilities;

    private final String scopeMessage;

    MdsBusinessQuery(MdsQueries queries, Planner planner) {
        this(queries, (catalog, message, history) -> planner.propose(catalog, message), null);
    }

    MdsBusinessQuery(MdsQueries queries, HistoryPlanner planner) {
        this(queries, planner, null);
    }

    MdsBusinessQuery(MdsQueries queries, HistoryPlanner planner, MdsKnowledgeQa knowledgeQa) {
        this(MdsCapabilityCatalog.assemble(queries), planner, knowledgeQa);
    }

    private MdsBusinessQuery(MdsCapabilityCatalog.Assembly assembly, HistoryPlanner planner,
            MdsKnowledgeQa knowledgeQa) {
        this(assembly.metadata(), assembly.plannerExecutor(), new CapabilityPromptRenderer(), planner, knowledgeQa);
    }

    MdsBusinessQuery(MdsCapabilityCatalog.Metadata metadata, PlannerBusinessQueryExecutor<String> plannerExecutor,
            CapabilityPromptRenderer promptRenderer, HistoryPlanner planner, MdsKnowledgeQa knowledgeQa) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.plannerExecutor = Objects.requireNonNull(plannerExecutor, "plannerExecutor");
        this.promptRenderer = Objects.requireNonNull(promptRenderer, "promptRenderer");
        this.historyPlanner = Objects.requireNonNull(planner, "planner");
        this.knowledgeQa = knowledgeQa;
        this.scopeMessage = metadata.scopeSummary();
        this.supportedCapabilities = metadata.descriptions()
            .stream()
            .map(description -> supportedCapability(description, metadata.meta(description.id()).kind()))
            .toList();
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
        String trimmed = message.strip();
        RenderedCandidates rendered = promptRenderer.renderFull(metadata.descriptions());
        var proposal = resolve(rendered, trimmed, history);
        logProposal(proposal);
        validateProposal(proposal);
        validateReadOnlyIntent(trimmed, proposal);
        validateQueryRequirements(trimmed, proposal);
        if (proposal.intent() == Intent.CAPABILITY_DISCOVERY) {
            return executeCapabilityDiscovery();
        }
        if (proposal.intent() == Intent.KNOWLEDGE_QA) {
            return executeKnowledgeQa(trimmed, history, reader);
        }
        var arguments = new java.util.LinkedHashMap<>(proposal.arguments());
        validateObjectRelatedSemantics(trimmed, proposal, arguments);
        String resolvedIdent = resolveIdent(trimmed, proposal, arguments, history);
        return executePlan(proposal, arguments, resolvedIdent, rendered, credential);
    }

    private Reply executeCapabilityDiscovery() {
        var data = new AgentQueryResult<>(supportedCapabilities.size(), supportedCapabilities, "assistant-capabilities",
                CAPABILITIES_CAPABILITY, "table");
        return new Reply(data, "", capabilitiesAnswer(data), Intent.CAPABILITY_DISCOVERY);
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
        if (unsupportedProposal(proposal)) {
            throw new Notice("QUERY_UNSUPPORTED", scopeMessage, null, null);
        }
        boolean capabilityDiscovery = proposal.intent() == Intent.CAPABILITY_DISCOVERY;
        if (capabilityDiscovery != CAPABILITIES_CAPABILITY.equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), proposal.capability());
        }
        boolean knowledgeQuery = proposal.intent() == Intent.KNOWLEDGE_QA;
        if (knowledgeQuery != KNOWLEDGE_QA_CAPABILITY.equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), proposal.capability());
        }
        if (knowledgeQuery && knowledgeQa == null) {
            throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), proposal.capability());
        }
    }

    private static boolean unsupportedProposal(Proposal proposal) {
        return proposal == null || proposal.intent() == null || proposal.intent() == Intent.UNSUPPORTED
                || proposal.capability() == null || "unsupported".equals(proposal.capability());
    }

    private void validateReadOnlyIntent(String message, Proposal proposal) {
        if (proposal.intent() == Intent.KNOWLEDGE_QA) {
            return;
        }
        if (isWriteRequest(message)) {
            throw new Notice("QUERY_UNSUPPORTED", "当前助手仅支持只读查询，不支持新增、修改、删除或部署等写入操作。" + scopeMessage, Intent.UNSUPPORTED,
                    "unsupported");
        }
    }

    private static boolean isWriteRequest(String message) {
        if (WRITE_ACTION.matcher(message).find()) {
            return true;
        }
        if (READ_DEPLOYMENT_STATUS.matcher(message).replaceAll("").contains("部署")) {
            return true;
        }
        if (READ_DISPATCH_STATUS.matcher(message).replaceAll("").contains("下发")) {
            return true;
        }
        return HYPOTHETICAL_MODIFICATION.matcher(message).replaceAll("").contains("修改");
    }

    private static void validateQueryRequirements(String message, Proposal proposal) {
        for (var requirement : QUERY_REQUIREMENTS) {
            if (requirement.question().matcher(message).find()
                    && !requirement.capability().equals(proposal.capability())) {
                throw new Notice("QUERY_CLARIFY", requirement.clarification(), proposal.intent(),
                        proposal.capability());
            }
        }
        if (MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW.equals(proposal.capability())
                && !FORMULA_REQUEST.matcher(message).find()) {
            throw new Notice("QUERY_CLARIFY", "请确认是否需要包含计算公式和表达式，或仅查询量测项配置。", proposal.intent(), proposal.capability());
        }
    }

    private record QueryRequirement(Pattern question, String capability, String clarification) {

        private QueryRequirement(String question, String capability, String clarification) {
            this(Pattern.compile(question, Pattern.CASE_INSENSITIVE), capability, clarification);
        }

    }

    private static void validateObjectRelatedSemantics(String message, Proposal proposal,
            Map<String, String> arguments) {
        if (!MdsCapabilityCatalog.OBJECT_RELATED.equals(proposal.capability())) {
            return;
        }
        String mismatch = objectRelatedMismatchMessage(arguments.getOrDefault("objectType", "").strip(),
                arguments.getOrDefault("ident", "").strip(), message.toLowerCase(java.util.Locale.ROOT));
        if (mismatch != null) {
            throw new Notice("QUERY_CLARIFY", mismatch, proposal.intent(), proposal.capability());
        }
    }

    private static String objectRelatedMismatchMessage(String objectType, String ident, String lowerMessage) {
        if (EQUIPMENT_TARGET.matcher(lowerMessage)
            .results()
            .anyMatch(match -> match.group(1).equals(ident.toLowerCase(java.util.Locale.ROOT)))) {
            return "equipment".equals(objectType) ? null : "问题明确指定设备，请确认关联查询的对象类型。";
        }
        boolean machineRecipe = mentionsMachineRecipe(lowerMessage);
        boolean logicalRecipe = mentionsLogicalRecipe(lowerMessage);
        if ("equipment".equals(objectType) && isRecipeTarget(ident, machineRecipe, logicalRecipe)) {
            return "问题指向配方而非设备，请确认关联查询的对象类型（机台配方为 recipe，逻辑配方为 lrcp，设备为 equipment）。";
        }
        return recipeKindMismatchMessage(objectType, machineRecipe, logicalRecipe);
    }

    private static boolean isRecipeTarget(String ident, boolean machineRecipe, boolean logicalRecipe) {
        return machineRecipe || logicalRecipe || isNamespacedIdent(ident);
    }

    private static String recipeKindMismatchMessage(String objectType, boolean machineRecipe, boolean logicalRecipe) {
        if (!"lrcp".equals(objectType) && logicalRecipe && !machineRecipe) {
            return "问题指向逻辑配方（lrcp）而非机台配方（recipe），请确认关联查询的对象类型。";
        }
        if (!"recipe".equals(objectType) && machineRecipe && !logicalRecipe) {
            return "问题指向机台配方（recipe）而非逻辑配方（lrcp），请确认关联查询的对象类型。";
        }
        return null;
    }

    private static boolean mentionsMachineRecipe(String lowerMessage) {
        return lowerMessage.contains("机台配方") || lowerMessage.contains("machine recipe");
    }

    private static boolean mentionsLogicalRecipe(String lowerMessage) {
        return lowerMessage.contains("逻辑配方") || lowerMessage.contains("logical recipe")
                || lowerMessage.contains("lrcp");
    }

    private static boolean isNamespacedIdent(String ident) {
        return !ident.isEmpty() && MdsObjectType.NAMESPACED_VERSIONED_FULL_PATTERN.matcher(ident).matches();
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
        List<String> currentVersioned = versionedTokens(message);
        if (currentVersioned.size() > 1) {
            throw new Notice("QUERY_CLARIFY", "请只提供一个业务标识。", proposal.intent(), proposal.capability());
        }
        var ident = arguments.getOrDefault("ident", "").strip();
        Optional<String> previousIdent = previousIdent(history);
        boolean mayInherit = currentVersioned.isEmpty() && previousIdent.isPresent();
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
            RenderedCandidates rendered, Supplier<String> credential) {
        try {
            var data = plannerExecutor.execute(new Plan(proposal.capability(), arguments), rendered, credential);
            return new Reply(data, criterion(arguments), answer(data, resolvedIdent), proposal.intent());
        }
        catch (InvalidPlan error) {
            if ("UNKNOWN_CAPABILITY".equals(error.code())) {
                throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), proposal.capability());
            }
            throw new Notice("QUERY_CLARIFY", "请提供" + error.getMessage() + "。", proposal.intent(),
                    proposal.capability());
        }
        catch (MdsObjectType.InvalidIdentException error) {
            throw new Notice("QUERY_CLARIFY", error.getMessage() + "。", proposal.intent(), proposal.capability());
        }
    }

    private Proposal resolve(RenderedCandidates rendered, String message, List<JdbcMdsConversationStore.Turn> history) {
        String catalogPrompt = rendered.promptText() + CAPABILITIES_PROMPT
                + (knowledgeQa == null ? "" : KNOWLEDGE_CAPABILITY_PROMPT);
        return historyPlanner.propose(catalogPrompt, message, List.copyOf(history));
    }

    private boolean requiresIdent(String capabilityId) {
        return metadata.descriptions()
            .stream()
            .filter(capability -> capability.id().equals(capabilityId))
            .flatMap(capability -> capability.parameters().stream())
            .anyMatch(parameter -> "ident".equals(parameter.name()) && parameter.required());
    }

    private static List<String> versionedTokens(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return IDENT.matcher(text)
            .results()
            .map(match -> match.group())
            .filter(MdsBusinessQuery::isVersionedToken)
            .toList();
    }

    private static boolean isVersionedToken(String token) {
        return MdsObjectType.VERSIONED_FULL_PATTERN.matcher(token).matches()
                || MdsObjectType.NAMESPACED_VERSIONED_FULL_PATTERN.matcher(token).matches();
    }

    private static Optional<String> previousIdent(List<JdbcMdsConversationStore.Turn> history) {
        if (history.isEmpty()) {
            return Optional.empty();
        }
        var identifiers = versionedTokens(history.getLast().question());
        return identifiers.size() == 1 ? Optional.of(identifiers.getFirst()) : Optional.empty();
    }

    private static SupportedCapability supportedCapability(CapabilityDescription capability, String kind) {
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
            .collect(Collectors.joining(", "));
    }

    private String answer(AgentQueryResult<?> data, String ident) {
        if (CAPABILITIES_CAPABILITY.equals(data.capability())) {
            return capabilitiesAnswer(data);
        }
        if (data.total() == 0) {
            return "MDS 未返回匹配记录，请核对查询条件。";
        }
        var meta = metadata.meta(data.capability());
        if (meta != null) {
            return meta.summarizer().apply(data, ident);
        }
        return "找到 " + data.total() + " 条匹配记录。";
    }

    private static String capabilitiesAnswer(AgentQueryResult<?> data) {
        var combined = data.rows()
            .stream()
            .map(SupportedCapability.class::cast)
            .filter(capability -> MdsCapabilityCatalog.KIND_COMPOSITE.equals(capability.kind()))
            .map(capability -> capability.capability() + "（" + capability.description() + "）")
            .collect(Collectors.joining("；"));
        return "当前支持 " + data.total() + " 项查询能力。跨接口组合查询有 " + combined + "，完整清单见下方。";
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
