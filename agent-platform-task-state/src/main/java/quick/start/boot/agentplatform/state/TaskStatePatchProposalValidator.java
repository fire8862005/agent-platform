package quick.start.boot.agentplatform.state;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 校验模型提出的字段变更，不依赖具体业务领域。应用注册允许修改的字段及其说明或问题， 并提供从校验通过的字符串到领域补丁的转换。
 */
public final class TaskStatePatchProposalValidator<P> {

    private static final List<String> STATUSES = List.of("PROVIDED", "MISSING", "AMBIGUOUS", "UNCHANGED");

    private final Map<String, FieldDefinition> fields;

    private final Function<Map<String, String>, P> patchFactory;

    private final List<String> noFieldsQuestions;

    public TaskStatePatchProposalValidator(Map<String, FieldDefinition> fields,
            Function<Map<String, String>, P> patchFactory, List<String> noFieldsQuestions) {
        Objects.requireNonNull(fields, "fields");
        if (fields.isEmpty())
            throw new IllegalArgumentException("at least one proposal field must be registered");
        var definitions = new LinkedHashMap<String, FieldDefinition>();
        fields.forEach((name, definition) -> {
            if (name == null || name.isBlank())
                throw new IllegalArgumentException("proposal field name must not be blank");
            definitions.put(name, Objects.requireNonNull(definition, "field definition"));
        });
        this.fields = Collections.unmodifiableMap(definitions);
        this.patchFactory = Objects.requireNonNull(patchFactory, "patchFactory");
        this.noFieldsQuestions = requireNonBlankItems(noFieldsQuestions, "noFieldsQuestions");
    }

    public Validation<P> validate(TaskStatePatchProposal proposal, String userMessage) {
        Objects.requireNonNull(proposal, "proposal");
        Objects.requireNonNull(userMessage, "userMessage");
        var questions = new ArrayList<String>();
        var values = new LinkedHashMap<String, String>();
        for (var entry : proposal.fields().entrySet()) {
            var rejection = validateField(entry.getKey(), entry.getValue(), userMessage, values, questions);
            if (rejection != null)
                return Validation.rejected(rejection);
        }
        if (!questions.isEmpty())
            return Validation.clarify(questions);
        if (values.isEmpty())
            return Validation.clarify(noFieldsQuestions);
        return buildPatch(values);
    }

    private Rejection validateField(String fieldName, TaskStatePatchProposal.Field field, String userMessage,
            Map<String, String> values, List<String> questions) {
        var definition = fields.get(fieldName);
        if (definition == null)
            return new Rejection(RejectionCode.UNREGISTERED_FIELD, "unregistered proposal field: " + fieldName);
        if (field == null)
            return new Rejection(RejectionCode.INVALID_FIELD, "proposal field must not be null: " + fieldName);
        if (field.status() == TaskStatePatchProposal.Status.UNCHANGED)
            return validateUnchanged(fieldName, field);
        if (!hasEvidence(field.evidence(), userMessage))
            return new Rejection(RejectionCode.EVIDENCE_NOT_FOUND,
                    "proposal field evidence is not present in the user message: " + fieldName);
        if (field.status() == TaskStatePatchProposal.Status.MISSING
                || field.status() == TaskStatePatchProposal.Status.AMBIGUOUS) {
            if (field.value() != null)
                return new Rejection(RejectionCode.INVALID_FIELD,
                        "pending proposal field must not carry a value: " + fieldName);
            questions.add(definition.question().apply(field.status()));
            return null;
        }
        return validateProvided(fieldName, definition, field, values, questions);
    }

    private static Rejection validateUnchanged(String fieldName, TaskStatePatchProposal.Field field) {
        if (field.value() != null && !field.value().isBlank())
            return new Rejection(RejectionCode.INVALID_FIELD, "UNCHANGED field must not carry a value: " + fieldName);
        return null;
    }

    private static Rejection validateProvided(String fieldName, FieldDefinition definition,
            TaskStatePatchProposal.Field field, Map<String, String> values, List<String> questions) {
        if (field.value() == null || field.value().isBlank())
            return new Rejection(RejectionCode.INVALID_FIELD,
                    "provided proposal field must carry a value: " + fieldName);
        Optional<String> normalizedValue;
        try {
            normalizedValue = Objects.requireNonNull(
                    definition.normalizer().apply(new FieldInput(field.value(), field.evidence())),
                    "proposal field normalizer returned null");
        }
        catch (RuntimeException invalidValue) {
            return new Rejection(RejectionCode.INVALID_VALUE, invalidMessage(invalidValue));
        }
        if (normalizedValue.isEmpty()) {
            questions.add(definition.question().apply(TaskStatePatchProposal.Status.AMBIGUOUS));
            return null;
        }
        values.put(fieldName, normalizedValue.get());
        return null;
    }

    private Validation<P> buildPatch(Map<String, String> values) {
        try {
            return Validation.valid(patchFactory.apply(Collections.unmodifiableMap(values)));
        }
        catch (RuntimeException invalidValue) {
            return Validation.rejected(new Rejection(RejectionCode.INVALID_VALUE, invalidMessage(invalidValue)));
        }
    }

    private static String invalidMessage(RuntimeException invalidValue) {
        return "proposal value is invalid: "
                + Objects.requireNonNullElse(invalidValue.getMessage(), invalidValue.getClass().getSimpleName());
    }

    public String jsonSchema(ObjectMapper mapper) {
        Objects.requireNonNull(mapper, "mapper");
        var fieldSchemas = new LinkedHashMap<String, Object>();
        fields.forEach((name, definition) -> fieldSchemas.put(name, fieldSchema(definition)));
        var root = new LinkedHashMap<String, Object>();
        root.put("type", "object");
        root.put("properties", fieldSchemas);
        root.put("additionalProperties", false);
        try {
            return mapper.writeValueAsString(root);
        }
        catch (JacksonException serializationFailure) {
            throw new IllegalStateException("cannot encode proposal schema", serializationFailure);
        }
    }

    private static Map<String, Object> fieldSchema(FieldDefinition definition) {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("status", Map.of("type", "string", "enum", STATUSES));
        properties.put("value", Map.of("type", "string"));
        properties.put("evidence", Map.of("type", "string"));
        var schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("description", definition.description());
        schema.put("properties", properties);
        schema.put("required", List.of("status", "evidence"));
        schema.put("additionalProperties", false);
        return schema;
    }

    private static boolean hasEvidence(String evidence, String userMessage) {
        return evidence != null && !evidence.isBlank() && userMessage.contains(evidence);
    }

    static List<String> requireNonBlankItems(List<String> items, String name) {
        var copy = List.copyOf(Objects.requireNonNull(items, name));
        if (copy.isEmpty() || copy.stream().anyMatch(item -> item == null || item.isBlank()))
            throw new IllegalArgumentException(name + " must contain non-blank values");
        return copy;
    }

    public record FieldDefinition(String description, Function<TaskStatePatchProposal.Status, String> question,
            Function<FieldInput, Optional<String>> normalizer) {
        public FieldDefinition(String description, Function<TaskStatePatchProposal.Status, String> question) {
            this(description, question, input -> Optional.of(input.value()));
        }

        public FieldDefinition {
            if (description == null || description.isBlank())
                throw new IllegalArgumentException("field description must not be blank");
            Objects.requireNonNull(question, "question");
            Objects.requireNonNull(normalizer, "normalizer");
            if (question.apply(TaskStatePatchProposal.Status.MISSING) == null
                    || question.apply(TaskStatePatchProposal.Status.MISSING).isBlank()
                    || question.apply(TaskStatePatchProposal.Status.AMBIGUOUS) == null
                    || question.apply(TaskStatePatchProposal.Status.AMBIGUOUS).isBlank())
                throw new IllegalArgumentException("field questions must not be blank");
        }
    }

    public record FieldInput(String value, String evidence) {
        public FieldInput {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(evidence, "evidence");
        }
    }

    public enum RejectionCode {

        INVALID_PROPOSAL, UNREGISTERED_FIELD, INVALID_FIELD, EVIDENCE_NOT_FOUND, INVALID_VALUE, REJECTED

    }

    private record Rejection(RejectionCode code, String reason) {
    }

    public record Validation<P>(P patch, List<String> clarificationQuestions, String rejectionReason,
            RejectionCode rejectionCode) {
        public Validation(P patch, List<String> clarificationQuestions, String rejectionReason) {
            this(patch, clarificationQuestions, rejectionReason,
                    rejectionReason == null ? null : RejectionCode.REJECTED);
        }

        public Validation {
            clarificationQuestions = List
                .copyOf(Objects.requireNonNull(clarificationQuestions, "clarificationQuestions"));
            if (rejectionReason != null && rejectionReason.isBlank())
                throw new IllegalArgumentException("rejectionReason must not be blank");
            if ((rejectionReason == null) != (rejectionCode == null))
                throw new IllegalArgumentException("rejection code and reason must occur together");
            if (rejectionReason != null && !clarificationQuestions.isEmpty())
                throw new IllegalArgumentException("validation result has conflicting outcomes");
            if (patch != null && (!clarificationQuestions.isEmpty() || rejectionReason != null))
                throw new IllegalArgumentException("validation result has conflicting outcomes");
            if (patch == null && clarificationQuestions.isEmpty() && rejectionReason == null)
                throw new IllegalArgumentException("validation result has no outcome");
        }

        static <P> Validation<P> valid(P patch) {
            return new Validation<>(Objects.requireNonNull(patch, "patch"), List.of(), null);
        }

        static <P> Validation<P> clarify(List<String> questions) {
            return new Validation<>(null, questions, null);
        }

        static <P> Validation<P> rejected(Rejection rejection) {
            return new Validation<>(null, List.of(), rejection.reason(), rejection.code());
        }
    }

}
