package quick.start.boot.agentplatform.state;

import java.util.Objects;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ToolContext;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.context.AgentContextSupport;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;

/** 已认证任务的显式接线；不创建登录系统、模型、数据库或聊天记忆。 */
public final class TaskAgentSupport<S> {

    private static final String OWNER_CONTEXT_KEY = TaskAgentSupport.class.getName() + ".owner";

    public record Binding<S>(TaskKey owner, TaskStateStore<S> store, Function<TaskSnapshot<S>, String> projection) {
        public Binding {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(store, "store");
            Objects.requireNonNull(projection, "projection");
        }
    }

    private final Binding<S> binding;

    public TaskAgentSupport(Binding<S> binding) {
        this.binding = Objects.requireNonNull(binding, "binding");
    }

    public static <S> TaskAgentSupport<S> of(TaskKey owner, TaskStateStore<S> store,
            Function<TaskSnapshot<S>, String> projection) {
        return new TaskAgentSupport<>(new Binding<>(owner, store, projection));
    }

    public TaskKey owner() {
        return binding.owner();
    }

    public ChatClient.Builder configure(ChatClient.Builder client, ContextBudgetAdvisor budget) {
        return configure(client, budget, new ContextSectionSource[0]);
    }

    public ChatClient.Builder configure(ChatClient.Builder client, ContextBudgetAdvisor budget,
            ContextSectionSource... additionalSources) {
        var sources = new ArrayList<ContextSectionSource>();
        sources.add(ContextSectionSource.fromContext("task-state", context -> {
            if (!binding.owner().equals(context.get(OWNER_CONTEXT_KEY)))
                throw new IllegalArgumentException("task context belongs to another owner or is missing");
            if (!(context.get(TaskStateAdvisor.STATE_CONTEXT_KEY) instanceof TaskStateSlot slot))
                throw new IllegalArgumentException("request-scoped TaskStateSlot is required in toolContext");
            var snapshot = Objects.requireNonNull(binding.store().load(binding.owner()), "task snapshot");
            String text = Objects.requireNonNull(binding.projection().apply(snapshot), "state projection");
            if (text.isBlank())
                throw new IllegalArgumentException("state projection is blank");
            slot.refresh(snapshot);
            return java.util.Optional.of(text);
        }));
        sources.addAll(List.of(Objects.requireNonNull(additionalSources, "additionalSources")));
        return AgentContextSupport.configure(client, budget, sources.toArray(ContextSectionSource[]::new));
    }

    public AgentRequest.Builder request(String message) {
        return AgentRequest.builder(message)
            .tenantId(binding.owner().tenant())
            .subjectId(binding.owner().subject())
            .toolContextFactory(() -> toolContext(new TaskStateSlot()));
    }

    /** 供同一已认证请求构造原生 ToolContext；不要接受客户端或模型提供的 map。 */
    public Map<String, Object> toolContext(TaskStateSlot slot) {
        return Map.of(OWNER_CONTEXT_KEY, binding.owner(), TaskStateAdvisor.STATE_CONTEXT_KEY,
                Objects.requireNonNull(slot, "slot"));
    }

    public long observedVersion(ToolContext context) {
        return observedSlot(context).snapshot().version();
    }

    /** 返回本轮模型上下文中可信的观察快照；Class token 在边界验证状态 DTO 类型。 */
    public <T> TaskSnapshot<T> observedSnapshot(ToolContext context, Class<T> stateType) {
        return observedSlot(context).snapshot(Objects.requireNonNull(stateType, "stateType"));
    }

    public <P> TaskStatePatchAccess<S, P> statePatches(Class<S> stateType, TaskStatePatchReviewer<S, P> reviewer) {
        return new TaskStatePatchAccess<>(this, stateType,
                new TaskStatePatchCoordinator<>(binding.store(), Objects.requireNonNull(reviewer, "reviewer")));
    }

    private TaskStateSlot observedSlot(ToolContext context) {
        if (context == null || !binding.owner().equals(context.getContext().get(OWNER_CONTEXT_KEY)))
            throw new IllegalArgumentException("task context belongs to another owner or is missing");
        if (!(context.getContext().get(TaskStateAdvisor.STATE_CONTEXT_KEY) instanceof TaskStateSlot slot))
            throw new IllegalArgumentException("task state slot required");
        return slot;
    }

}
