package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Objects;

/** 应用对补丁作出的审查决定；只有显式 Rebase 才允许基于新版本合并。 */
public sealed interface TaskStatePatchResolution<S> permits TaskStatePatchResolution.Apply, TaskStatePatchResolution.Rebase, TaskStatePatchResolution.ClarificationRequired, TaskStatePatchResolution.Conflict, TaskStatePatchResolution.Rejected {

    <R> R accept(Visitor<S, R> visitor);

    interface Visitor<S, R> {

        R apply(S state);

        R rebase(S state, String reason);

        R clarify(List<String> questions);

        R conflict(List<String> fields, String reason);

        R reject(String reason);

    }

    record Apply<S>(S state) implements TaskStatePatchResolution<S> {
        public Apply {
            Objects.requireNonNull(state, "state");
        }

        public <R> R accept(Visitor<S, R> visitor) {
            return visitor.apply(state);
        }
    }

    record Rebase<S>(S state, String reason) implements TaskStatePatchResolution<S> {
        public Rebase {
            Objects.requireNonNull(state, "state");
            reason = requireText(reason, "reason");
        }

        public <R> R accept(Visitor<S, R> visitor) {
            return visitor.rebase(state, reason);
        }
    }

    record ClarificationRequired<S>(List<String> questions) implements TaskStatePatchResolution<S> {
        public ClarificationRequired {
            questions = requireItems(questions, "questions");
        }

        public <R> R accept(Visitor<S, R> visitor) {
            return visitor.clarify(questions);
        }
    }

    record Conflict<S>(List<String> fields, String reason) implements TaskStatePatchResolution<S> {
        public Conflict {
            fields = requireItems(fields, "fields");
            reason = requireText(reason, "reason");
        }

        public <R> R accept(Visitor<S, R> visitor) {
            return visitor.conflict(fields, reason);
        }
    }

    record Rejected<S>(String reason) implements TaskStatePatchResolution<S> {
        public Rejected {
            reason = requireText(reason, "reason");
        }

        public <R> R accept(Visitor<S, R> visitor) {
            return visitor.reject(reason);
        }
    }

    private static List<String> requireItems(List<String> items, String name) {
        var copy = List.copyOf(Objects.requireNonNull(items, name));
        if (copy.isEmpty() || copy.stream().anyMatch(item -> item == null || item.isBlank()))
            throw new IllegalArgumentException(name + " must contain non-blank values");
        return copy;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank())
            throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

}
