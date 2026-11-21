package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Parameter;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan;

final class MdsBusinessQuery {

    private static final String ID = "[A-Za-z0-9_-]{1,128}";

    private static final String VERSIONED = ID + "\\.[0-9]{1,12}";

    private static final Pattern IDENT = Pattern.compile("[A-Za-z0-9_.-]+");

    private static final Map<String, String> DEPLOYMENT_STATES = Map.of("", "未返回状态", "Deployed", "已部署", "WaitForDeploy",
            "待部署", "Deploying", "部署中", "FailToDeploy", "部署失败");

    private static final String SCOPE = "当前可查 MDS 的最新版流程、指定版本详情、流程步骤总览、历史版本、部署状态、设备主数据、设备列表和步骤主数据。";

    private final BusinessQueryCatalog<String> catalog;

    private final Planner planner;

    private final String instructions;

    MdsBusinessQuery(MdsQueries queries, Planner planner) {
        this.planner = planner;
        this.catalog = new BusinessQueryCatalog<>(List.of(
                Capability.singleParameter(MdsQueries.LATEST_CAPABILITY, "查询或统计最新版流程，可限定流程 ID",
                        parameter("流程 ID，可省略", false, ID), List.of("查询最新版流程", "统计当前最新版流程数量"), queries::flows),
                Capability.singleParameter(MdsQueries.DETAIL_CAPABILITY, "查询指定版本的流程概览、操作数量或步骤列表",
                        parameter("完整流程标识（含版本），例如 B08DDFOXDWOXB.0", true, VERSIONED),
                        List.of("查询流程概览", "查询流程操作数量", "查看流程操作标识"), queries::flowDetail),
                Capability.singleParameter(MdsQueries.FLOW_STEP_CAPABILITY, "查询指定流程的操作、步骤名称、能力、类型和部署状态",
                        parameter("完整流程标识（含版本），例如 B08DDFOXDWOXB.0", true, VERSIONED),
                        List.of("查询流程有哪些步骤", "查询每个步骤的能力、类型或部署状态"), queries::flowStepOverview),
                Capability.singleParameter(MdsQueries.VERSIONS_CAPABILITY, "列出同一流程的历史和当前版本及部署状态",
                        parameter("流程 ID（不含版本），例如 B08DDFOXDWOXB", true, ID), List.of("查询某流程有哪些版本", "查询流程历史版本"),
                        queries::flowVersions),
                Capability.singleParameter(MdsQueries.DEPLOYMENT_CAPABILITY, "查询指定版本是否已部署、当前部署状态",
                        parameter("完整流程标识（含版本），例如 B08DDFOXDWOXB.0", true, VERSIONED),
                        List.of("查询指定版本是否已经部署", "查询流程部署状态"), queries::flowDeployment),
                Capability.singleParameter(MdsQueries.EQUIPMENT_CAPABILITY, "按设备 ID 查询设备主数据、所属工厂和设备种类",
                        parameter("设备 ID，例如 ACME_MESA_EQP01", true, ID), List.of("查询设备所属工厂", "查询设备类别", "查询设备主数据"),
                        queries::equipment),
                new Capability<>(MdsQueries.EQUIPMENT_LIST_CAPABILITY, "查询当前账号可见的设备主数据列表", List.of(), List.of("查询设备列表"),
                        (token, args) -> queries.equipmentList(token)),
                Capability.singleParameter(MdsQueries.STEP_CAPABILITY, "查询指定步骤的步骤名称、能力、类型和部署状态",
                        parameter("完整步骤标识，例如 ACME_NOR_MEAS02.0", true, VERSIONED), List.of("查询步骤名称", "查询步骤能力、类型或部署状态"),
                        queries::stepMaster)));
        this.instructions = catalog.plannerDescription();
    }

    Reply run(String message, Supplier<String> credential) {
        var proposal = resolve(message.strip());
        if (proposal == null || proposal.capability() == null || "unsupported".equals(proposal.capability())) {
            throw new Notice("QUERY_UNSUPPORTED", SCOPE);
        }
        var arguments = proposal.arguments();
        var ident = arguments.getOrDefault("ident", "").strip();
        if (Pattern.compile(VERSIONED).matcher(message).results().count() > 1) {
            throw new Notice("QUERY_CLARIFY", "请只提供一个业务标识。");
        }
        if (!ident.isEmpty() && IDENT.matcher(message).results().noneMatch(match -> match.group().equals(ident))) {
            throw new Notice("QUERY_CLARIFY", "请提供准确的业务标识。");
        }
        try {
            var data = catalog.execute(new Plan(proposal.capability(), arguments), credential);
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

    private static Parameter parameter(String description, boolean required, String format) {
        return new Parameter("ident", description, required, Pattern.compile(format));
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
        if (MdsQueries.DEPLOYMENT_CAPABILITY.equals(data.capability()) && first instanceof MdsQueries.Flow flow) {
            return "流程 " + flow.ident() + " 的部署状态为" + DEPLOYMENT_STATES.getOrDefault(flow.state(), flow.state()) + "。";
        }
        if (MdsQueries.VERSIONS_CAPABILITY.equals(data.capability())) {
            return "流程 " + ident + " 有 " + data.total() + " 个可见版本。";
        }
        return "找到 " + data.total() + " 条最新版流程。";
    }

    record Reply(AgentQueryResult<?> data, String criterion, String answer) {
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
