package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class TaskStatePatchProposalValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void acceptsArbitraryRegisteredFieldsWithoutFieldSpecificValidatorBranches() {
        var validator = validator(Map.of("deliveryWindow", new TaskStatePatchProposalValidator.FieldDefinition(
                "Preferred delivery window, such as morning or afternoon.", status -> "clarify delivery window")));

        var result = validator.validate(
                new TaskStatePatchProposal(Map.of("deliveryWindow", new TaskStatePatchProposal.Field(
                        TaskStatePatchProposal.Status.PROVIDED, "morning", "deliver in the morning"))),
                "Please deliver in the morning");

        assertThat(result.patch()).containsExactlyEntriesOf(Map.of("deliveryWindow", "morning"));
        assertThat(result.clarificationQuestions()).isEmpty();
        assertThat(result.rejectionReason()).isNull();
    }

    @Test
    void appliesRegisteredFieldNormalizationAndReturnsClarificationWhenItCannotResolve() {
        var definition = new TaskStatePatchProposalValidator.FieldDefinition("Delivery time window.",
                status -> "Please clarify the delivery time.",
                input -> input.value().equals("morning") ? Optional.of("08:00-12:00") : Optional.empty());
        var validator = validator(Map.of("deliveryWindow", definition));
        var normalized = validator.validate(
                new TaskStatePatchProposal(Map.of("deliveryWindow", new TaskStatePatchProposal.Field(
                        TaskStatePatchProposal.Status.PROVIDED, "morning", "in the morning"))),
                "Deliver in the morning");
        var unresolved = validator.validate(new TaskStatePatchProposal(Map.of("deliveryWindow",
                new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.PROVIDED, "sometime", "sometime"))),
                "Deliver sometime");

        assertThat(normalized.patch()).containsExactlyEntriesOf(Map.of("deliveryWindow", "08:00-12:00"));
        assertThat(unresolved.patch()).isNull();
        assertThat(unresolved.clarificationQuestions()).containsExactly("Please clarify the delivery time.");
    }

    @Test
    void schemaContainsOnlyTheRegisteredFieldDefinitions() throws Exception {
        var validator = validator(Map.of("preferredSeat",
                new TaskStatePatchProposalValidator.FieldDefinition("Preferred seat area.", status -> "clarify seat")));

        var schema = JSON.readTree(validator.jsonSchema(JSON));

        assertThat(schema.path("properties").has("preferredSeat")).isTrue();
        assertThat(schema.path("properties").has("date")).isFalse();
        assertThat(schema.path("properties").path("preferredSeat").path("description").asString())
            .isEqualTo("Preferred seat area.");
        assertThat(schema.path("required").isMissingNode()).isTrue();
    }

    @Test
    void combinesMissingAndAmbiguousFieldQuestionsWithoutCreatingPatch() {
        var definitions = new LinkedHashMap<String, TaskStatePatchProposalValidator.FieldDefinition>();
        definitions.put("deliveryWindow", new TaskStatePatchProposalValidator.FieldDefinition("Delivery time window.",
                status -> "Please clarify the delivery time."));
        definitions.put("preferredSeat", new TaskStatePatchProposalValidator.FieldDefinition("Seat location.",
                status -> "Please choose a seat location."));
        var validator = validator(definitions);

        var result = validator.validate(new TaskStatePatchProposal(Map.of("deliveryWindow",
                new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.MISSING, null,
                        "Change the delivery time"),
                "preferredSeat",
                new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.AMBIGUOUS, null, "move my seat"))),
                "Change the delivery time and move my seat");

        assertThat(result.patch()).isNull();
        assertThat(result.clarificationQuestions()).containsExactlyInAnyOrder("Please clarify the delivery time.",
                "Please choose a seat location.");
        assertThat(result.rejectionReason()).isNull();
    }

    @Test
    void rejectsUnregisteredFieldsAndEvidenceNotFoundInTheCurrentMessage() {
        var validator = validator(Map.of("preferredSeat", new TaskStatePatchProposalValidator.FieldDefinition(
                "Seat location.", status -> "Please choose a seat location.")));

        var unknown = validator.validate(new TaskStatePatchProposal(Map.of("unknownField",
                new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.PROVIDED, "value", "set unknown"))),
                "set unknown");
        var forged = validator.validate(
                new TaskStatePatchProposal(Map.of("preferredSeat",
                        new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.PROVIDED, "window", "window"))),
                "choose an aisle seat");

        assertThat(unknown.rejectionReason()).contains("unregistered");
        assertThat(unknown.rejectionCode()).isEqualTo(TaskStatePatchProposalValidator.RejectionCode.UNREGISTERED_FIELD);
        assertThat(forged.rejectionReason()).contains("evidence");
        assertThat(forged.rejectionCode()).isEqualTo(TaskStatePatchProposalValidator.RejectionCode.EVIDENCE_NOT_FOUND);
    }

    @Test
    void rejectsInvalidFieldPayloadsAndNormalizerOrPatchFactoryFailures() {
        var validator = new TaskStatePatchProposalValidator<>(
                Map.of("preferredSeat", new TaskStatePatchProposalValidator.FieldDefinition("Seat location.",
                        status -> "Please choose a seat location.", input -> {
                            if ("bad".equals(input.value())) {
                                throw new IllegalArgumentException("unsupported seat");
                            }
                            return Optional.of(input.value());
                        })),
                values -> {
                    if ("forbidden".equals(values.get("preferredSeat"))) {
                        throw new IllegalStateException("seat unavailable");
                    }
                    return Map.copyOf(values);
                }, List.of("No fields were proposed."));

        var nullField = new LinkedHashMap<String, TaskStatePatchProposal.Field>();
        nullField.put("preferredSeat", null);
        assertThat(validator.validate(new TaskStatePatchProposal(nullField), "seat").rejectionReason())
            .contains("must not be null");

        assertThat(validator.validate(
                new TaskStatePatchProposal(Map.of("preferredSeat",
                        new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.UNCHANGED, "window", ""))),
                "keep")
            .rejectionReason()).contains("UNCHANGED");

        var unchangedBlank = validator
            .validate(
                    new TaskStatePatchProposal(Map.of("preferredSeat",
                            new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.UNCHANGED, " ", ""))),
                    "keep");
        assertThat(unchangedBlank.clarificationQuestions()).containsExactly("No fields were proposed.");

        assertThat(validator.validate(
                new TaskStatePatchProposal(Map.of("preferredSeat",
                        new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.MISSING, "window", "seat"))),
                "change seat")
            .rejectionReason()).contains("pending");

        assertThat(validator.validate(
                new TaskStatePatchProposal(Map.of("preferredSeat",
                        new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.PROVIDED, " ", "seat"))),
                "change seat")
            .rejectionReason()).contains("provided");

        assertThat(validator.validate(
                new TaskStatePatchProposal(Map.of("preferredSeat",
                        new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.PROVIDED, "bad", "bad"))),
                "choose bad")
            .rejectionReason()).contains("unsupported seat");

        assertThat(validator.validate(new TaskStatePatchProposal(Map.of("preferredSeat",
                new TaskStatePatchProposal.Field(TaskStatePatchProposal.Status.PROVIDED, "forbidden", "forbidden"))),
                "choose forbidden")
            .rejectionReason()).contains("seat unavailable");
    }

    @Test
    void rejectsEmptyOrBlankDefaultClarificationQuestions() {
        var fields = Map.of("preferredSeat",
                new TaskStatePatchProposalValidator.FieldDefinition("Seat location.", status -> "Choose seat"));
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> new TaskStatePatchProposalValidator<>(fields, Map::copyOf, List.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("noFieldsQuestions");
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> new TaskStatePatchProposalValidator<>(fields, Map::copyOf, List.of(" ")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("noFieldsQuestions");
    }

    @Test
    void validationOutcomeKeepsCodeAndReasonTogetherAndPreservesLegacyConstruction() {
        var legacy = new TaskStatePatchProposalValidator.Validation<String>(null, List.of(), "legacy reason");
        assertThat(legacy.rejectionCode()).isEqualTo(TaskStatePatchProposalValidator.RejectionCode.REJECTED);
        assertThat(legacy.rejectionReason()).isEqualTo("legacy reason");
        var code = TaskStatePatchProposalValidator.RejectionCode.INVALID_FIELD;
        org.assertj.core.api.Assertions
            .assertThatThrownBy(
                    () -> new TaskStatePatchProposalValidator.Validation<String>(null, List.of(), null, code))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(
                    () -> new TaskStatePatchProposalValidator.Validation<String>(null, List.of(), "reason", null))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new TaskStatePatchProposalValidator.Validation<String>(null, List.of("question"), "reason", code))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(
                    () -> new TaskStatePatchProposalValidator.Validation<String>("patch", List.of(), "reason", code))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> new TaskStatePatchProposalValidator.Validation<String>(null, List.of(), " "))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> new TaskStatePatchProposalValidator.Validation<String>(null, List.of(), null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private TaskStatePatchProposalValidator<Map<String, String>> validator(
            Map<String, TaskStatePatchProposalValidator.FieldDefinition> fields) {
        return new TaskStatePatchProposalValidator<>(fields, Map::copyOf, List.of("No fields were proposed."));
    }

}
