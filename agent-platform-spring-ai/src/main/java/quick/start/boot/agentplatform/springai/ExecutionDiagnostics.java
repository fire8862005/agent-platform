package quick.start.boot.agentplatform.springai;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** 有界的内部诊断快照；不读取 message、toString 或任意业务字段。 */
final class ExecutionDiagnostics {

    private static final int MAX_ERRORS = 8;

    private static final int MAX_FRAMES = 6;

    private ExecutionDiagnostics() {
    }

    static String describe(Throwable error) {
        var pending = new ArrayDeque<Failure>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(new Failure(error, "error"));
        var text = new StringBuilder();
        while (!pending.isEmpty() && seen.size() < MAX_ERRORS) {
            var next = pending.removeFirst();
            if (!seen.add(next.error())) {
                text.append(" [cycle/reference]");
                continue;
            }
            append(text, next);
            enqueue(pending, next, text);
        }
        if (!pending.isEmpty()) {
            text.append(" [errors truncated]");
        }
        return text.toString();
    }

    static Throwable rootCause(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(error);
        while (seen.size() < MAX_ERRORS && error.getCause() != null && seen.add(error.getCause())) {
            error = error.getCause();
        }
        return error;
    }

    static String typeName(Throwable error) {
        String simpleName = error.getClass().getSimpleName();
        return simpleName.isBlank() ? error.getClass().getName() : simpleName;
    }

    static String location(Throwable error) {
        var frames = error.getStackTrace();
        return frames.length == 0 ? "unknown" : frame(frames[0]);
    }

    private static void append(StringBuilder text, Failure failure) {
        var error = failure.error();
        text.append(" [").append(failure.relation()).append(" type=").append(error.getClass().getName());
        if (error instanceof ExecutionLimitException limit) {
            text.append(" reason=").append(limit.reason());
        }
        var frames = error.getStackTrace();
        for (int index = 0; index < Math.min(frames.length, MAX_FRAMES); index++) {
            text.append(" at=").append(frame(frames[index]));
        }
        if (frames.length > MAX_FRAMES) {
            text.append(" framesTruncated");
        }
        text.append(']');
    }

    private static void enqueue(ArrayDeque<Failure> pending, Failure failure, StringBuilder text) {
        var error = failure.error();
        if (error.getCause() != null) {
            pending.addFirst(new Failure(error.getCause(), failure.relation() + ".cause"));
        }
        var suppressed = error.getSuppressed();
        int available = MAX_ERRORS - pending.size();
        for (int index = 0; index < Math.min(suppressed.length, available); index++) {
            pending.addLast(new Failure(suppressed[index], failure.relation() + ".suppressed[" + index + "]"));
        }
        if (suppressed.length > available) {
            text.append(" [suppressed truncated]");
        }
    }

    private static String frame(StackTraceElement frame) {
        return safe(frame.getClassName()) + "." + safe(frame.getMethodName()) + "(" + safe(frame.getFileName()) + ":"
                + frame.getLineNumber() + ")";
    }

    private static String safe(String value) {
        if (value == null) {
            return "unknown";
        }
        return value.substring(0, Math.min(value.length(), 128)).replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", "_");
    }

    private record Failure(Throwable error, String relation) {
    }

}
