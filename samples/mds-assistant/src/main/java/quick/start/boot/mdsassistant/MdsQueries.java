package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor;

final class MdsQueries {

    static final String SOURCE = "/utility/flow/searchFlowList";
    static final String DETAIL_SOURCE = "/utility/flow/searchFlowDetail";
    static final String LATEST_CAPABILITY = "flow.latest";
    static final String DETAIL_CAPABILITY = "flow.detail";
    static final String VERSIONS_CAPABILITY = "flow.versions";
    static final String DEPLOYMENT_CAPABILITY = "flow.deployment";
    static final String FLOW_STEP_CAPABILITY = "flow.step.overview";
    static final String EQUIPMENT_CAPABILITY = "equipment.master";
    static final String EQUIPMENT_LIST_CAPABILITY = "equipment.list";
    static final String STEP_CAPABILITY = "step.master";

    private static final String EQUIPMENT_SOURCE = "/api/EQ01/SvcGetObjectInfo";

    private static final String EQUIPMENT_LIST_SOURCE = "/utility/aac/eqp/list";

    private static final String STEP_SOURCE = "/utility/flow/step/searchStepList";

    private static final String FLOW_STEP_SOURCE = DETAIL_SOURCE + " + " + STEP_SOURCE;

    private final RestClient client;

    private final BusinessQueryPlanExecutor<String> planExecutor = new BusinessQueryPlanExecutor<>();

    private final BusinessQueryPlanExecutor.Plan<String, FlowStepOverview> flowStepOverviewPlan;

    MdsQueries(RestClient client) {
        this.client = client;
        this.flowStepOverviewPlan = flowStepOverviewPlan();
    }

    AgentQueryResult<Flow> flows(String token, String processId) {
        return flowList(token, true, LATEST_CAPABILITY,
                row -> processId.isBlank() || processId.equals(field(row, "processId")));
    }

    AgentQueryResult<Flow> flowVersions(String token, String processId) {
        return flowList(token, false, VERSIONS_CAPABILITY, row -> processId.equals(field(row, "processId")));
    }

    AgentQueryResult<Flow> flowDeployment(String token, String ident) {
        return flowList(token, false, DEPLOYMENT_CAPABILITY, row -> ident.equals(field(row, "ident")));
    }

    AgentQueryResult<Equipment> equipment(String token, String ident) {
        var body = query(EQUIPMENT_SOURCE, token, Map.of("ident", ident, "productionDataFlag", false),
                Map.of("MPERM_OP_ID", "Equipment_Search"));
        if (body.isNull() || body.isMissingNode() || body.isObject() && field(body, "ident").isBlank()) {
            return new AgentQueryResult<>(0, List.of(), EQUIPMENT_SOURCE, EQUIPMENT_CAPABILITY, "detail");
        }
        if (!ident.equals(field(body, "ident"))) {
            throw new IllegalStateException("MDS returned a different equipment identifier");
        }
        var equipment = new Equipment(ident,
                List.of(new Field("设备标识", ident), new Field("所属工厂", field(body, "fabIdent")),
                        new Field("设备种类", field(body, "eqpKind")), new Field("设备类别", field(body, "eqpCategory")),
                        new Field("主数据部署状态", field(body, "curSetupState"))));
        return new AgentQueryResult<>(1, List.of(equipment), EQUIPMENT_SOURCE, EQUIPMENT_CAPABILITY, "detail");
    }

    AgentQueryResult<EquipmentRow> equipmentList(String token) {
        var body = query(EQUIPMENT_LIST_SOURCE, token, Map.of());
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid equipment list result");
        }
        var rows = StreamSupport.stream(body.spliterator(), false)
            .limit(20)
            .map(row -> new EquipmentRow(field(row, "ident"), field(row, "eqpCategory"), field(row, "curWorkState"),
                    field(row, "curSetupState")))
            .toList();
        return new AgentQueryResult<>(body.size(), rows, EQUIPMENT_LIST_SOURCE, EQUIPMENT_LIST_CAPABILITY, "table");
    }

    AgentQueryResult<StepMaster> stepMaster(String token, String ident) {
        return stepMaster(token, List.of(ident));
    }

    AgentQueryResult<StepMaster> stepMaster(String token, List<String> idents) {
        var requested = idents.stream().map(String::strip).filter(ident -> !ident.isBlank()).distinct().toList();
        if (requested.isEmpty()) {
            return new AgentQueryResult<>(0, List.of(), STEP_SOURCE, STEP_CAPABILITY, "detail");
        }
        var body = query(STEP_SOURCE, token, Map.of("idents", requested, "productionDataFlag", false));
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid step result");
        }
        var rows = StreamSupport.stream(body.spliterator(), false)
            .filter(candidate -> requested.contains(field(candidate, "ident")))
            .map(value -> new StepMaster(field(value, "ident"), field(value, "description"), field(value, "stepName"),
                    field(value, "capabilityIdent"), field(value, "stepType"), field(value, "curSetupState")))
            .toList();
        return new AgentQueryResult<>(rows.size(), rows, STEP_SOURCE, STEP_CAPABILITY, "detail");
    }

    AgentQueryResult<FlowStepOverview> flowStepOverview(String token, String flowIdent) {
        return planExecutor.execute(flowStepOverviewPlan, Map.of("ident", flowIdent), () -> token);
    }

    private BusinessQueryPlanExecutor.Plan<String, FlowStepOverview> flowStepOverviewPlan() {
        return new BusinessQueryPlanExecutor.Plan<>(FLOW_STEP_CAPABILITY,
                List.of(new BusinessQueryPlanExecutor.Step<>("flow", Set.of(),
                        context -> flowDetail(context.credential(), context.arguments().get("ident"))),
                        new BusinessQueryPlanExecutor.Step<>("steps", Set.of("flow"), context -> {
                            var flow = onlyRow(context.dependency("flow"), FlowDetail.class);
                            return stepMaster(context.credential(), stepIdents(flow));
                        })),
                this::assembleFlowStepOverview);
    }

    private AgentQueryResult<FlowStepOverview> assembleFlowStepOverview(
            BusinessQueryPlanExecutor.ResultContext context) {
        var detailResult = context.dependency("flow");
        if (detailResult.total() == 0) {
            return new AgentQueryResult<>(0, List.of(), FLOW_STEP_SOURCE, context.planId(), "matrix");
        }
        var detail = onlyRow(detailResult, FlowDetail.class);
        var stepResult = context.dependency("steps");
        var stepsByIdent = stepResult.rows()
            .stream()
            .map(StepMaster.class::cast)
            .collect(Collectors.toUnmodifiableMap(StepMaster::ident, step -> step));
        var rows = detail.operations()
            .stream()
            .map(operation -> overview(detail.ident(), operation, stepsByIdent.get(operation.stepId())))
            .toList();
        return new AgentQueryResult<>(detail.operationCount(), rows, FLOW_STEP_SOURCE, context.planId(), "matrix");
    }

    private static List<String> stepIdents(FlowDetail detail) {
        return detail.operations()
            .stream()
            .map(FlowOperation::stepId)
            .filter(ident -> !ident.isBlank())
            .distinct()
            .toList();
    }

    private static <T> T onlyRow(AgentQueryResult<?> result, Class<T> type) {
        return result.rows()
            .stream()
            .filter(type::isInstance)
            .map(type::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("MDS returned an invalid intermediate query result"));
    }

    private AgentQueryResult<Flow> flowList(String token, boolean latest, String capability,
            Predicate<JsonNode> filter) {
        // The MDS processId search depends on an Oracle Text index that is absent in the
        // restored database.
        var body = query(SOURCE, token, Map.of("processId", "", "lastVersionFlag", latest));
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid flow result");
        }
        var matching = StreamSupport.stream(body.spliterator(), false).filter(filter).toList();
        var rows = matching.stream()
            .limit(20)
            .map(row -> new Flow(field(row, "ident"), field(row, "procType"), field(row, "curSetupState")))
            .toList();
        return new AgentQueryResult<>(matching.size(), rows, SOURCE, capability, "table");
    }

    AgentQueryResult<FlowDetail> flowDetail(String token, String flowIdent) {
        var body = query(DETAIL_SOURCE, token, Map.of("ident", flowIdent.strip()));
        if (!body.isObject()) {
            throw new IllegalStateException("MDS returned an invalid flow detail result");
        }
        if (field(body, "ident").isBlank()) {
            return new AgentQueryResult<>(0, List.of(), DETAIL_SOURCE, DETAIL_CAPABILITY, "detail");
        }
        if (!flowIdent.equals(field(body, "ident"))) {
            throw new IllegalStateException("MDS returned a different flow identifier");
        }
        var operationsNode = body.path("operationList");
        var operations = operationsNode.isArray() ? StreamSupport.stream(operationsNode.spliterator(), false)
            .limit(50)
            .map(row -> new FlowOperation(field(row, "opeNo"), stepIdent(row)))
            .toList() : List.<FlowOperation>of();
        var detail = new FlowDetail(field(body, "ident"), field(body, "processId"), field(body, "version"),
                field(body, "description"), field(body, "procType"),
                operationsNode.isArray() ? operationsNode.size() : 0, operations);
        return new AgentQueryResult<>(1, List.of(detail), DETAIL_SOURCE, DETAIL_CAPABILITY, "detail");
    }

    private static FlowStepOverview overview(String flowIdent, FlowOperation operation, StepMaster step) {
        return new FlowStepOverview(flowIdent, operation.operationNo(), operation.stepId(),
                step == null ? "" : step.stepName(), step == null ? "" : step.capability(),
                step == null ? "" : step.type(), step == null ? "" : step.state());
    }

    private JsonNode query(String path, String token, Map<String, ?> criteria) {
        return query(path, token, criteria, Map.of());
    }

    private JsonNode query(String path, String token, Map<String, ?> criteria, Map<String, String> businessHeaders) {
        try {
            var response = client.post().uri(path).contentType(MediaType.APPLICATION_JSON).headers(headers -> {
                headers.setBearerAuth(token);
                businessHeaders.forEach(headers::set);
            }).body(criteria).retrieve().body(JsonNode.class);
            if (response == null) {
                throw new IllegalStateException("MDS returned an empty response");
            }
            var code = response.path("code").asInt(-1);
            if (code == 401 || code == 403) {
                throw new QueryDenied();
            }
            if (code != 0) {
                throw new IllegalStateException("MDS query returned an error");
            }
            return response.path("body");
        }
        catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) {
                throw new QueryDenied();
            }
            throw error;
        }
    }

    private static String field(JsonNode row, String name) {
        return row.path(name).asText("");
    }

    private static String stepIdent(JsonNode row) {
        var stepIdent = field(row, "stepIdent");
        if (!stepIdent.isBlank()) {
            return stepIdent;
        }
        var stepId = field(row, "stepId");
        var stepVersion = field(row, "stepVersion");
        if (!stepId.isBlank() && !stepId.contains(".") && !stepVersion.isBlank()) {
            return stepId + "." + stepVersion;
        }
        return stepId;
    }

    record Flow(String ident, String type, String state) {
    }

    record FlowDetail(String ident, String processId, String version, String description, String procType,
            int operationCount, List<FlowOperation> operations) {
    }

    record FlowOperation(String operationNo, String stepId) {
    }

    record Equipment(String ident, List<Field> fields) {
    }

    record Field(String label, String value) {
    }

    record EquipmentRow(String ident, String category, String workState, String state) {
    }

    record StepMaster(String ident, String description, String stepName, String capability, String type, String state) {
    }

    record FlowStepOverview(String flowIdent, String operationNo, String stepIdent, String stepName, String capability,
            String stepType, String state) {
    }

    static final class QueryDenied extends RuntimeException {

    }

}
