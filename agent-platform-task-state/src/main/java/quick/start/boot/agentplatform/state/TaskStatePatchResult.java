package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 补丁处理后的业务结果，供应用转成工具结果或下一轮澄清提示。 */
public sealed interface TaskStatePatchResult<S> permits TaskStatePatchResult.Applied, TaskStatePatchResult.ClarificationRequired, TaskStatePatchResult.Conflict, TaskStatePatchResult.Rejected {

    record Applied<S>(TaskSnapshot<S> snapshot, Optional<String> rebaseReason) implements TaskStatePatchResult<S> {
        public Applied(TaskSnapshot<S> snapshot) {
            this(snapshot, Optional.empty());
        }

        public Applied {
            Objects.requireNonNull(snapshot, "snapshot");
            rebaseReason = Objects.requireNonNull(rebaseReason, "rebaseReason");
            rebaseReason.ifPresent(reason -> {
                if (reason.isBlank())
                    throw new IllegalArgumentException("rebaseReason must not be blank");
            });
        }
    }

    record ClarificationRequired<S>(TaskSnapshot<S> current,
            List<String> questions) implements TaskStatePatchResult<S> {
        public ClarificationRequired {
            Objects.requireNonNull(current, "current");
            questions = List.copyOf(Objects.requireNonNull(questions, "questions"));
            if (questions.isEmpty() || questions.stream().anyMatch(String::isBlank))
                throw new IllegalArgumentException("questions must contain non-blank values");
        }
    }

    record Conflict<S>(TaskSnapshot<S> current, List<String> fields, String reason) implements TaskStatePatchResult<S> {
        public Conflict {
            Objects.requireNonNull(current, "current");
            fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
            Objects.requireNonNull(reason, "reason");
            if (fields.stream().anyMatch(String::isBlank) || reason.isBlank())
                throw new IllegalArgumentException("conflict details must not be blank");
        }
    }

    record Rejected<S>(TaskSnapshot<S> current, String reason) implements TaskStatePatchResult<S> {
        public Rejected {
            Objects.requireNonNull(current, "current");
            Objects.requireNonNull(reason, "reason");
            if (reason.isBlank())
                throw new IllegalArgumentException("reason must not be blank");
        }
    }

}
