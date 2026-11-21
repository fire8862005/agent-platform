package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan;

final class MdsBusinessQuery {

    private static final Pattern IDENT = Pattern.compile("[A-Za-z0-9_.-]+");

    private static final Map<String, String> DEPLOYMENT_STATES = Map.of("", "未返回状态", "Deployed", "已部署", "WaitForDeploy",
            "待部署", "Deploying", "部署中", "FailToDeploy", "部署失败");

    private static final String SCOPE = "当前可查 MDS 的最新版流程、指定版本详情、CPO 流程及操作、流程步骤总览、历史版本、部署状态、设备主数据、设备列表和步骤主数据。";

    private static final String CAPABILITIES_CAPABILITY = "assistant.capabilities";

    private final BusinessQueryCatalog<String> catalog;

    private final Planner planner;

    private final String instructions;

    MdsBusinessQuery(MdsQueries queries, Planner planner) {
        this.planner = planner;
        var queryCatalog = MdsCapabilityCatalog.create(queries);
        var queryCapabilities = queryCatalog.capabilities();
        var supportedCapabilities = queryCatalog.descriptions()
            .stream()
            .map(MdsBusinessQuery::supportedCapability)
            .toList();
        var capabilities = new java.util.ArrayList<>(queryCapabilities);
        capabilities.add(new Capability<>(CAPABILITIES_CAPABILITY, "说明当前助手支持的 MDS 查询能力", List.of(),
                List.of("询问当前助手支持哪些查询能力", "询问有哪些组合能力可以查询"),
                (token, args) -> new AgentQueryResult<>(supportedCapabilities.size(), supportedCapabilities,
                        "assistant-capabilities", CAPABILITIES_CAPABILITY, "table")));
        this.catalog = new BusinessQueryCatalog<>(capabilities);
        this.instructions = catalog.plannerDescription();
    }

    Reply run(String message, Supplier<String> credential) {
        var proposal = resolve(message.strip());
        if (proposal == null || proposal.capability() == null || "unsupported".equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE);
        }
        var arguments = proposal.arguments();
        var ident = arguments.getOrDefault("ident", "").strip();
        if (asksAboutCapabilities(message) && !CAPABILITIES_CAPABILITY.equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE);
        }
        if (isUnfilteredLatestFlow(proposal.capability(), ident) && !hasLatestFlowIntent(message)) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE);
        }
        if (MdsCapabilityCatalog.VERSIONED_IDENT_PATTERN.matcher(message).results().count() > 1) {
            throw new Notice("QUERY_CLARIFY", "请只提供一个业务标识。");
        }
        if (!ident.isEmpty() && IDENT.matcher(message).results().noneMatch(match -> match.group().equals(ident))) {
            throw new Notice("QUERY_CLARIFY", "请提供准确的业务标识。");
        }
        try {
            Supplier<String> queryCredential = CAPABILITIES_CAPABILITY.equals(proposal.capability()) ? () -> ""
                    : credential;
            var data = catalog.execute(new Plan(proposal.capability(), arguments), queryCredential);
            return new Reply(data, criterion(arguments), answer(data, ident));
        }
        catch (BusinessQueryCatalog.InvalidPlan error) {
            if ("UNKNOWN_CAPABILITY".equals(error.code())) {
                throw new Notice("QUERY_UNSUPPORTED", SCOPE);
            }
            throw new Notice("QUERY_CLARIFY", "请提供" + error.getMessage() + "。");
        }
    }

    private Proposal resolve(String message) {
        return planner.propose(instructions, message);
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

    private static boolean isUnfilteredLatestFlow(String capability, String ident) {
        return MdsCapabilityCatalog.LATEST_FLOW.equals(capability) && ident.isEmpty();
    }

    private static boolean hasLatestFlowIntent(String message) {
        return message.contains("最新版") || message.contains("流程数量") || message.contains("统计流程");
    }

    private static boolean asksAboutCapabilities(String message) {
        return message.contains("有什么组合能力") || message.contains("哪些组合能力") || message.contains("有哪些能力")
                || message.contains("支持哪些能力") || message.contains("当前助手") && message.contains("能力");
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
            var combined = data.rows()
                .stream()
                .map(SupportedCapability.class::cast)
                .filter(capability -> "跨接口组合".equals(capability.kind()))
                .map(capability -> capability.capability() + "（" + capability.description() + "）")
                .collect(Collectors.joining("；"));
            return "当前支持 " + data.total() + " 项查询能力。跨接口组合查询有 " + combined + "，完整清单见下方。";
        }
        if (data.total() == 0) {
            return "MDS 未返回匹配记录，请核对查询条件。";
        }
        var first = data.rows().stream().findFirst().orElse(null);
        if (first instanceof MdsQueries.Equipment equipment) {
            return "找到设备 " + equipment.ident() + " 的主数据，资料见下方。";
        }
        if (first instanceof MdsQueries.StepMaster step) {
            return "找到步骤 " + step.ident() + " 的主数据，资料见下方。";
        }
        if (first instanceof MdsQueries.FlowDetail detail) {
            return "流程 " + detail.ident() + " 包含 " + detail.operationCount() + " 个操作。";
        }
        if (first instanceof MdsQueries.FlowStepOverview overview) {
            return "流程 " + overview.flowIdent() + " 的步骤和步骤主数据见下方。";
        }
        if (first instanceof MdsQueries.CpoFlowDetail detail) {
            return "CPO 流程 " + detail.ident() + " 包含 " + detail.operationCount() + " 个对应操作。";
        }
        if (first instanceof MdsQueries.CpoOperationOverview overview) {
            return "CPO 流程 " + overview.flowIdent() + " 的操作配置与步骤主数据见下方。";
        }
        if (MdsCapabilityCatalog.FLOW_DEPLOYMENT.equals(data.capability()) && first instanceof MdsQueries.Flow flow) {
            return "流程 " + flow.ident() + " 的部署状态为" + DEPLOYMENT_STATES.getOrDefault(flow.state(), flow.state()) + "。";
        }
        if (MdsCapabilityCatalog.FLOW_VERSIONS.equals(data.capability())) {
            return "流程 " + ident + " 有 " + data.total() + " 个可见版本。";
        }
        return "找到 " + data.total() + " 条最新版流程。";
    }

    record Reply(AgentQueryResult<?> data, String criterion, String answer) {
    }

    record SupportedCapability(String capability, String kind, String description, String parameters, String examples) {
    }

    public record Proposal(String capability, Map<String, String> arguments) {

        public Proposal {
            arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        }

    }

    @FunctionalInterface
    interface Planner {

        Proposal propose(String catalog, String message);

    }

    static final class Notice extends RuntimeException {

        private final String code;

        Notice(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }

    }

}
