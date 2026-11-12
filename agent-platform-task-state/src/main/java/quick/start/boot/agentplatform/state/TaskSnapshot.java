package quick.start.boot.agentplatform.state;

public record TaskSnapshot<S>(long version, S state) {
    public TaskSnapshot {
        if (version < 0)
            throw new IllegalArgumentException("negative state version");
        java.util.Objects.requireNonNull(state, "state");
    }
}
