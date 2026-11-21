package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Parameter;

final class MdsCapabilityCatalog {

    static final String LATEST_FLOW = "flow.latest";
    static final String FLOW_DETAIL = "flow.detail";
    static final String FLOW_VERSIONS = "flow.versions";
    static final String FLOW_DEPLOYMENT = "flow.deployment";
    static final String FLOW_STEP_OVERVIEW = "flow.step.overview";
    static final String EQUIPMENT_MASTER = "equipment.master";
    static final String EQUIPMENT_LIST = "equipment.list";
    static final String STEP_MASTER = "step.master";
    static final String CPO_FLOW_DETAIL = "cpo.flow.detail";
    static final String CPO_OPERATION_OVERVIEW = "cpo.operation.overview";

    private static final String IDENT = "[A-Za-z0-9_-]{1,128}";

    private static final String VERSIONED_IDENT = IDENT + "\\.[0-9]{1,12}";

    static final Pattern VERSIONED_IDENT_PATTERN = Pattern.compile(VERSIONED_IDENT);

    private MdsCapabilityCatalog() {
    }

    static BusinessQueryCatalog<String> create(MdsQueries queries) {
        var capabilities = new ArrayList<Capability<String>>();
        registerFlows(capabilities, queries);
        registerMasterData(capabilities, queries);
        registerCpo(capabilities, queries);
        return new BusinessQueryCatalog<>(capabilities);
    }

    private static void registerFlows(List<Capability<String>> capabilities, MdsQueries queries) {
        capabilities.add(Capability.singleParameter(LATEST_FLOW, "查询或统计最新版流程，可限定流程 ID",
                parameter("流程 ID，可省略", false, IDENT), List.of("查询最新版流程", "统计当前最新版流程数量"), queries::flows));
        capabilities.add(Capability.singleParameter(FLOW_DETAIL, "查询指定版本的流程概览、操作数量或步骤列表",
                parameter("完整流程标识（含版本），例如 B08DDFOXDWOXB.0", true, VERSIONED_IDENT),
                List.of("查询流程概览", "查询流程操作数量", "查看流程操作标识"), queries::flowDetail));
        capabilities.add(Capability.singleParameter(FLOW_STEP_OVERVIEW, "查询指定流程的操作、步骤名称、能力、类型和部署状态",
                parameter("完整流程标识（含版本），例如 B08DDFOXDWOXB.0", true, VERSIONED_IDENT),
                List.of("查询流程有哪些步骤", "查询每个步骤的能力、类型或部署状态"), queries::flowStepOverview));
        capabilities.add(Capability.singleParameter(FLOW_VERSIONS, "列出同一流程的历史和当前版本及部署状态",
                parameter("流程 ID（不含版本），例如 B08DDFOXDWOXB", true, IDENT), List.of("查询某流程有哪些版本", "查询流程历史版本"),
                queries::flowVersions));
        capabilities.add(Capability.singleParameter(FLOW_DEPLOYMENT, "查询指定版本是否已部署、当前部署状态",
                parameter("完整流程标识（含版本），例如 B08DDFOXDWOXB.0", true, VERSIONED_IDENT), List.of("查询指定版本是否已经部署", "查询流程部署状态"),
                queries::flowDeployment));
    }

    private static void registerMasterData(List<Capability<String>> capabilities, MdsQueries queries) {
        capabilities.add(Capability.singleParameter(EQUIPMENT_MASTER, "按设备 ID 查询设备主数据、所属工厂和设备种类",
                parameter("设备 ID，例如 ACME_MESA_EQP01", true, IDENT), List.of("查询设备所属工厂", "查询设备类别", "查询设备主数据"),
                queries::equipment));
        capabilities.add(new Capability<>(EQUIPMENT_LIST, "查询当前账号可见的设备主数据列表", List.of(), List.of("查询设备列表"),
                (token, args) -> queries.equipmentList(token)));
        capabilities.add(Capability.singleParameter(STEP_MASTER, "查询指定步骤的步骤名称、能力、类型和部署状态",
                parameter("完整步骤标识，例如 ACME_NOR_MEAS02.0", true, VERSIONED_IDENT), List.of("查询步骤名称", "查询步骤能力、类型或部署状态"),
                queries::stepMaster));
    }

    private static void registerCpo(List<Capability<String>> capabilities, MdsQueries queries) {
        capabilities.add(Capability.singleParameter(CPO_FLOW_DETAIL, "查询指定 CPO 流程及其对应操作、route、step、recipe、EDC 和对应操作配置",
                parameter("完整 CPO 流程标识（含版本）", true, VERSIONED_IDENT),
                List.of("查询 CPO 流程详情", "查询对应工艺流程操作配置", "查看流程的 route 和 EDC 配置"), queries::cpoFlowDetail));
        capabilities.add(Capability.singleParameter(CPO_OPERATION_OVERVIEW,
                "组合查询 CPO 操作配置和对应步骤主数据，按 MDS 返回的 stepIdent 关联", parameter("完整 CPO 流程标识（含版本）", true, VERSIONED_IDENT),
                List.of("查询 CPO 每个操作对应的步骤、route 和配置", "查看对应操作的步骤能力及部署状态"), queries::cpoOperationOverview));
    }

    private static Parameter parameter(String description, boolean required, String format) {
        return new Parameter("ident", description, required, Pattern.compile(format));
    }

}
