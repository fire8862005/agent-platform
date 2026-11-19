package quick.start.boot.agentplatform.springai;

import java.util.concurrent.CancellationException;
import java.util.function.Supplier;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

final class ManagedToolCalls {

    private final Sinks.Empty<Void> drained = Sinks.empty();

    private int active;

    private boolean closed;

    String invoke(Supplier<String> call) {
        enter();
        try {
            return call.get();
        }
        finally {
            exit();
        }
    }

    private synchronized void enter() {
        if (closed)
            throw new CancellationException("execution ended");
        active++;
    }

    private void exit() {
        boolean complete;
        synchronized (this) {
            complete = --active == 0 && closed;
        }
        if (complete)
            drained.tryEmitEmpty();
    }

    void close() {
        boolean complete;
        synchronized (this) {
            if (closed)
                return;
            closed = true;
            complete = active == 0;
        }
        if (complete)
            drained.tryEmitEmpty();
    }

    Mono<Void> drained() {
        return drained.asMono();
    }

}
