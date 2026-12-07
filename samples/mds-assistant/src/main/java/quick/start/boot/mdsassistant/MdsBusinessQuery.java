package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.InvalidPlan;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan;
import quick.start.boot.agentplatform.core.CapabilityPromptRenderer;
import quick.start.boot.agentplatform.core.PlannerBusinessQueryExecutor;
import quick.start.boot.agentplatform.core.RenderedCandidates;

/** 模型独占语言理解；本入口只验证提案、范围与权限，再执行注册的只读能力。 */
final class MdsBusinessQuery {

    private static final String CAPABILITIES_CAPABILITY = "assistant.capabilities";
    static final String KNOWLEDGE_QA_CAPABILITY = "knowledge.qa";

    private static final String CAPABILITIES_PROMPT = "\nassistant.capabilities: 说明当前助手支持的 MDS 查询能力; routing hints: 了解助手的能力范围、可查询业务范围和跨接口组合场景; parameters: none";

    private static final String KNOWLEDGE_CAPABILITY_PROMPT = "\nknowledge.qa: 依据已授权的 MDS 设计文档回答规范、概念和术语问题; parameters: none";

    private final MdsCapabilityCatalog.Metadata metadata;

    private final PlannerBusinessQueryExecutor<String> plannerExecutor;

    private final RenderedCandidates rendered;

    private final HistoryPlanner historyPlanner;

    private final MdsKnowledgeQa knowledgeQa;

    private final List<SupportedCapability> supportedCapabilities;

    private final String scopeMessage;

    MdsBusinessQuery(MdsQueries queries, HistoryPlanner planner) {
        this(queries, planner, null);
    }

    MdsBusinessQuery(MdsQueries queries, HistoryPlanner planner, MdsKnowledgeQa knowledgeQa) {
        this(MdsCapabilityCatalog.assemble(queries), planner, knowledgeQa);
    }

    private MdsBusinessQuery(MdsCapabilityCatalog.Assembly assembly, HistoryPlanner planner,
            MdsKnowledgeQa knowledgeQa) {
        this(assembly.metadata(), assembly.plannerExecutor(),
                new CapabilityPromptRenderer().renderFull(assembly.metadata().descriptions()), planner, knowledgeQa);
    }

    MdsBusinessQuery(MdsCapabilityCatalog.Metadata metadata, PlannerBusinessQueryExecutor<String> executor,
            RenderedCandidates rendered, HistoryPlanner planner, MdsKnowledgeQa knowledgeQa) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.plannerExecutor = Objects.requireNonNull(executor, "executor");
        this.rendered = Objects.requireNonNull(rendered, "rendered");
        this.historyPlanner = Objects.requireNonNull(planner, "planner");
        this.knowledgeQa = knowledgeQa;
        this.scopeMessage = metadata.scopeSummary();
        this.supportedCapabilities = metadata.descriptions()
            .stream()
            .map(description -> supportedCapability(description, metadata.meta(description.id()).kind()))
            .toList();
    }

    Reply run(String message, Supplier<String> credential, List<JdbcMdsConversationStore.Turn> history,
            MdsKnowledgeRetriever.Reader reader, Consumer<String> authorize) {
        return runWithCandidates(message, credential, history, reader, authorize, rendered);
    }

    Reply run(String message, Supplier<String> credential, List<JdbcMdsConversationStore.Turn> history,
            MdsKnowledgeRetriever.Reader reader, Consumer<String> authorize, List<String> grantedCapabilities) {
        var granted = Set.copyOf(Objects.requireNonNull(grantedCapabilities, "grantedCapabilities"));
        var descriptions = metadata.descriptions()
            .stream()
            .filter(capability -> rendered.includedIds().contains(capability.id()) && granted.contains(capability.id()))
            .toList();
        var candidates = new CapabilityPromptRenderer().renderFull(descriptions);
        return runWithCandidates(message, credential, history, reader, authorize, candidates);
    }

    private Reply runWithCandidates(String message, Supplier<String> credential,
            List<JdbcMdsConversationStore.Turn> history, MdsKnowledgeRetriever.Reader reader,
            Consumer<String> authorize, RenderedCandidates candidates) {
        Objects.requireNonNull(credential, "credential");
        Objects.requireNonNull(authorize, "authorize");
        String catalog = candidates.promptText() + CAPABILITIES_PROMPT
                + (knowledgeQa == null ? "" : KNOWLEDGE_CAPABILITY_PROMPT);
        var proposal = historyPlanner.propose(catalog, message, List.copyOf(history));
        validateProposal(proposal, candidates);
        if (proposal.intent() == Intent.CAPABILITY_DISCOVERY) {
            var data = new AgentQueryResult<>(supportedCapabilities.size(), supportedCapabilities,
                    "MDS capability catalog", CAPABILITIES_CAPABILITY, "table");
            return new Reply(data, "", capabilitiesAnswer(data), Intent.CAPABILITY_DISCOVERY);
        }
        if (proposal.intent() == Intent.KNOWLEDGE_QA) {
            return executeKnowledgeQa(message, history, reader);
        }
        validateScope(proposal);
        try {
            // executor 先检查注册白名单与参数 Schema，权限检查通过后才允许签发业务凭据。
            var data = plannerExecutor.execute(new Plan(proposal.capability(), proposal.arguments()), candidates,
                    () -> {
                        authorize.accept(proposal.capability());
                        return credential.get();
                    });
            return new Reply(data, criterion(proposal.arguments()),
                    answer(data, proposal.arguments().getOrDefault("ident", "")), proposal.intent());
        }
        catch (MdsQueries.QueryDenied error) {
            throw new PermissionDenied(proposal.capability(), error);
        }
        catch (org.springframework.web.server.ResponseStatusException error) {
            if (error.getStatusCode().value() != 403)
                throw error;
            throw new PermissionDenied(proposal.capability(), error);
        }
        catch (MdsObjectType.InvalidIdentException error) {
            throw new Notice("QUERY_CLARIFY", error.getMessage() + "。", proposal.intent(), proposal.capability());
        }
        catch (InvalidPlan error) {
            throw new Notice("QUERY_CLARIFY", "请重新提案：" + error.getMessage() + "。", proposal.intent(),
                    proposal.capability());
        }
    }

    private void validateProposal(Proposal proposal, RenderedCandidates candidates) {
        validateEnvelope(proposal);
        if (proposal.intent() == Intent.BUSINESS_QUERY) {
            validateBusinessCapability(proposal, candidates);
            return;
        }
        validateNonBusinessProposal(proposal);
        switch (proposal.intent()) {
            case CLARIFY -> throw new Notice("QUERY_CLARIFY", proposal.reason(), proposal.intent(), null);
            case UNSUPPORTED -> throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), null);
            case KNOWLEDGE_QA -> {
                if (knowledgeQa == null)
                    throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), proposal.capability());
            }
            default -> {
            }
        }
    }

    private static void validateEnvelope(Proposal proposal) {
        if (proposal == null || proposal.intent() == null || proposal.scope() == null || proposal.arguments() == null) {
            throw invalid(proposal, "提案缺少 intent、scope 或 arguments，请重新提案。");
        }
    }

    private void validateBusinessCapability(Proposal proposal, RenderedCandidates candidates) {
        if (proposal.capability() == null || metadata.meta(proposal.capability()) == null
                || !candidates.includedIds().contains(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", scopeMessage, proposal.intent(), proposal.capability());
        }
    }

    private static void validateNonBusinessScope(Proposal proposal) {
        if (proposal.scope() != Scope.NONE || proposal.page() != null || !proposal.arguments().isEmpty()) {
            throw invalid(proposal, "非业务查询不得携带对象参数、查询范围或分页。");
        }
    }

    private static void validateNonBusinessProposal(Proposal proposal) {
        validateNonBusinessScope(proposal);
        String expected = switch (proposal.intent()) {
            case CAPABILITY_DISCOVERY -> CAPABILITIES_CAPABILITY;
            case KNOWLEDGE_QA -> KNOWLEDGE_QA_CAPABILITY;
            default -> null;
        };
        if (!Objects.equals(expected, proposal.capability())) {
            throw invalid(proposal, "intent 与 capability 不一致。");
        }
        if (proposal.intent() == Intent.CLARIFY && (proposal.reason() == null || proposal.reason().isBlank())) {
            throw invalid(proposal, "澄清结果必须说明需要补充的信息。");
        }
    }

    private static void validateScope(Proposal proposal) {
        if (proposal.scope() == Scope.GLOBAL) {
            validateGlobalPage(proposal);
            // 上游尚无可验证的服务端分页契约；截断返回行不能限制全量读取，故当前允许全局的能力集合为空。
            throw new Notice("QUERY_SCOPE_DENIED", "当前能力未开放有界全局查询，请提供具体对象后重新提案。", proposal.intent(),
                    proposal.capability());
        }
        if (proposal.scope() != Scope.TARGETED || proposal.page() != null) {
            throw invalid(proposal, "业务查询必须显式声明定向范围，定向查询不得携带全局分页。");
        }
        String ident = proposal.arguments().get("ident");
        if (ident == null || ident.isBlank()) {
            throw invalid(proposal, "定向查询必须提供准确的对象标识；不能省略过滤条件扩大范围。");
        }
    }

    private static void validateGlobalPage(Proposal proposal) {
        var page = proposal.page();
        if (page == null || page.offset() == null || page.limit() == null || page.offset() < 0 || page.offset() > 1000
                || page.limit() < 1 || page.limit() > 20) {
            throw invalid(proposal, "全局提案必须显式提供分页，offset 为 0..1000，limit 为 1..20。");
        }
        if (!proposal.arguments().isEmpty()) {
            throw invalid(proposal, "全局提案不得同时携带定向对象参数。");
        }
    }

    private static Notice invalid(Proposal proposal, String message) {
        return new Notice("QUERY_CLARIFY", message, proposal == null ? null : proposal.intent(),
                proposal == null ? null : proposal.capability());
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
        return "当前目录登记 " + data.total() + " 项查询能力，全局执行当前关闭。跨接口组合查询有 " + combined + "，完整清单见下方。";
    }

    record Reply(AgentQueryResult<?> data, String criterion, String answer, Intent intent) {

    }

    record SupportedCapability(String capability, String kind, String description, String parameters, String examples) {

    }

    public enum Intent {

        CAPABILITY_DISCOVERY, BUSINESS_QUERY, KNOWLEDGE_QA, CLARIFY, UNSUPPORTED

    }

    public enum Scope {

        NONE, TARGETED, GLOBAL

    }

    public record Page(Integer offset, Integer limit) {
    }

    public record Proposal(Intent intent, String capability, Map<String, String> arguments, Scope scope, Page page,
            String reason) {
        public Proposal {
            arguments = arguments == null ? null : Map.copyOf(arguments);
        }

    }

    @FunctionalInterface
    interface HistoryPlanner {

        Proposal propose(String catalog, String message, List<JdbcMdsConversationStore.Turn> history);

    }

    static final class PermissionDenied extends RuntimeException {

        private final String capability;

        PermissionDenied(String capability, RuntimeException cause) {
            super(cause);
            this.capability = capability;
        }

        String capability() {
            return capability;
        }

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
