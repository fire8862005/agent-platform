package quick.start.boot.agentplatform.state;

import java.util.function.Supplier;
import java.util.function.Function;
import org.springframework.ai.chat.client.*;
import org.springframework.ai.chat.client.advisor.api.*;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** 放在原生 ToolCallAdvisor 之后、预算之前，每个模型回合独立读取状态。 */
public final class TaskStateAdvisor<S> implements CallAdvisor, StreamAdvisor {

    public static final String STATE_CONTEXT_KEY = TaskStateAdvisor.class.getName();

    public static final int ORDER = Integer.MAX_VALUE - 200;

    private static final String PROJECTION_MARKER = TaskStateAdvisor.class.getName() + ".projection";

    private final Supplier<TaskSnapshot<S>> load;

    private final Function<TaskSnapshot<S>, String> projection;

    public TaskStateAdvisor(Supplier<TaskSnapshot<S>> load, Function<TaskSnapshot<S>, String> projection) {
        this.load = Objects.requireNonNull(load, "load");
        this.projection = Objects.requireNonNull(projection, "projection");
    }

    public String getName() {
        return getClass().getSimpleName();
    }

    public int getOrder() {
        return ORDER;
    }

    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return chain.nextCall(prepare(request));
    }

    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return Flux.defer(() -> chain.nextStream(prepare(request))).subscribeOn(Schedulers.boundedElastic());
    }

    private ChatClientRequest prepare(ChatClientRequest request) {
        if (!(request.prompt().getOptions() instanceof ToolCallingChatOptions original)
                || !Boolean.FALSE.equals(original.getInternalToolExecutionEnabled())) {
            throw new IllegalArgumentException("TaskStateAdvisor requires ToolCallAdvisor before it");
        }
        var snapshot = Objects.requireNonNull(load.get(), "task snapshot");
        String text = Objects.requireNonNull(projection.apply(snapshot), "state projection");
        if (text.isBlank())
            throw new IllegalArgumentException("state projection is blank");
        var messages = new ArrayList<Message>();
        for (Message message : request.prompt().getInstructions()) {
            if (!(message instanceof SystemMessage
                    && Boolean.TRUE.equals(message.getMetadata().get(PROJECTION_MARKER))))
                messages.add(message);
        }
        messages.add(SystemMessage.builder().text(text).metadata(Map.of(PROJECTION_MARKER, true)).build());
        Object binding = original.getToolContext().get(STATE_CONTEXT_KEY);
        if (!(binding instanceof TaskStateSlot<?>))
            throw new IllegalArgumentException("request-scoped TaskStateSlot is required in toolContext");
        @SuppressWarnings("unchecked")
        var slot = (TaskStateSlot<S>) binding;
        slot.refresh(snapshot);
        return request.mutate().prompt(new Prompt(messages, original)).build();
    }

}
