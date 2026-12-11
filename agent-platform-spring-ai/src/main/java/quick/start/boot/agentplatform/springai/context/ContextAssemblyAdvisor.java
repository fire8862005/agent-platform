package quick.start.boot.agentplatform.springai.context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** 每轮调用重建应用上下文段，位于工具循环后和最终预算检查前。 */
public final class ContextAssemblyAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(ContextAssemblyAdvisor.class);

    public static final int ORDER = Integer.MAX_VALUE - 150;

    private final List<ContextSectionSource> sources;

    public ContextAssemblyAdvisor(List<ContextSectionSource> sources) {
        this.sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
        var ids = new HashSet<String>();
        for (ContextSectionSource source : this.sources) {
            if (!ids.add(Objects.requireNonNull(source, "source").id()))
                throw new IllegalArgumentException("duplicate context section id: " + source.id());
        }
    }

    public static List<Advisor> managedPipeline(ContextBudgetAdvisor budget, List<ContextSectionSource> sources) {
        Objects.requireNonNull(budget, "budget");
        return List.of(ToolCallingAdvisor.builder().build(), new ManagedToolLoopAdvisor(),
                new ContextAssemblyAdvisor(sources), budget);
    }

    public static boolean isManagedToolLoop(Advisor advisor) {
        return advisor instanceof ManagedToolLoopAdvisor;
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

    private Map<String, Object> toolContext(ChatClientRequest request,
            org.springframework.ai.chat.prompt.ChatOptions original) {
        if (!(original instanceof ToolCallingChatOptions options))
            return Map.of();

        return toolContext(request, options);
    }

    private Map<String, Object> toolContext(ChatClientRequest request, ToolCallingChatOptions options) {
        if (hasTools(options))
            requireManagedToolLoop(request);
        var context = options.getToolContext() == null ? Map.<String, Object>of() : options.getToolContext();
        return Collections.unmodifiableMap(new LinkedHashMap<>(context));
    }

    private void requireManagedToolLoop(ChatClientRequest request) {
        if (!Boolean.TRUE.equals(request.context().get(ManagedToolLoopAdvisor.CONTEXT_KEY))) {
            throw new IllegalArgumentException("ContextAssemblyAdvisor requires ToolCallingAdvisor managed loop");
        }
    }

    private boolean hasTools(ToolCallingChatOptions options) {
        return options.getToolCallbacks() != null && !options.getToolCallbacks().isEmpty();
    }

    private List<Message> withoutGeneratedSections(List<Message> instructions) {
        return instructions.stream()
            .filter(message -> !isGeneratedSection(message))
            .collect(Collectors.toCollection(ArrayList::new));
    }

    private boolean isGeneratedSection(Message message) {
        return message instanceof SystemMessage
                && message.getMetadata().containsKey(ContextSectionSource.SECTION_ID_METADATA);
    }

    private void appendSections(List<Message> messages, Map<String, Object> toolContext, String executionId) {
        for (ContextSectionSource source : sources)
            appendSection(messages, source, toolContext, executionId);
    }

    private void appendSection(List<Message> messages, ContextSectionSource source, Map<String, Object> toolContext,
            String executionId) {
        long started = System.nanoTime();
        try {
            var section = loadSection(source, toolContext);
            if (section.isEmpty()) {
                log.debug("agent.context.section.skipped executionId={} sectionId={} durationMs={}", executionId,
                        ContextDiagnostics.sectionId(source.id()),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                return;
            }
            messages.add(toSystemMessage(source, section.get()));
            log.debug(
                    "agent.context.section.loaded executionId={} sectionId={} chars={} omittable={} priority={} durationMs={}",
                    executionId, ContextDiagnostics.sectionId(source.id()), section.get().length(),
                    source.omittableUnderBudget(), source.budgetPriority(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        }
        catch (RuntimeException failure) {
            log.debug("agent.context.section.failed executionId={} sectionId={} errorType={} durationMs={}",
                    executionId, ContextDiagnostics.sectionId(source.id()), failure.getClass().getName(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            throw failure;
        }
    }

    private Optional<String> loadSection(ContextSectionSource source, Map<String, Object> toolContext) {
        var section = Objects.requireNonNull(source.loader().apply(toolContext), "context source returned null");
        if (section.isEmpty())
            return section;

        return Optional.of(validateSectionContent(source.id(), section.get()));
    }

    private String validateSectionContent(String sourceId, String content) {
        Objects.requireNonNull(content, "context section");
        if (content.isBlank())
            throw new IllegalArgumentException("context section must not be blank: " + sourceId);
        return content;
    }

    private SystemMessage toSystemMessage(ContextSectionSource source, String content) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put(ContextSectionSource.SECTION_ID_METADATA, source.id());
        metadata.put(ContextSectionSource.BUDGET_OMITTABLE_METADATA, source.omittableUnderBudget());
        if (source.omittableUnderBudget())
            metadata.put(ContextSectionSource.BUDGET_PRIORITY_METADATA, source.budgetPriority());
        return SystemMessage.builder().text(content).metadata(metadata).build();
    }

    private ChatClientRequest prepare(ChatClientRequest request) {
        String executionId = ContextDiagnostics.executionId(request);
        var original = request.prompt().getOptions();
        var toolContext = toolContext(request, original);
        var messages = withoutGeneratedSections(request.prompt().getInstructions());
        int retainedMessages = messages.size();
        log.debug("agent.context.assembly.start executionId={} sourceCount={} retainedMessages={} replacedSections={}",
                executionId, sources.size(), retainedMessages,
                request.prompt().getInstructions().size() - retainedMessages);
        appendSections(messages, toolContext, executionId);
        log.debug("agent.context.assembly.end executionId={} loadedSections={} messageCount={}", executionId,
                messages.size() - retainedMessages, messages.size());
        return request.mutate().prompt(new Prompt(messages, original)).build();
    }

}
