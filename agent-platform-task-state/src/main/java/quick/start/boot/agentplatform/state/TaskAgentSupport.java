package quick.start.boot.agentplatform.state;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ToolContext;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.context.AgentContextSupport;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;

/** 可跨任务共享的静态任务配置；身份、原文和可变状态只存在于单次执行上下文。 */
public final class TaskAgentSupport<S> {

    private static final String REQUEST_CONTEXT_KEY = TaskAgentSupport.class.getName() + ".request";

    private static final String ADVISOR_OWNER_KEY = TaskAgentSupport.class.getName() + ".owner";

    private static final String DEFAULT_CONVERSATION = "task-default";

    private final TaskStateStore<S> store;

    private final Function<TaskSnapshot<S>, String> projection;

    private final Object identity = new Object();

    public TaskAgentSupport(TaskStateStore<S> store, Function<TaskSnapshot<S>, String> projection) {
        this.store = Objects.requireNonNull(store, "store");
        this.projection = Objects.requireNonNull(projection, "projection");
    }

    public static <S> TaskAgentSupport<S> of(TaskStateStore<S> store, Function<TaskSnapshot<S>, String> projection) {
        return new TaskAgentSupport<>(store, projection);
    }

    public ChatClient.Builder configure(ChatClient.Builder client, ContextBudgetAdvisor budget) {
        return configure(client, budget, new ContextSectionSource[0]);
    }

    public ChatClient.Builder configure(ChatClient.Builder client, ContextBudgetAdvisor budget,
            ContextSectionSource... additionalSources) {
        var sources = new ArrayList<ContextSectionSource>();
        sources.add(ContextSectionSource.fromContext("task-state", context -> {
            var request = requestContext(context);
            var snapshot = Objects.requireNonNull(store.load(request.owner()), "task snapshot");
            String text = project(snapshot);
            request.slot().refresh(snapshot);
            return java.util.Optional.of(text);
        }));
        sources.addAll(List.of(Objects.requireNonNull(additionalSources, "additionalSources")));
        return AgentContextSupport.configure(client, budget, sources.toArray(ContextSectionSource[]::new));
    }

    public AgentRequest request(TaskKey owner, String message) {
        return request(owner, null, message, Map.of());
    }

    public AgentRequest request(TaskKey owner, String conversationId, String message) {
        return request(owner, conversationId, message, Map.of());
    }

    public AgentRequest request(TaskKey owner, String message, Map<String, Object> additionalContext) {
        return request(owner, null, message, additionalContext);
    }

    public AgentRequest request(TaskKey owner, String conversationId, String message,
            Map<String, Object> additionalContext) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(message, "message");
        if (conversationId != null && conversationId.isBlank())
            throw new IllegalArgumentException("conversationId must not be blank");
        var context = Map.copyOf(Objects.requireNonNull(additionalContext, "additionalContext"));
        if (context.containsKey(REQUEST_CONTEXT_KEY) || context.containsKey(TaskStateAdvisor.STATE_CONTEXT_KEY)
                || context.containsKey(AgentRequestContext.ADVISOR_CONTEXT_KEY))
            throw new IllegalArgumentException("additional context contains a reserved key");

        var request = AgentRequest.builder(message)
            .tenantId(owner.tenant())
            .subjectId(owner.subject())
            .toolContext(context)
            .toolContextFactory(() -> taskContext(owner, message, new TaskStateSlot()))
            .memoryConversationId(memoryConversationId(owner, conversationId));
        if (conversationId != null)
            request.conversationId(conversationId);
        request.configure(prompt -> prompt.advisors(spec -> spec.param(ADVISOR_OWNER_KEY, owner)));
        return request.build();
    }

    /** RAG Advisor 可从 Query.context() 直接取得只读的服务端 owner。 */
    public static TaskKey ownerFromAdvisorContext(Map<String, Object> advisorContext) {
        Object owner = Objects.requireNonNull(advisorContext, "advisorContext").get(ADVISOR_OWNER_KEY);
        if (owner instanceof TaskKey taskKey)
            return taskKey;
        throw new IllegalArgumentException("trusted task owner is missing from advisor context");
    }

    public TaskKey owner(ToolContext context) {
        return requestContext(context).owner();
    }

    public String observedUserMessage(ToolContext context) {
        return requestContext(context).userMessage();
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
                new TaskStatePatchCoordinator<>(store, Objects.requireNonNull(reviewer, "reviewer")));
    }

    private RequestContext requestContext(ToolContext context) {
        if (context == null)
            throw new IllegalArgumentException("task context is missing");
        return requestContext(context.getContext());
    }

    private RequestContext requestContext(Map<String, Object> context) {
        Object value = Objects.requireNonNull(context, "context").get(REQUEST_CONTEXT_KEY);
        if (value instanceof RequestContext request && request.supportIdentity() == identity)
            return request;
        throw new IllegalArgumentException("trusted task context is missing");
    }

    Map<String, Object> taskContext(TaskKey owner, String userMessage, TaskStateSlot slot) {
        return Map.of(REQUEST_CONTEXT_KEY, new RequestContext(identity, owner, userMessage, slot),
                TaskStateAdvisor.STATE_CONTEXT_KEY, slot);
    }

    private TaskStateSlot observedSlot(ToolContext context) {
        return requestContext(context).slot();
    }

    private String project(TaskSnapshot<S> snapshot) {
        String text = Objects.requireNonNull(projection.apply(snapshot), "state projection");
        if (text.isBlank())
            throw new IllegalArgumentException("state projection is blank");
        return text;
    }

    private String memoryConversationId(TaskKey owner, String conversationId) {
        return "task-v1:" + component(owner.tenant()) + component(owner.subject()) + component(owner.taskId())
                + (conversationId == null ? "D" + component(DEFAULT_CONVERSATION) : "C" + component(conversationId));
    }

    private static String component(String value) {
        return value.length() + ":" + value + ";";
    }

    record RequestContext(Object supportIdentity, TaskKey owner, String userMessage, TaskStateSlot slot) {
        RequestContext {
            Objects.requireNonNull(supportIdentity, "supportIdentity");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(userMessage, "userMessage");
            Objects.requireNonNull(slot, "slot");
        }
    }

}
