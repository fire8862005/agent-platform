package quick.start.boot.agentplatform.state;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 通用的自然语言补丁提议；字段由业务注册，框架只负责结构和边界。 */
public record TaskStatePatchProposal(Map<String, TaskStatePatchProposal.Field> fields) {

    public TaskStatePatchProposal {
        Objects.requireNonNull(fields, "fields");
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    public record Field(Status status, String value, String evidence) {
        public Field {
            Objects.requireNonNull(status, "status");
            value = trim(value);
            evidence = trim(evidence);
        }

        private static String trim(String value) {
            return value == null ? null : value.trim();
        }
    }

    public enum Status {

        PROVIDED, MISSING, AMBIGUOUS, UNCHANGED

    }

}
