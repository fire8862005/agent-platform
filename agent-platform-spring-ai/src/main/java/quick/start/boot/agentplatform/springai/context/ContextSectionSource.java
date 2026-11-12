package quick.start.boot.agentplatform.springai.context;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/** 每轮模型调用生成一个可选的可信上下文段；source 由应用绑定可信数据访问逻辑。 */
public record ContextSectionSource(String id, Function<Map<String, Object>, Optional<String>> loader,
        int budgetPriority, boolean omittableUnderBudget) {

    static final String SECTION_ID_METADATA = ContextSectionSource.class.getName() + ".id";

    static final String BUDGET_PRIORITY_METADATA = ContextSectionSource.class.getName() + ".budgetPriority";

    static final String BUDGET_OMITTABLE_METADATA = ContextSectionSource.class.getName() + ".omittableUnderBudget";

    public ContextSectionSource(String id, Function<Map<String, Object>, Optional<String>> loader) {
        this(id, loader, 0, false);
    }

    public ContextSectionSource {
        if (id == null || id.isBlank())
            throw new IllegalArgumentException("context section id must not be blank");
        Objects.requireNonNull(loader, "loader");
        if (budgetPriority < 0)
            throw new IllegalArgumentException("context section budget priority must not be negative");
    }

    public static ContextSectionSource of(String id, Supplier<String> loader) {
        Objects.requireNonNull(loader, "loader");
        return fromContext(id, ignored -> Optional.of(loader.get()));
    }

    public static ContextSectionSource optional(String id, Supplier<Optional<String>> loader) {
        Objects.requireNonNull(loader, "loader");
        return fromContext(id, ignored -> loader.get());
    }

    public static ContextSectionSource fromContext(String id, Function<Map<String, Object>, Optional<String>> loader) {
        return new ContextSectionSource(id, loader);
    }

    /** 明确允许在最终输入仍超预算时省略本段；数值越低越先尝试省略。 */
    public ContextSectionSource omittableUnderBudget(int priority) {
        return new ContextSectionSource(id, loader, priority, true);
    }

}
