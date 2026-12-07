package quick.start.boot.agentplatform.sample.booking;

import java.time.Clock;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.state.operation.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;

/** 保留订票领域校验；确认、版本门控、下游调用键及回执恢复由框架执行器处理。 */
public final class BookingService {

    private final TaskStateStore<BookingTask> store;

    private final AirlineGateway airline;

    private final Clock clock;

    private final TaskStateTransitions<BookingTask> transitions;

    private final TaskStatePatchExecutor<BookingTask, Patch> amendments;

    private final TaskStatePatchCoordinator<BookingTask, Patch> reviewedAmendments;

    private final TaskOperationExecutor<BookingTask, Offer> operations;

    private final TaskStatePatchProposalValidator<ConstraintPatch> proposalValidator;

    public BookingService(TaskStateStore<BookingTask> store, AirlineGateway airline, Clock clock) {
        this(store, airline, clock, Map.of());
    }

    public BookingService(TaskStateStore<BookingTask> store, AirlineGateway airline, Clock clock,
            Map<String, Function<TaskStatePatchProposalValidator.FieldInput, Optional<String>>> normalizers) {
        this.store = Objects.requireNonNull(store, "store");
        this.airline = Objects.requireNonNull(airline, "airline");
        this.clock = Objects.requireNonNull(clock, "clock");
        proposalValidator = new TaskStatePatchProposalValidator<>(constraintProposalFields(normalizers),
                values -> new ConstraintPatch(parseDate(values.get("date")), values.get("origin"),
                        values.get("destination"), parseNormalizedBudget(values.get("maxTotalCny"))),
                List.of("尚未确认要修改的具体订票约束；请说明日期、出发地、目的地或总预算及其新值。"));
        transitions = new TaskStateTransitions<>(store);
        amendments = new TaskStatePatchExecutor<>(store, this::applyAmendment);
        reviewedAmendments = new TaskStatePatchCoordinator<>(store, this::reviewAmendment);
        var adapter = TaskOperationAdapter.of(BookingTask::operation,
                (task, operation) -> new BookingTask(task.constraints(), operation),
                (task, offer) -> validateOffer(task.constraints(), offer));
        OperationGateway<Offer> gateway = OperationGateway.of(command -> {
            var receipt = airline.purchase(new AirlineGateway.Purchase(command.operationKey(), command.proposal()));
            return toOperationReceipt(receipt);
        }, key -> toOperationReceipt(airline.lookup(key)));
        operations = new TaskOperationExecutor<>(new TaskOperationExecutor.Dependencies<>(store, adapter, gateway,
                clock, java.time.Duration.ofMinutes(5)));
    }

    public TaskSnapshot<BookingTask> create(TaskKey key, Constraints constraints) {
        return store.create(key, BookingTask.draft(constraints));
    }

    public TaskSnapshot<BookingTask> amend(TaskKey key, Patch patch) {
        return amendments.apply(key, new TaskStatePatch<>(patch.expectedVersion(), patch));
    }

    public TaskStatePatchResult<BookingTask> amend(TaskKey key, TaskSnapshot<BookingTask> observed, Patch patch) {
        return reviewedAmendments.apply(key, observed, new TaskStatePatch<>(patch.expectedVersion(), patch));
    }

    public TaskStatePatchReviewer<BookingTask, ConstraintPatch> amendmentReviewer() {
        return (observed, current, changes) -> {
            if (changes.date() == null && changes.origin() == null && changes.destination() == null
                    && changes.maxTotalCny() == null)
                return new TaskStatePatchResolution.ClarificationRequired<>(
                        List.of("尚未提交任何具体变更，当前订票方案未修改。请说明要调整的日期、出发地、目的地或总预算。"));
            return reviewAmendment(observed, current, new Patch(observed.version(), changes.date(), changes.origin(),
                    changes.destination(), changes.maxTotalCny()));
        };
    }

    /** 校验模型提议并转换为领域补丁；不读取或修改任务状态。 */
    public ProposalValidation validateProposal(TaskStatePatchProposal proposal, String userMessage) {
        var result = proposalValidator.validate(proposal, userMessage);
        if (result.rejectionReason() != null)
            return ProposalValidation.rejected(proposalRejectionMessage(result));
        if (!result.clarificationQuestions().isEmpty())
            return ProposalValidation.clarify(result.clarificationQuestions());
        return ProposalValidation.valid(result.patch());
    }

    private static String proposalRejectionMessage(TaskStatePatchProposalValidator.Validation<?> result) {
        if (result.rejectionCode() == TaskStatePatchProposalValidator.RejectionCode.EVIDENCE_NOT_FOUND)
            return "提议中的原文依据不在本轮用户消息中，未应用任何修改。";
        return result.rejectionReason();
    }

    public TaskStatePatchProposalValidator<ConstraintPatch> amendmentProposalValidator() {
        return proposalValidator;
    }

    public record ProposalValidation(ConstraintPatch patch, List<String> clarificationQuestions,
            String rejectionReason) {
        public ProposalValidation {
            clarificationQuestions = List
                .copyOf(Objects.requireNonNull(clarificationQuestions, "clarificationQuestions"));
            boolean hasPatch = patch != null;
            boolean hasClarification = !clarificationQuestions.isEmpty();
            boolean hasRejection = rejectionReason != null && !rejectionReason.isBlank();
            if ((hasPatch ? 1 : 0) + (hasClarification ? 1 : 0) + (hasRejection ? 1 : 0) != 1)
                throw new IllegalArgumentException("proposal validation must contain exactly one result");
            if (clarificationQuestions.stream().anyMatch(String::isBlank))
                throw new IllegalArgumentException("clarification questions must not be blank");
        }

        static ProposalValidation valid(ConstraintPatch patch) {
            return new ProposalValidation(Objects.requireNonNull(patch, "patch"), List.of(), null);
        }

        static ProposalValidation clarify(List<String> questions) {
            return new ProposalValidation(null, questions, null);
        }

        static ProposalValidation rejected(String reason) {
            return new ProposalValidation(null, List.of(), Objects.requireNonNull(reason, "reason"));
        }
    }

    private static String proposalQuestion(String label, TaskStatePatchProposal.Status status) {
        var detail = status == TaskStatePatchProposal.Status.AMBIGUOUS ? "存在多个可能值" : "没有提供具体值";
        return "你提到要调整" + label + "，但" + detail + "；当前" + label + "未变更。请提供明确的新" + label + "。";
    }

    private Map<String, TaskStatePatchProposalValidator.FieldDefinition> constraintProposalFields(
            Map<String, Function<TaskStatePatchProposalValidator.FieldInput, Optional<String>>> normalizers) {
        var configuredNormalizers = Map.copyOf(Objects.requireNonNull(normalizers, "normalizers"));
        var fields = new LinkedHashMap<String, TaskStatePatchProposalValidator.FieldDefinition>();
        fields.put("date",
                new TaskStatePatchProposalValidator.FieldDefinition(
                        "出发日期。value 必须从 evidence 中逐字摘录日期表达；默认只接受 ISO-8601，业务可通过统一字段归一化配置扩展。",
                        status -> status == TaskStatePatchProposal.Status.MISSING ? proposalQuestion("出发日期", status)
                                : "无法从原话解析出发日期；当前出发日期未变更。请提供明确日期（格式：YYYY-MM-DD）。",
                        this::normalizeDate));
        fields.put("origin", new TaskStatePatchProposalValidator.FieldDefinition("出发地机场代码。",
                status -> proposalQuestion("出发地", status), input -> Optional.of(input.value())));
        fields.put("destination", new TaskStatePatchProposalValidator.FieldDefinition("目的地机场代码。",
                status -> proposalQuestion("目的地", status), input -> Optional.of(input.value())));
        fields.put("maxTotalCny",
                new TaskStatePatchProposalValidator.FieldDefinition("人民币总预算。value 可包含货币符号或千位分隔符，业务会将其归一化为两位小数。",
                        status -> proposalQuestion("总预算", status), this::normalizeBudget));
        configuredNormalizers.forEach((name, normalizer) -> {
            var definition = fields.get(name);
            if (definition == null)
                throw new IllegalArgumentException("normalizer field is not registered: " + name);
            fields.put(name, new TaskStatePatchProposalValidator.FieldDefinition(definition.description(),
                    definition.question(), normalizer));
        });
        return Collections.unmodifiableMap(fields);
    }

    private Optional<String> normalizeDate(TaskStatePatchProposalValidator.FieldInput input) {
        if (!input.evidence().contains(input.value()))
            return Optional.empty();
        try {
            return Optional.of(LocalDate.parse(input.value().trim()).toString());
        }
        catch (java.time.format.DateTimeParseException invalidDate) {
            return Optional.empty();
        }
    }

    private Optional<String> normalizeBudget(TaskStatePatchProposalValidator.FieldInput input) {
        return Optional.of(parseBudget(input.value()).toPlainString());
    }

    private static LocalDate parseDate(String value) {
        return value == null ? null : LocalDate.parse(value);
    }

    private static BigDecimal parseBudget(String value) {
        if (value == null)
            return null;
        var amount = new BigDecimal(value.replace(",", "").replace("¥", "").replace("￥", ""));
        require(amount.signum() > 0, "money must be positive");
        return amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    private static BigDecimal parseNormalizedBudget(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private BookingTask applyAmendment(BookingTask current, Patch patch) {
        var phase = current.phase();
        require(phase == Phase.DRAFT || phase == Phase.QUOTED || phase == Phase.CONFIRMED,
                "submitted task cannot be amended");
        var amended = patch.apply(current.constraints());
        validateDate(amended.trip().date());
        return BookingTask.draft(amended);
    }

    private TaskStatePatchResolution<BookingTask> reviewAmendment(TaskSnapshot<BookingTask> observed,
            TaskSnapshot<BookingTask> current, Patch patch) {
        if (!isEditable(current.state().phase()))
            return new TaskStatePatchResolution.Rejected<>("submitted task cannot be amended");
        try {
            patch.apply(observed.state().constraints());
            var conflicts = conflictingFields(observed.state().constraints(), current.state().constraints(), patch);
            if (!conflicts.isEmpty())
                return new TaskStatePatchResolution.Conflict<>(conflicts,
                        "one or more patched fields changed after they were observed");
            var amended = patch.apply(current.state().constraints());
            validateDate(amended.trip().date());
            var merged = BookingTask.draft(amended);
            if (current.version() == observed.version())
                return new TaskStatePatchResolution.Apply<>(merged);
            return new TaskStatePatchResolution.Rebase<>(merged, "patched fields did not change after observation");
        }
        catch (IllegalArgumentException | ArithmeticException invalidPatch) {
            return new TaskStatePatchResolution.Rejected<>(invalidPatch.getMessage());
        }
    }

    private ArrayList<String> conflictingFields(Constraints observed, Constraints current, Patch patch) {
        var fields = new ArrayList<String>();
        addTripConflicts(fields, observed.trip(), current.trip(), patch);
        addBudgetConflict(fields, observed.maxTotalCny(), current.maxTotalCny(), patch);
        return fields;
    }

    private void addTripConflicts(ArrayList<String> fields, Trip observed, Trip current, Patch patch) {
        if (patch.date() != null && !observed.date().equals(current.date()))
            fields.add("trip.date");
        if (patch.origin() != null && !observed.origin().equals(current.origin()))
            fields.add("trip.origin");
        if (patch.destination() != null && !observed.destination().equals(current.destination()))
            fields.add("trip.destination");
    }

    private void addBudgetConflict(ArrayList<String> fields, BigDecimal observed, BigDecimal current, Patch patch) {
        if (patch.maxTotalCny() != null && !observed.equals(current))
            fields.add("constraints.maxTotalCny");
    }

    private boolean isEditable(Phase phase) {
        return phase == Phase.DRAFT || phase == Phase.QUOTED || phase == Phase.CONFIRMED;
    }

    public TaskSnapshot<BookingTask> select(TaskKey key, Selection selection) {
        var current = transitions.expected(key, selection.expectedVersion());
        var phase = current.state().phase();
        require(phase == Phase.DRAFT || phase == Phase.QUOTED || phase == Phase.CONFIRMED,
                "submitted task cannot be requoted");
        var offer = airline.offer(selection.offerId());
        require(offer.offerId().equals(selection.offerId()), "offer identity changed");
        validateOffer(current.state().constraints(), offer);
        return store.save(key, new StateUpdate<>(current.version(),
                new BookingTask(current.state().constraints(), TaskOperation.proposed(offer))));
    }

    /** 只由已认证的服务端确认入口调用，不挂载为模型工具。 */
    public TaskSnapshot<BookingTask> confirm(TaskKey key, long expectedVersion) {
        return operations.confirm(key, expectedVersion);
    }

    public TaskSnapshot<BookingTask> submit(TaskKey key, long expectedVersion) {
        return operations.execute(key, expectedVersion);
    }

    public TaskSnapshot<BookingTask> reconcile(TaskKey key) {
        return operations.reconcile(key);
    }

    private void validateOffer(Constraints constraints, Offer offer) {
        require(constraints.trip().equals(offer.trip()), "offer does not match trip");
        require(offer.totalCny().compareTo(constraints.maxTotalCny()) <= 0, "offer exceeds total budget");
        require(!offer.trip().date().isBefore(LocalDate.now(clock)), "departure date is in the past");
        require(clock.instant().isBefore(offer.expiresAt()), "quote expired");
        require(offer.equals(airline.offer(offer.offerId())), "quote changed; select and confirm again");
    }

    private void validateDate(LocalDate date) {
        if (date != null)
            require(!date.isBefore(LocalDate.now(clock)), "departure date is in the past");
    }

    private static OperationReceipt toOperationReceipt(AirlineGateway.Receipt receipt) {
        return new OperationReceipt(OperationReceipt.Status.valueOf(receipt.status().name()), receipt.orderId());
    }

}
