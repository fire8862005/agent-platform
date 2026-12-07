package quick.start.boot.mdsassistant;

import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor;
import tools.jackson.databind.JsonNode;

class MdsQueries {

    static final String SOURCE = "/utility/flow/searchFlowList";

    static final String DETAIL_SOURCE = "/utility/flow/searchFlowDetail";

    static final String EQUIPMENT_SOURCE = "/api/EQ01/SvcGetObjectInfo";

    static final String STEP_SOURCE = "/utility/flow/step/searchStepList";

    static final String CPO_DETAIL_SOURCE = "/utility/cpo-flow/searchDetail";

    static final String CN_INFO_SOURCE = "/api/CN/SvcGetObjectInfo";

    static final String CN_CONTENTS_SOURCE = "/api/CN/SvcGetCnContents";

    static final String ROUTE_SOURCE = "/api/PC02/SvcGetObjectInfo";

    static final String ROUTE_HISTORY_SOURCE = "/api/PC02/SvcGetObjectHistory";

    static final String RECIPE_SOURCE = "/api/EQ11/SvcGetObjectInfo";

    static final String PRODUCT_SOURCE = "/api/PR03/SvcGetObjectInfo";

    static final String LRCP_SOURCE = "/api/EQ10/SvcGetObjectInfo";

    static final String RECIPE_RESOLUTION_SOURCE = "/utility/recipe/resolution/query";

    static final String EDC_PLAN_SOURCE = "/api/EQ12/SvcGetObjectInfo";

    static final String EDC_SPEC_SOURCE = "/api/EQ13/SvcGetObjectInfo";

    static final String FORMULA_SOURCE = "/api/EQ14/SvcGetObjectInfo";

    static final String FORMULA_SEARCH_SOURCE = "/api/EQ14/SvcSearchObjectInfo";

    static final int MAX_FORMULA_IDENTS = 50;

    private static final String FLOW_STEP_SOURCE = DETAIL_SOURCE + " + " + STEP_SOURCE;

    private static final String CPO_STEP_SOURCE = CPO_DETAIL_SOURCE + " + " + STEP_SOURCE;

    private static final String CN_OVERVIEW_SOURCE = CN_INFO_SOURCE + " + " + CN_CONTENTS_SOURCE;

    private static final String PRODUCT_PROCESS_SOURCE = PRODUCT_SOURCE + " + " + DETAIL_SOURCE + " + " + STEP_SOURCE;

    private static final String LRCP_EQUIPMENT_SOURCE = LRCP_SOURCE + " + " + RECIPE_RESOLUTION_SOURCE;

    private static final String EQUIPMENT_RECIPE_SOURCE = EQUIPMENT_SOURCE + " + " + RECIPE_RESOLUTION_SOURCE;

    private static final String EDC_PLAN_FORMULA_SOURCE = EDC_PLAN_SOURCE + " + " + FORMULA_SEARCH_SOURCE;

    static final Duration DEFAULT_COMPOSITE_TIMEOUT = Duration.ofSeconds(20);

    private final RestClient client;

    final boolean recipeVersionControl;

    private final Duration compositeTimeout;

    private final Clock clock;

    private final BusinessQueryPlanExecutor<String> planExecutor;

    private final BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> flowStepOverviewPlan;

    private final BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> cpoOperationOverviewPlan;

    MdsQueries(RestClient client) {
        this(client, false, DEFAULT_COMPOSITE_TIMEOUT, Clock.systemUTC());
    }

    MdsQueries(RestClient client, boolean recipeVersionControl) {
        this(client, recipeVersionControl, DEFAULT_COMPOSITE_TIMEOUT, Clock.systemUTC());
    }

    MdsQueries(RestClient client, boolean recipeVersionControl, Duration compositeTimeout) {
        this(client, recipeVersionControl, compositeTimeout, Clock.systemUTC());
    }

    MdsQueries(RestClient client, boolean recipeVersionControl, Duration compositeTimeout, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.recipeVersionControl = recipeVersionControl;
        this.compositeTimeout = Objects.requireNonNull(compositeTimeout, "compositeTimeout");
        if (compositeTimeout.isZero() || compositeTimeout.isNegative()) {
            throw new IllegalArgumentException("compositeTimeout must be positive");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
        this.planExecutor = new BusinessQueryPlanExecutor<>(this.clock);
        this.flowStepOverviewPlan = flowStepOverviewPlan();
        this.cpoOperationOverviewPlan = cpoOperationOverviewPlan();
    }

    boolean recipeVersionControl() {
        return recipeVersionControl;
    }

    AgentQueryResult<Flow> flows(String token, String processId) {
        return processFlows(token, true, MdsCapabilityCatalog.LATEST_FLOW, processId);
    }

    AgentQueryResult<Flow> flowVersions(String token, String processId) {
        return processFlows(token, false, MdsCapabilityCatalog.FLOW_VERSIONS, processId);
    }

    private AgentQueryResult<Flow> processFlows(String token, boolean latest, String capability, String processId) {
        if (processId == null || processId.isBlank())
            throw new IllegalArgumentException("processId must not be blank");
        return flowList(token, latest, capability, processId, row -> processId.equals(field(row, "processId")));
    }

    AgentQueryResult<Flow> flowDeployment(String token, String ident) {
        MdsObjectType.PROCESS.resolve(ident, recipeVersionControl);
        return flowList(token, false, MdsCapabilityCatalog.FLOW_DEPLOYMENT, ident.substring(0, ident.lastIndexOf('.')),
                row -> ident.equals(field(row, "ident")));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> equipment(String token, String ident) {
        var ref = MdsObjectType.EQUIPMENT.resolve(ident, recipeVersionControl);
        return fetchEquipmentReadModel(ref, token)
            .map(model -> singleDetail(MdsDetailProjections.projectEquipmentDetail(model), EQUIPMENT_SOURCE,
                    MdsCapabilityCatalog.EQUIPMENT_MASTER))
            .orElseGet(() -> emptyDetail(EQUIPMENT_SOURCE, MdsCapabilityCatalog.EQUIPMENT_MASTER));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> stepMaster(String token, String ident) {
        var steps = fetchStepMasters(token, List.of(ident));
        if (steps.isEmpty()) {
            return emptyDetail(STEP_SOURCE, MdsCapabilityCatalog.STEP_MASTER);
        }
        return singleDetail(MdsDetailProjections.projectStepDetail(steps.getFirst()), STEP_SOURCE,
                MdsCapabilityCatalog.STEP_MASTER);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> flowDetail(String token, String flowIdent) {
        return fetchFlowReadModel(token, flowIdent)
            .map(model -> singleDetail(
                    MdsDetailProjections.projectFlowDetail(model, MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT),
                    DETAIL_SOURCE, MdsCapabilityCatalog.FLOW_DETAIL))
            .orElseGet(() -> emptyDetail(DETAIL_SOURCE, MdsCapabilityCatalog.FLOW_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> flowStepOverview(String token, String flowIdent) {
        return executeComposite(flowStepOverviewPlan, Map.of("ident", flowIdent), token);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> cpoFlowDetail(String token, String flowIdent) {
        return fetchCpoFlowReadModel(token, flowIdent)
            .map(model -> singleDetail(
                    MdsDetailProjections.projectCpoFlowDetail(model,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT),
                    CPO_DETAIL_SOURCE, MdsCapabilityCatalog.CPO_FLOW_DETAIL))
            .orElseGet(() -> emptyDetail(CPO_DETAIL_SOURCE, MdsCapabilityCatalog.CPO_FLOW_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> cpoLrcpEdcOverview(String token, String ident) {
        return executeComposite(MdsObjectType.PROCESS, ident, token, ref -> MdsCpoConfiguredOverview.plan(this, ref));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> cpoOperationOverview(String token, String flowIdent) {
        return executeComposite(cpoOperationOverviewPlan, Map.of("ident", flowIdent), token);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> changeNoticeOverview(String token, String cnIdent) {
        var ref = MdsObjectType.CN.resolve(cnIdent, recipeVersionControl);
        return executeComposite(cnOverviewPlan(ref), Map.of("ident", ref.rawIdent()), token);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> cnImpactOverview(String token, String ident) {
        return executeComposite(MdsObjectType.CN, ident, token, ref -> MdsCnImpactOverview.plan(this, ref));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> objectRelated(String token, String objectTypeKey,
            String rawIdent) {
        var type = MdsObjectType.requireRelatedType(objectTypeKey);
        var ref = type.resolve(rawIdent, recipeVersionControl);
        var report = fetchRelatedReport(ref, token);
        String source = relatedEndpoint(ref.type());
        return singleDetail(
                MdsDetailProjections.projectRelatedReport(ref, report,
                        MdsDetailProjections.RELATED_SECTION_DISPLAY_LIMIT),
                source, MdsCapabilityCatalog.OBJECT_RELATED);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> routeDetail(String token, String ident) {
        var ref = MdsObjectType.ROUTE.resolve(ident, recipeVersionControl);
        return fetchRouteReadModel(ref, token)
            .map(model -> singleDetail(
                    MdsDetailProjections.projectRouteDetail(model, MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT),
                    ROUTE_SOURCE, MdsCapabilityCatalog.ROUTE_DETAIL))
            .orElseGet(() -> emptyDetail(ROUTE_SOURCE, MdsCapabilityCatalog.ROUTE_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> routeStepOverview(String token, String ident) {
        return executeComposite(MdsObjectType.ROUTE, ident, token, ref -> MdsRouteStepOverview.plan(this, ref));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> routeHistory(String token, String ident) {
        var ref = MdsObjectType.ROUTE.resolve(ident, recipeVersionControl);
        return MdsRouteHistory.read(this, token, ref);
    }

    JsonNode fetchRouteHistoryPage(String token, MdsObjectType.ResolvedObjectRef ref) {
        return query(ROUTE_HISTORY_SOURCE, token,
                Map.of("queryIdent", ref.queryIdent(), "pageNumber", 1, "pageSize", MdsRouteHistory.PAGE_SIZE),
                Map.of("MPERM_OP_ID", "Route_History"));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> recipeDetail(String token, String ident) {
        var ref = MdsObjectType.RECIPE.resolve(ident, recipeVersionControl);
        return objectDetail(ref, token, MdsCapabilityCatalog.RECIPE_DETAIL, body -> MdsDetailProjections
            .projectRecipeDetail(toRecipeReadModel(ref, body), MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT));
    }

    private AgentQueryResult<MdsDetailProjections.DetailOverview> objectDetail(MdsObjectType.ResolvedObjectRef ref,
            String token, String capability, Function<JsonNode, MdsDetailProjections.DetailOverview> projection) {
        String source = objectInfoEndpoint(ref.type());
        return getObjectInfo(ref, token).map(body -> singleDetail(projection.apply(body), source, capability))
            .orElseGet(() -> emptyDetail(source, capability));
    }

    private static RouteReadModel toRouteReadModel(JsonNode body) {
        var operations = detailItems(body, "operationList").stream()
            .map(row -> new RouteOperation(field(row, "opeNo"), optionalReference(row, "stepIdent"),
                    field(row, "opeDescription"), field(row, "defaultLrcpIdent"), field(row, "defaultEdcPlanIdent"),
                    field(row, "defaultEdcSpecIdent")))
            .toList();
        return new RouteReadModel(field(body, "ident"), field(body, "routeId"), field(body, "version"),
                field(body, "description"), field(body, "curSetupState"), operations);
    }

    private static RecipeReadModel toRecipeReadModel(MdsObjectType.ResolvedObjectRef ref, JsonNode body) {
        // 关闭版本管控时 MDS ident 会去掉命名空间与版本，须用 DTO 分量核对完整身份。
        String identity = String.join(".", field(body, "rcpNameSpace"), field(body, "rcpId"), field(body, "version"));
        if (!ref.queryIdent().equals(identity)) {
            throw new IllegalStateException("MDS returned a different Machine Recipe identity");
        }
        var equipment = detailItems(body, "eqpList").stream().map(row -> field(row, "eqpIdent")).toList();
        return new RecipeReadModel(identity, field(body, "rcpNameSpace"), field(body, "rcpId"), field(body, "version"),
                field(body, "description"), field(body, "curSetupState"), equipment);
    }

    private static List<JsonNode> detailItems(JsonNode body, String fieldName) {
        JsonNode items = body.path(fieldName);
        if (items.isMissingNode() || items.isNull()) {
            return List.of();
        }
        if (!items.isArray()) {
            throw new IllegalStateException("MDS returned an invalid " + fieldName);
        }
        var rows = StreamSupport.stream(items.spliterator(), false).toList();
        if (rows.stream().anyMatch(row -> !row.isObject())) {
            throw new IllegalStateException("MDS returned an invalid " + fieldName + " row");
        }
        return rows;
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> productMaster(String token, String ident) {
        var ref = MdsObjectType.PRODUCT.resolve(ident, recipeVersionControl);
        return fetchProductReadModel(ref, token)
            .map(model -> singleDetail(MdsDetailProjections.projectProductDetail(model), PRODUCT_SOURCE,
                    MdsCapabilityCatalog.PRODUCT_MASTER))
            .orElseGet(() -> emptyDetail(PRODUCT_SOURCE, MdsCapabilityCatalog.PRODUCT_MASTER));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> productProcessOverview(String token, String ident) {
        var ref = MdsObjectType.PRODUCT.resolve(ident, recipeVersionControl);
        return executeComposite(productProcessOverviewPlan(ref), Map.of("ident", ref.rawIdent()), token);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> lrcpDetail(String token, String ident) {
        var ref = MdsObjectType.LRCP.resolve(ident, recipeVersionControl);
        return fetchLogicalRecipeReadModel(ref, token)
            .map(model -> singleDetail(
                    MdsDetailProjections.projectLogicalRecipeDetail(model,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT),
                    LRCP_SOURCE, MdsCapabilityCatalog.LRCP_DETAIL))
            .orElseGet(() -> emptyDetail(LRCP_SOURCE, MdsCapabilityCatalog.LRCP_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> lrcpEquipmentOverview(String token, String ident) {
        var ref = MdsObjectType.LRCP.resolve(ident, recipeVersionControl);
        return executeComposite(lrcpEquipmentOverviewPlan(ref), Map.of("ident", ref.rawIdent()), token);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> lrcpEdcOverview(String token, String ident) {
        return executeComposite(MdsObjectType.LRCP, ident, token, ref -> MdsLrcpEdcOverview.plan(this, ref));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> equipmentRecipeOverview(String token, String ident) {
        var ref = MdsObjectType.EQUIPMENT.resolve(ident, recipeVersionControl);
        return executeComposite(equipmentRecipeOverviewPlan(ref), Map.of("ident", ref.rawIdent()), token);
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> edcPlanDetail(String token, String ident) {
        var ref = MdsObjectType.EDC_PLAN.resolve(ident, recipeVersionControl);
        return fetchEdcPlanReadModel(ref, token)
            .map(model -> singleDetail(
                    MdsDetailProjections.projectEdcPlanDetail(model,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT),
                    EDC_PLAN_SOURCE, MdsCapabilityCatalog.EDC_PLAN_DETAIL))
            .orElseGet(() -> emptyDetail(EDC_PLAN_SOURCE, MdsCapabilityCatalog.EDC_PLAN_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> edcSpecDetail(String token, String ident) {
        var ref = MdsObjectType.EDC_SPEC.resolve(ident, recipeVersionControl);
        return fetchEdcSpecReadModel(ref, token)
            .map(model -> singleDetail(
                    MdsDetailProjections.projectEdcSpecDetail(model,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT),
                    EDC_SPEC_SOURCE, MdsCapabilityCatalog.EDC_SPEC_DETAIL))
            .orElseGet(() -> emptyDetail(EDC_SPEC_SOURCE, MdsCapabilityCatalog.EDC_SPEC_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> edcFormulaDetail(String token, String ident) {
        var ref = MdsObjectType.FORMULA.resolve(ident, recipeVersionControl);
        return fetchFormulaReadModel(ref, token)
            .map(model -> singleDetail(MdsDetailProjections.projectFormulaDetail(model), FORMULA_SOURCE,
                    MdsCapabilityCatalog.EDC_FORMULA_DETAIL))
            .orElseGet(() -> emptyDetail(FORMULA_SOURCE, MdsCapabilityCatalog.EDC_FORMULA_DETAIL));
    }

    AgentQueryResult<MdsDetailProjections.DetailOverview> edcPlanFormulaOverview(String token, String ident) {
        var ref = MdsObjectType.EDC_PLAN.resolve(ident, recipeVersionControl);
        return executeComposite(edcPlanFormulaOverviewPlan(ref), Map.of("ident", ref.rawIdent()), token);
    }

    private AgentQueryResult<MdsDetailProjections.DetailOverview> executeComposite(MdsObjectType type, String ident,
            String token,
            Function<MdsObjectType.ResolvedObjectRef, BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview>> planFactory) {
        var ref = type.resolve(ident, recipeVersionControl);
        return executeComposite(planFactory.apply(ref), Map.of("ident", ref.rawIdent()), token);
    }

    private AgentQueryResult<MdsDetailProjections.DetailOverview> executeComposite(
            BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> plan,
            Map<String, String> arguments, String token) {
        Instant deadline = clock.instant().plus(compositeTimeout);
        var budget = new MdsDeadlineHttpRequestFactory.DeadlineBudget(deadline);
        return ScopedValue.where(MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET, budget)
            .call(() -> planExecutor.execute(plan, arguments, () -> token, deadline));
    }

    // --- Typed Domain Read Methods (complete, untruncated, zero UI labels) ---

    Optional<RouteReadModel> fetchRouteReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(MdsQueries::toRouteReadModel);
    }

    Optional<EquipmentReadModel> fetchEquipmentReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token)
            .map(body -> new EquipmentReadModel(field(body, "ident"), field(body, "fabIdent"), field(body, "eqpKind"),
                    field(body, "eqpCategory"), field(body, "curSetupState")));
    }

    Optional<FlowReadModel> fetchFlowReadModel(String token, String flowIdent) {
        String trimmed = flowIdent.strip();
        var body = query(DETAIL_SOURCE, token, Map.of("ident", trimmed));
        if (!body.isObject()) {
            throw new IllegalStateException("MDS returned an invalid flow detail result");
        }
        if (field(body, "ident").isBlank()) {
            return Optional.empty();
        }
        if (!trimmed.equals(field(body, "ident"))) {
            throw new IllegalStateException("MDS returned a different flow identifier");
        }
        var operationsNode = body.path("operationList");
        var operations = operationsNode.isArray() ? StreamSupport.stream(operationsNode.spliterator(), false)
            .map(row -> new FlowOperation(field(row, "opeNo"), stepIdent(row)))
            .toList() : List.<FlowOperation>of();
        return Optional.of(new FlowReadModel(field(body, "ident"), field(body, "processId"), field(body, "version"),
                field(body, "description"), field(body, "procType"), operations));
    }

    Optional<CpoFlowReadModel> fetchCpoFlowReadModel(String token, String flowIdent) {
        String trimmed = flowIdent.strip();
        var body = query(CPO_DETAIL_SOURCE, token, Map.of("ident", trimmed));
        if (!body.isObject()) {
            throw new IllegalStateException("MDS returned an invalid CPO flow detail result");
        }
        String returnedIdent = optionalReference(body, "ident");
        var operationRows = detailItems(body, "operationList");
        if (returnedIdent.isBlank()) {
            if (!operationRows.isEmpty())
                throw new IllegalStateException("MDS CPO operations have no parent identifier");
            return Optional.empty();
        }
        if (!trimmed.equals(returnedIdent)) {
            throw new IllegalStateException("MDS returned a different CPO flow identifier");
        }
        var operations = operationRows.stream()
            .map(row -> new CpoOperation(field(row, "opeNo"), field(row, "routeIdent"), stepIdent(row),
                    field(row, "stepType"), field(row, "capabilityIdent"), field(row, "opeDescriptionInProcess"),
                    optionalReference(row, "defaultLrcpIdentInProcess"),
                    optionalReference(row, "defaultEdcPlanIdentInProcess"),
                    optionalReference(row, "defaultEdcSpecIdentInProcess"),
                    stringList(row.path("opeCorrespondingListInProcess"))))
            .toList();
        return Optional.of(new CpoFlowReadModel(returnedIdent, field(body, "processId"), field(body, "version"),
                field(body, "description"), operations));
    }

    List<StepMaster> fetchStepMasters(String token, List<String> idents) {
        var requested = idents.stream().map(String::strip).filter(ident -> !ident.isBlank()).distinct().toList();
        if (requested.isEmpty()) {
            return List.of();
        }
        var body = query(STEP_SOURCE, token, Map.of("idents", requested, "productionDataFlag", false));
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid step result");
        }
        return StreamSupport.stream(body.spliterator(), false)
            .map(MdsQueries::toStepMaster)
            .filter(step -> requested.contains(step.ident()))
            .toList();
    }

    private static StepMaster toStepMaster(JsonNode row) {
        String ident = optionalReference(row, "ident");
        if (ident.isBlank())
            throw new IllegalStateException("MDS returned an invalid step row identifier");
        return new StepMaster(ident, field(row, "description"), field(row, "stepName"), field(row, "capabilityIdent"),
                field(row, "stepType"), field(row, "curSetupState"));
    }

    private static String optionalReference(JsonNode row, String name) {
        var value = row.path(name);
        if (value.isMissingNode() || value.isNull())
            return "";
        if (!value.isString())
            throw new IllegalStateException("MDS returned a non-string " + name);
        return value.asString();
    }

    Optional<ChangeNoticeReadModel> fetchChangeNoticeReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(body -> {
            String ident = field(body, "ident");
            if (ident.isBlank()) {
                ident = field(body, "changeNoticeId");
            }
            return new ChangeNoticeReadModel(ident, field(body, "description"), field(body, "curSetupState"),
                    field(body, "curWorkState"), field(body, "ownerIdent"));
        });
    }

    List<ChangeNoticeContentRow> fetchChangeNoticeContents(MdsObjectType.ResolvedObjectRef ref, String token) {
        String permOpId = requirePermOpId(ref.type().searchPermOpId());
        var body = query(CN_CONTENTS_SOURCE, token, Map.of("ident", ref.queryIdent(), "productionDataFlag", false),
                Map.of("MPERM_OP_ID", permOpId));
        if (body.isNull() || body.isMissingNode()) {
            return List.of();
        }
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid change notice contents result");
        }
        return StreamSupport.stream(body.spliterator(), false)
            .map(row -> new ChangeNoticeContentRow(field(row, "changeNoticeId"), field(row, "className"),
                    field(row, "objIdent"), field(row, "description"), field(row, "objState"),
                    field(row, "objActiveState")))
            .toList();
    }

    RelatedReportReadModel fetchRelatedReport(MdsObjectType.ResolvedObjectRef ref, String token) {
        var body = relatedObject(ref, token);
        var inUsedCurrent = flattenRelatedTree(body.path("inUsedRelatedReport"), "当前视图");
        var inUsedProd = flattenRelatedTree(body.path("inUsedProductionRelatedReport"), "生产视图");
        var usingCurrent = flattenRelatedTree(body.path("usingRelatedReport"), "当前视图");
        var usingProd = flattenRelatedTree(body.path("usingProductionRelatedReport"), "生产视图");
        var inUsedAll = new ArrayList<RelatedEntry>(inUsedCurrent.size() + inUsedProd.size());
        inUsedAll.addAll(inUsedCurrent);
        inUsedAll.addAll(inUsedProd);
        var usingAll = new ArrayList<RelatedEntry>(usingCurrent.size() + usingProd.size());
        usingAll.addAll(usingCurrent);
        usingAll.addAll(usingProd);
        return new RelatedReportReadModel(ref.queryIdent(), usingCurrent.size(), usingProd.size(), inUsedCurrent.size(),
                inUsedProd.size(), List.copyOf(inUsedAll), List.copyOf(usingAll));
    }

    Optional<ProductReadModel> fetchProductReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(body -> new ProductReadModel(field(body, "ident"),
                field(body, "productId"), field(body, "version"), field(body, "description"),
                field(body, "productType"), field(body, "productPhase"), field(body, "productGroupIdent"),
                field(body, "manufacturingLayerIdent"), field(body, "defaultProcessIdent"),
                field(body, "reticleSetIdent"), field(body, "carrierUsageTypeIdent"), field(body, "lotGenerateType"),
                field(body, "curSetupState"), field(body, "curWorkState"), field(body, "changedNoticeIdent")));
    }

    Optional<LogicalRecipeReadModel> fetchLogicalRecipeReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(body -> {
            var defaultSets = detailItems(body, "defaultSetList").stream()
                .map(row -> new LogicalRecipeDefaultSet(nullableInt(row, "seqNo"), field(row, "rcpIdent"),
                        field(row, "edcPlanIdent"), field(row, "edcSpecIdent"), field(row, "description")))
                .toList();
            var specialSets = detailItems(body, "specialSetList").stream()
                .map(row -> new LogicalRecipeSpecialSet(nullableInt(row, "seqNo"), field(row, "eqpIdent"),
                        field(row, "rcpIdent"), field(row, "edcSpecIdent")))
                .toList();
            return new LogicalRecipeReadModel(field(body, "ident"), field(body, "lrcpId"), field(body, "version"),
                    field(body, "description"), field(body, "resolutionType"), field(body, "chamberFlowMode"),
                    field(body, "processTime"), nullableBoolean(body, "multipleChamberSupport"),
                    field(body, "curSetupState"), field(body, "changedNoticeIdent"), defaultSets, specialSets);
        });
    }

    List<RecipeResolutionRow> fetchRecipeResolutions(String token, Map<String, String> criteria) {
        var body = query(RECIPE_RESOLUTION_SOURCE, token, criteria);
        if (body.isNull() || body.isMissingNode()) {
            return List.of();
        }
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid recipe resolution result");
        }
        return StreamSupport.stream(body.spliterator(), false)
            .map(row -> new RecipeResolutionRow(field(row, "lrcpIdent"), field(row, "eqpIdent"), field(row, "rcpIdent"),
                    field(row, "resolutionType"), nullableInt(row, "priority"), field(row, "chamberFlowMode"),
                    field(row, "peAreaIdent"), field(row, "state")))
            .toList();
    }

    Optional<EdcPlanReadModel> fetchEdcPlanReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(body -> {
            var items = detailItems(body, "dataItemList").stream()
                .map(row -> new EdcPlanItem(nullableInt(row, "seqNo"), field(row, "edcItemName"),
                        field(row, "itemType"), field(row, "measureType"), field(row, "dataType"), field(row, "unit"),
                        field(row, "formulaIdent"), field(row, "calcExpression"), field(row, "edcMode")))
                .toList();
            return new EdcPlanReadModel(field(body, "ident"), field(body, "edcPlanId"), field(body, "edcType"),
                    field(body, "collectionUseType"), field(body, "preEdcPlanIdent"), field(body, "fabIdent"),
                    field(body, "departmentIdent"), field(body, "curSetupState"), field(body, "changedNoticeIdent"),
                    items);
        });
    }

    Optional<EdcSpecReadModel> fetchEdcSpecReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(body -> {
            var items = detailItems(body, "specItemList").stream()
                .map(row -> new EdcSpecItem(nullableInt(row, "seqNo"), field(row, "edcItemName"), field(row, "chartId"),
                        nullableDouble(row, "targetValue"), nullableDouble(row, "specLowerLimit"),
                        nullableDouble(row, "specUpperLimit"), nullableDouble(row, "controlLowerLimit"),
                        nullableDouble(row, "controlUpperLimit"), nullableDouble(row, "screenLowerLimit"),
                        nullableDouble(row, "screenUpperLimit")))
                .toList();
            return new EdcSpecReadModel(field(body, "ident"), field(body, "edcSpecId"),
                    field(body, "collectionUseType"), field(body, "ocapFlowId"), field(body, "curSetupState"),
                    field(body, "changedNoticeIdent"), items);
        });
    }

    Optional<FormulaReadModel> fetchFormulaReadModel(MdsObjectType.ResolvedObjectRef ref, String token) {
        return getObjectInfo(ref, token).map(MdsQueries::toFormulaReadModel);
    }

    List<FormulaReadModel> fetchFormulasByIdents(String token, List<String> idents) {
        var requested = idents.stream().map(String::strip).filter(id -> !id.isBlank()).distinct().toList();
        if (requested.isEmpty()) {
            return List.of();
        }
        String permOpId = requirePermOpId(MdsObjectType.FORMULA.searchPermOpId());
        var body = query(FORMULA_SEARCH_SOURCE, token, Map.of("idents", requested, "productionDataFlag", false),
                Map.of("MPERM_OP_ID", permOpId));
        if (body.isNull() || body.isMissingNode()) {
            return List.of();
        }
        if (!body.isArray()) {
            throw new IllegalStateException("MDS returned an invalid formula batch result");
        }
        var allowed = Set.copyOf(requested);
        return StreamSupport.stream(body.spliterator(), false)
            .map(MdsQueries::toFormulaReadModel)
            .filter(formula -> allowed.contains(formula.ident()))
            .toList();
    }

    private static FormulaReadModel toFormulaReadModel(JsonNode row) {
        return new FormulaReadModel(field(row, "ident"), field(row, "formulaId"), field(row, "inputType"),
                field(row, "outputType"), field(row, "expression"), field(row, "description"),
                field(row, "curSetupState"));
    }

    // --- Fixed Business Plans (pass typed domain read models, project once at end) ---

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> flowStepOverviewPlan() {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("flow", Set.of(), context -> {
                    var model = fetchFlowReadModel(context.credential(), context.arguments().get("ident"));
                    return model
                        .<AgentQueryResult<?>>map(flow -> new AgentQueryResult<>(1, List.of(flow), DETAIL_SOURCE,
                                MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), DETAIL_SOURCE,
                                MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("steps", Set.of("flow"), context -> {
                    var flowResult = context.dependency("flow");
                    if (flowResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), STEP_SOURCE,
                                MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "internal");
                    }
                    var flow = onlyRow(flowResult, FlowReadModel.class);
                    var steps = fetchStepMasters(context.credential(),
                            distinctNonBlank(flow.operations(), FlowOperation::stepId));
                    return new AgentQueryResult<>(steps.size(), steps, STEP_SOURCE,
                            MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "internal");
                })), context -> {
                    var flowResult = context.dependency("flow");
                    if (flowResult.total() == 0) {
                        return emptyDetail(FLOW_STEP_SOURCE, context.planId());
                    }
                    var flow = onlyRow(flowResult, FlowReadModel.class);
                    var stepsByIdent = indexSteps(context.dependency("steps"));
                    var overview = MdsDetailProjections.projectFlowStepOverview(flow, stepsByIdent,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, FLOW_STEP_SOURCE, context.planId());
                });
    }

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> cpoOperationOverviewPlan() {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("cpo", Set.of(), context -> {
                    var model = fetchCpoFlowReadModel(context.credential(), context.arguments().get("ident"));
                    return model
                        .<AgentQueryResult<?>>map(cpo -> new AgentQueryResult<>(1, List.of(cpo), CPO_DETAIL_SOURCE,
                                MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), CPO_DETAIL_SOURCE,
                                MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("steps", Set.of("cpo"), context -> {
                    var cpoResult = context.dependency("cpo");
                    if (cpoResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), STEP_SOURCE,
                                MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, "internal");
                    }
                    var cpo = onlyRow(cpoResult, CpoFlowReadModel.class);
                    var steps = fetchStepMasters(context.credential(),
                            distinctNonBlank(cpo.operations(), CpoOperation::stepIdent));
                    return new AgentQueryResult<>(steps.size(), steps, STEP_SOURCE,
                            MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, "internal");
                })), context -> {
                    var cpoResult = context.dependency("cpo");
                    if (cpoResult.total() == 0) {
                        return emptyDetail(CPO_STEP_SOURCE, context.planId());
                    }
                    var cpo = onlyRow(cpoResult, CpoFlowReadModel.class);
                    var stepsByIdent = indexSteps(context.dependency("steps"));
                    var overview = MdsDetailProjections.projectCpoOperationOverview(cpo, stepsByIdent,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, CPO_STEP_SOURCE, context.planId());
                });
    }

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> cnOverviewPlan(
            MdsObjectType.ResolvedObjectRef ref) {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.CN_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("cn", Set.of(), context -> {
                    var model = fetchChangeNoticeReadModel(ref, context.credential());
                    return model
                        .<AgentQueryResult<?>>map(cn -> new AgentQueryResult<>(1, List.of(cn), CN_INFO_SOURCE,
                                MdsCapabilityCatalog.CN_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), CN_INFO_SOURCE,
                                MdsCapabilityCatalog.CN_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("contents", Set.of("cn"), context -> {
                    if (context.dependency("cn").total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), CN_CONTENTS_SOURCE,
                                MdsCapabilityCatalog.CN_OVERVIEW, "internal");
                    }
                    var rows = fetchChangeNoticeContents(ref, context.credential());
                    return new AgentQueryResult<>(rows.size(), rows, CN_CONTENTS_SOURCE,
                            MdsCapabilityCatalog.CN_OVERVIEW, "internal");
                })), context -> {
                    var cnResult = context.dependency("cn");
                    if (cnResult.total() == 0) {
                        return emptyDetail(CN_OVERVIEW_SOURCE, context.planId());
                    }
                    var cn = onlyRow(cnResult, ChangeNoticeReadModel.class);
                    var contents = context.dependency("contents")
                        .rows()
                        .stream()
                        .map(ChangeNoticeContentRow.class::cast)
                        .toList();
                    var overview = MdsDetailProjections.projectChangeNoticeOverview(cn, contents,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, CN_OVERVIEW_SOURCE, context.planId());
                });
    }

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> productProcessOverviewPlan(
            MdsObjectType.ResolvedObjectRef ref) {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("product", Set.of(), context -> {
                    var model = fetchProductReadModel(ref, context.credential());
                    return model
                        .<AgentQueryResult<?>>map(product -> new AgentQueryResult<>(1, List.of(product), PRODUCT_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), PRODUCT_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("flow", Set.of("product"), context -> {
                    var productResult = context.dependency("product");
                    if (productResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), DETAIL_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal");
                    }
                    var product = onlyRow(productResult, ProductReadModel.class);
                    if (product.defaultProcessIdent().isBlank()) {
                        return new AgentQueryResult<>(0, List.of(), DETAIL_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal");
                    }
                    var flow = fetchFlowReadModel(context.credential(), product.defaultProcessIdent());
                    return flow
                        .<AgentQueryResult<?>>map(model -> new AgentQueryResult<>(1, List.of(model), DETAIL_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), DETAIL_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("steps", Set.of("flow"), context -> {
                    var flowResult = context.dependency("flow");
                    if (flowResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), STEP_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal");
                    }
                    var flow = onlyRow(flowResult, FlowReadModel.class);
                    var idents = distinctNonBlank(flow.operations(), FlowOperation::stepId);
                    if (idents.isEmpty()) {
                        return new AgentQueryResult<>(0, List.of(), STEP_SOURCE,
                                MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal");
                    }
                    var steps = fetchStepMasters(context.credential(), idents);
                    return new AgentQueryResult<>(steps.size(), steps, STEP_SOURCE,
                            MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "internal");
                })), context -> {
                    var productResult = context.dependency("product");
                    if (productResult.total() == 0) {
                        return emptyDetail(PRODUCT_PROCESS_SOURCE, context.planId());
                    }
                    var product = onlyRow(productResult, ProductReadModel.class);
                    var flowResult = context.dependency("flow");
                    var flow = flowResult.total() == 0 ? null : onlyRow(flowResult, FlowReadModel.class);
                    var stepsByIdent = indexSteps(context.dependency("steps"));
                    var overview = MdsDetailProjections.projectProductProcessOverview(product, flow, stepsByIdent,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, PRODUCT_PROCESS_SOURCE, context.planId());
                });
    }

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> lrcpEquipmentOverviewPlan(
            MdsObjectType.ResolvedObjectRef ref) {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("lrcp", Set.of(), context -> {
                    var model = fetchLogicalRecipeReadModel(ref, context.credential());
                    return model
                        .<AgentQueryResult<?>>map(lrcp -> new AgentQueryResult<>(1, List.of(lrcp), LRCP_SOURCE,
                                MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), LRCP_SOURCE,
                                MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("resolution", Set.of("lrcp"), context -> {
                    var lrcpResult = context.dependency("lrcp");
                    if (lrcpResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), RECIPE_RESOLUTION_SOURCE,
                                MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW, "internal");
                    }
                    var lrcp = onlyRow(lrcpResult, LogicalRecipeReadModel.class);
                    var rows = fetchRecipeResolutions(context.credential(), Map.of("lrcpIdent", lrcp.ident()));
                    return new AgentQueryResult<>(rows.size(), rows, RECIPE_RESOLUTION_SOURCE,
                            MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW, "internal");
                })), context -> {
                    var lrcpResult = context.dependency("lrcp");
                    if (lrcpResult.total() == 0) {
                        return emptyDetail(LRCP_EQUIPMENT_SOURCE, context.planId());
                    }
                    var lrcp = onlyRow(lrcpResult, LogicalRecipeReadModel.class);
                    var rows = context.dependency("resolution")
                        .rows()
                        .stream()
                        .map(RecipeResolutionRow.class::cast)
                        .toList();
                    var overview = MdsDetailProjections.projectLrcpEquipmentOverview(lrcp, rows,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, LRCP_EQUIPMENT_SOURCE, context.planId());
                });
    }

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> equipmentRecipeOverviewPlan(
            MdsObjectType.ResolvedObjectRef ref) {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("equipment", Set.of(), context -> {
                    var model = fetchEquipmentReadModel(ref, context.credential());
                    return model
                        .<AgentQueryResult<?>>map(eqp -> new AgentQueryResult<>(1, List.of(eqp), EQUIPMENT_SOURCE,
                                MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), EQUIPMENT_SOURCE,
                                MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("resolution", Set.of("equipment"), context -> {
                    var eqpResult = context.dependency("equipment");
                    if (eqpResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), RECIPE_RESOLUTION_SOURCE,
                                MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW, "internal");
                    }
                    var eqp = onlyRow(eqpResult, EquipmentReadModel.class);
                    var rows = fetchRecipeResolutions(context.credential(), Map.of("eqpIdent", eqp.ident()));
                    return new AgentQueryResult<>(rows.size(), rows, RECIPE_RESOLUTION_SOURCE,
                            MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW, "internal");
                })), context -> {
                    var eqpResult = context.dependency("equipment");
                    if (eqpResult.total() == 0) {
                        return emptyDetail(EQUIPMENT_RECIPE_SOURCE, context.planId());
                    }
                    var eqp = onlyRow(eqpResult, EquipmentReadModel.class);
                    var rows = context.dependency("resolution")
                        .rows()
                        .stream()
                        .map(RecipeResolutionRow.class::cast)
                        .toList();
                    var overview = MdsDetailProjections.projectEquipmentRecipeOverview(eqp, rows,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, EQUIPMENT_RECIPE_SOURCE, context.planId());
                });
    }

    private BusinessQueryPlanExecutor.Plan<String, MdsDetailProjections.DetailOverview> edcPlanFormulaOverviewPlan(
            MdsObjectType.ResolvedObjectRef ref) {
        return new BusinessQueryPlanExecutor.Plan<>(MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW,
                List.of(new BusinessQueryPlanExecutor.Step<>("plan", Set.of(), context -> {
                    var model = fetchEdcPlanReadModel(ref, context.credential());
                    return model
                        .<AgentQueryResult<?>>map(plan -> new AgentQueryResult<>(1, List.of(plan), EDC_PLAN_SOURCE,
                                MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, "internal"))
                        .orElseGet(() -> new AgentQueryResult<>(0, List.of(), EDC_PLAN_SOURCE,
                                MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, "internal"));
                }), new BusinessQueryPlanExecutor.Step<>("formulas", Set.of("plan"), context -> {
                    var planResult = context.dependency("plan");
                    if (planResult.total() == 0) {
                        return new AgentQueryResult<>(0, List.of(), FORMULA_SEARCH_SOURCE,
                                MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, "internal");
                    }
                    var plan = onlyRow(planResult, EdcPlanReadModel.class);
                    var allReferenced = distinctNonBlank(plan.dataItems(), EdcPlanItem::formulaIdent);
                    if (allReferenced.isEmpty()) {
                        return new AgentQueryResult<>(0, List.of(), FORMULA_SEARCH_SOURCE,
                                MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, "internal");
                    }
                    var queried = allReferenced.stream().limit(MAX_FORMULA_IDENTS).toList();
                    var formulas = fetchFormulasByIdents(context.credential(), queried);
                    return new AgentQueryResult<>(formulas.size(), formulas, FORMULA_SEARCH_SOURCE,
                            MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, "internal");
                })), context -> {
                    var planResult = context.dependency("plan");
                    if (planResult.total() == 0) {
                        return emptyDetail(EDC_PLAN_FORMULA_SOURCE, context.planId());
                    }
                    var plan = onlyRow(planResult, EdcPlanReadModel.class);
                    var allReferenced = distinctNonBlank(plan.dataItems(), EdcPlanItem::formulaIdent);
                    var queried = allReferenced.stream().limit(MAX_FORMULA_IDENTS).toList();
                    var formulasByIdent = context.dependency("formulas")
                        .rows()
                        .stream()
                        .map(FormulaReadModel.class::cast)
                        .collect(Collectors.toUnmodifiableMap(FormulaReadModel::ident, f -> f, (a, b) -> a));
                    var association = MdsDetailProjections.associateEdcPlanFormulas(plan, allReferenced, queried,
                            formulasByIdent);
                    var overview = MdsDetailProjections.projectEdcPlanFormulaOverview(plan, association,
                            MdsDetailProjections.DEFAULT_SECTION_DISPLAY_LIMIT);
                    return singleDetail(overview, EDC_PLAN_FORMULA_SOURCE, context.planId());
                });
    }

    // --- Operation-Bound Generic Object Adapters (A03 + C05) ---

    Optional<JsonNode> getObjectInfo(MdsObjectType.ResolvedObjectRef ref, String token) {
        String permOpId = requirePermOpId(ref.type().searchPermOpId());
        String path = objectInfoEndpoint(ref.type());
        var response = executeRaw(path, token, Map.of("ident", ref.queryIdent(), "productionDataFlag", false),
                Map.of("MPERM_OP_ID", permOpId));
        int code = response.path("code").asInt(-1);
        if (code == 401 || code == 403) {
            throw new QueryDenied();
        }
        if (code == 400 && isExactNotFoundMessage(ref, response)) {
            return Optional.empty();
        }
        if (code != 0) {
            throw new IllegalStateException("MDS query returned an error");
        }
        var body = response.path("body");
        if (!body.isObject()) {
            throw new IllegalStateException("MDS returned an invalid " + ref.type().mdsClassName() + " payload");
        }
        String returnedIdent = extractObjectIdent(ref.type(), body);
        if (returnedIdent.isBlank()) {
            throw new IllegalStateException(
                    "MDS returned a " + ref.type().mdsClassName() + " payload without identifier");
        }
        if (!ref.objectInfoResponseIdent().equals(returnedIdent)) {
            throw new IllegalStateException("MDS returned a different " + ref.type().mdsClassName() + " identifier");
        }
        return Optional.of(body);
    }

    JsonNode relatedObject(MdsObjectType.ResolvedObjectRef ref, String token) {
        String permOpId = requirePermOpId(ref.type().reportPermOpId());
        String path = relatedEndpoint(ref.type());
        var body = query(path, token, Map.of("ident", ref.queryIdent()), Map.of("MPERM_OP_ID", permOpId));
        if (!body.isObject()) {
            throw new IllegalStateException("MDS returned an invalid related report result");
        }
        String returnedIdent = field(body, "ident");
        if (!ref.queryIdent().equals(returnedIdent)) {
            throw new IllegalStateException("MDS returned a different related report identifier");
        }
        return body;
    }

    static String objectInfoEndpoint(MdsObjectType type) {
        return "/api/" + type.classId() + "/SvcGetObjectInfo";
    }

    static String relatedEndpoint(MdsObjectType type) {
        return "/api/" + type.classId() + "/SvcRelatedObject";
    }

    private static boolean isExactNotFoundMessage(MdsObjectType.ResolvedObjectRef ref, JsonNode response) {
        String expected = ref.type().mdsClassName() + " [" + ref.queryIdent() + "] does not exist";
        String message = response.path("message").asText("").strip();
        return expected.equals(message);
    }

    private static String extractObjectIdent(MdsObjectType type, JsonNode body) {
        String ident = field(body, "ident");
        if (!ident.isBlank()) {
            return ident;
        }
        if (type == MdsObjectType.CN) {
            return field(body, "changeNoticeId");
        }
        return "";
    }

    private static List<RelatedEntry> flattenRelatedTree(JsonNode root, String scope) {
        if (root == null || root.isNull() || root.isMissingNode()) {
            return List.of();
        }
        var groups = root.path("relatedReportChildrenList");
        if (!groups.isArray()) {
            return List.of();
        }
        var entries = new ArrayList<RelatedEntry>();
        for (var group : groups) {
            appendRelatedGroup(entries, group, scope);
        }
        return List.copyOf(entries);
    }

    private static void appendRelatedGroup(List<RelatedEntry> entries, JsonNode group, String scope) {
        String groupClassId = field(group, "classId");
        var leaves = group.path("relatedReportChildrenList");
        if (leaves.isArray() && !leaves.isEmpty()) {
            for (var leaf : leaves) {
                String leafClass = field(leaf, "classId");
                String targetClass = leafClass.isBlank() ? groupClassId : leafClass;
                entries.add(toRelatedEntry(leaf, scope, targetClass));
            }
            return;
        }
        if (!field(group, "label").isBlank()) {
            entries.add(toRelatedEntry(group, scope, groupClassId));
        }
    }

    private static RelatedEntry toRelatedEntry(JsonNode node, String scope, String classId) {
        return new RelatedEntry(scope, classId, field(node, "label"), field(node, "curSetupState"),
                nullableBoolean(node, "active"), nullableBoolean(node, "reserve"), nullableBoolean(node, "obsolete"));
    }

    // --- Shared HTTP & Helper Utilities ---

    private AgentQueryResult<Flow> flowList(String token, boolean latest, String capability, String processId,
            Predicate<JsonNode> filter) {
        var body = query(SOURCE, token, Map.of("processId", processId, "lastVersionFlag", latest));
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

    protected JsonNode query(String path, String token, Map<String, ?> criteria) {
        return query(path, token, criteria, Map.of());
    }

    protected JsonNode query(String path, String token, Map<String, ?> criteria, Map<String, String> businessHeaders) {
        var response = executeRaw(path, token, criteria, businessHeaders);
        var code = response.path("code").asInt(-1);
        if (code == 401 || code == 403) {
            throw new QueryDenied();
        }
        if (code != 0) {
            throw new IllegalStateException("MDS query returned an error");
        }
        return response.path("body");
    }

    private JsonNode executeRaw(String path, String token, Map<String, ?> criteria,
            Map<String, String> businessHeaders) {
        checkDeadlineBeforeRequest(path);
        try {
            var response = client.post().uri(path).contentType(MediaType.APPLICATION_JSON).headers(headers -> {
                headers.setBearerAuth(token);
                businessHeaders.forEach(headers::set);
            }).body(criteria).retrieve().body(JsonNode.class);
            if (response == null) {
                throw new IllegalStateException("MDS returned an empty response");
            }
            return response;
        }
        catch (RestClientResponseException error) {
            if (isAccessDeniedStatus(error)) {
                throw new QueryDenied();
            }
            throw error;
        }
        catch (ResourceAccessException error) {
            rethrowIfDeadlineTimeout(path, error);
            throw error;
        }
    }

    private void checkDeadlineBeforeRequest(String path) {
        if (MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET.isBound()) {
            Instant deadline = MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET.get().deadline();
            if (!clock.instant().isBefore(deadline)) {
                throw new BusinessQueryPlanExecutor.PlanDeadlineExceededException("mds-http", path, deadline);
            }
        }
    }

    private void rethrowIfDeadlineTimeout(String path, ResourceAccessException error) {
        if (!MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET.isBound() || !isTimeout(error)) {
            return;
        }
        var budget = MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET.get();
        boolean deadlineExpired = !clock.instant().isBefore(budget.deadline());
        boolean deadlineClampedRequestTimeout = budget.wasLastRequestClampedByDeadline() && !isConnectTimeout(error);
        if (deadlineExpired || deadlineClampedRequestTimeout) {
            throw new BusinessQueryPlanExecutor.PlanDeadlineExceededException("mds-http", path, budget.deadline());
        }
    }

    private static boolean isAccessDeniedStatus(RestClientResponseException error) {
        int status = error.getStatusCode().value();
        return status == 401 || status == 403;
    }

    private static boolean isTimeout(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof HttpTimeoutException || current instanceof java.net.SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static boolean isConnectTimeout(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof HttpConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }

    static String requirePermOpId(String permOpId) {
        if (permOpId == null || permOpId.isBlank()) {
            throw new IllegalArgumentException("MPERM_OP_ID must not be blank");
        }
        return permOpId;
    }

    static AgentQueryResult<MdsDetailProjections.DetailOverview> singleDetail(
            MdsDetailProjections.DetailOverview overview, String source, String capability) {
        return new AgentQueryResult<>(1, List.of(overview), source, capability, "detail");
    }

    static AgentQueryResult<MdsDetailProjections.DetailOverview> emptyDetail(String source, String capability) {
        return new AgentQueryResult<>(0, List.of(), source, capability, "detail");
    }

    static Map<String, StepMaster> indexSteps(AgentQueryResult<?> stepResult) {
        return stepResult.rows()
            .stream()
            .map(StepMaster.class::cast)
            .collect(Collectors.toUnmodifiableMap(StepMaster::ident, step -> step, (first, second) -> first));
    }

    static <T> List<String> distinctNonBlank(List<T> items, Function<T, String> extractor) {
        return items.stream().map(extractor).filter(value -> value != null && !value.isBlank()).distinct().toList();
    }

    static <T> T onlyRow(AgentQueryResult<?> result, Class<T> type) {
        return result.rows()
            .stream()
            .filter(type::isInstance)
            .map(type::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("MDS returned an invalid intermediate query result"));
    }

    static String field(JsonNode row, String name) {
        return row.path(name).asText("");
    }

    static Boolean nullableBoolean(JsonNode row, String name) {
        JsonNode node = row.path(name);
        return node.isBoolean() ? node.asBoolean() : null;
    }

    static Integer nullableInt(JsonNode row, String name) {
        JsonNode node = row.path(name);
        return node.isNumber() ? node.asInt() : null;
    }

    static Double nullableDouble(JsonNode row, String name) {
        JsonNode node = row.path(name);
        return node.isNumber() ? node.asDouble() : null;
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

    private static List<String> stringList(JsonNode node) {
        return node.isArray() ? StreamSupport.stream(node.spliterator(), false).map(JsonNode::asText).toList()
                : List.of();
    }

    // --- Table Row & Typed Domain Read Models ---

    record Flow(String ident, String type, String state) {

    }

    record EquipmentReadModel(String ident, String fabIdent, String eqpKind, String eqpCategory, String curSetupState) {

    }

    record FlowOperation(String operationNo, String stepId) {

    }

    record FlowReadModel(String ident, String processId, String version, String description, String procType,
            List<FlowOperation> operations) {

    }

    record CpoOperation(String operationNo, String routeIdent, String stepIdent, String stepType, String capability,
            String description, String logicalRecipe, String edcPlan, String edcSpec,
            List<String> correspondingOperations) {

    }

    record CpoFlowReadModel(String ident, String processId, String version, String description,
            List<CpoOperation> operations) {

    }

    record StepMaster(String ident, String description, String stepName, String capability, String type, String state) {

    }

    record ChangeNoticeReadModel(String ident, String description, String curSetupState, String curWorkState,
            String ownerIdent) {

    }

    record ChangeNoticeContentRow(String changeNoticeId, String className, String objIdent, String description,
            String objState, String objActiveState) {

    }

    record RelatedEntry(String scope, String targetClass, String targetIdent, String curSetupState, Boolean active,
            Boolean reserve, Boolean obsolete) {

    }

    record RelatedReportReadModel(String ident, int usingCount, int usingProdCount, int inUsedCount,
            int inUsedProdCount, List<RelatedEntry> inUsedEntries, List<RelatedEntry> usingEntries) {

    }

    record RouteOperation(String operationNo, String stepIdent, String description, String logicalRecipe,
            String edcPlan, String edcSpec) {

    }

    record RouteReadModel(String ident, String routeId, String version, String description, String curSetupState,
            List<RouteOperation> operations) {

    }

    record RecipeReadModel(String ident, String namespace, String recipeId, String version, String description,
            String curSetupState, List<String> equipment) {

    }

    record ProductReadModel(String ident, String productId, String version, String description, String productType,
            String productPhase, String productGroupIdent, String manufacturingLayerIdent, String defaultProcessIdent,
            String reticleSetIdent, String carrierUsageTypeIdent, String lotGenerateType, String curSetupState,
            String curWorkState, String changedNoticeIdent) {

    }

    record LogicalRecipeDefaultSet(Integer seqNo, String rcpIdent, String edcPlanIdent, String edcSpecIdent,
            String description) {

    }

    record LogicalRecipeSpecialSet(Integer seqNo, String eqpIdent, String rcpIdent, String edcSpecIdent) {

    }

    record LogicalRecipeReadModel(String ident, String lrcpId, String version, String description,
            String resolutionType, String chamberFlowMode, String processTime, Boolean multipleChamberSupport,
            String curSetupState, String changedNoticeIdent, List<LogicalRecipeDefaultSet> defaultSets,
            List<LogicalRecipeSpecialSet> specialSets) {

    }

    record RecipeResolutionRow(String lrcpIdent, String eqpIdent, String rcpIdent, String resolutionType,
            Integer priority, String chamberFlowMode, String peAreaIdent, String state) {

    }

    record EdcPlanItem(Integer seqNo, String edcItemName, String itemType, String measureType, String dataType,
            String unit, String formulaIdent, String calcExpression, String edcMode) {

    }

    record EdcPlanReadModel(String ident, String edcPlanId, String edcType, String collectionUseType,
            String preEdcPlanIdent, String fabIdent, String departmentIdent, String curSetupState,
            String changedNoticeIdent, List<EdcPlanItem> dataItems) {

    }

    record EdcSpecItem(Integer seqNo, String edcItemName, String chartId, Double targetValue, Double specLowerLimit,
            Double specUpperLimit, Double controlLowerLimit, Double controlUpperLimit, Double screenLowerLimit,
            Double screenUpperLimit) {

    }

    record EdcSpecReadModel(String ident, String edcSpecId, String collectionUseType, String ocapFlowId,
            String curSetupState, String changedNoticeIdent, List<EdcSpecItem> specItems) {

    }

    record FormulaReadModel(String ident, String formulaId, String inputType, String outputType, String expression,
            String description, String curSetupState) {

    }

    static final class QueryDenied extends RuntimeException {

    }

}
