package quick.start.boot.agentplatform.springai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.DefaultChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

/** Spring AI 的请求槽适配集中在这里，应用不需要了解内部组装顺序。 */
final class PreparedRequestAssembly {

    private PreparedRequestAssembly() {
    }

    static ChatClient.ChatClientRequestSpec assemble(AgentClientConfig config, AgentRequest request,
            AgentRequestContext execution) {
        return assemble(config, request, execution, List.of());
    }

    static ChatClient.ChatClientRequestSpec assemble(AgentClientConfig config, AgentRequest request,
            AgentRequestContext execution, List<Message> historyMessages) {
        var result = request.prepare(execution);
        var context = new LinkedHashMap<String, Object>(request.toolContext());
        if (context.containsKey(AgentRequestContext.ADVISOR_CONTEXT_KEY)) {
            throw new IllegalArgumentException("request context contains platform reserved key");
        }
        context.putAll(result.toolContext());
        var prompt = config.client().prompt().user(request.message());
        request.applyConfigure(prompt);
        apply(prompt, result, config);
        request.appendImages(prompt);
        String managedMemoryId = applyMemoryConversationId(prompt, config, request, result);
        prependHistory(prompt, historyMessages);
        validateFinalSpec(prompt, config, managedMemoryId);
        execution.ensureActive();
        context.put(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution);
        var callbacks = execution.selectTools(new AgentToolRequest(request.message(), context));
        execution.ensureActive();
        var managedTools = new ManagedToolsAdvisor(callbacks, context, advisors -> validateChain(advisors, config));
        return prompt.toolContext(context)
            .advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution).advisors(managedTools));
    }

    /** Spring AI 可能在 call()/stream() 内部才自动注册 ToolAdvisor；在实际链首复核同一组合规则。 */
    private static void validateChain(List<Advisor> advisors, AgentClientConfig config) {
        AdvisorCompositionValidator.validateRequest(advisors, config.managedContext(), config.buildBudgetAdvisor(),
                config.answerHistory() != null, config.citedRagAdvisor(), config.managedMemoryAdvisor());
    }

    private static String applyMemoryConversationId(ChatClient.ChatClientRequestSpec prompt, AgentClientConfig config,
            AgentRequest request, AgentPreparationResult result) {
        boolean managedMemory = config.managedMemoryAdvisor() != null;
        boolean autoHistory = config.answerHistory() != null;
        if (managedMemory || autoHistory) {
            if (result.memoryConversationId() != null) {
                throw new IllegalArgumentException(
                        "prepare must not set memoryConversationId for managed conversations or automatic history");
            }
            if (!(prompt instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
                throw new IllegalArgumentException(
                        "unsupported ChatClient request implementation: " + prompt.getClass().getName());
            }
            if (nativeSpec.getAdvisorParams().containsKey(ChatMemory.CONVERSATION_ID)) {
                throw new IllegalArgumentException(
                        "configure must not set ChatMemory.CONVERSATION_ID for managed conversations or automatic history");
            }
            if (managedMemory) {
                String derivedId = AgentConversations.deriveStorageId(config.managedMemoryNamespace(),
                        request.metadata());
                prompt.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, derivedId));
                return derivedId;
            }
            return null;
        }
        String memory = result.memoryConversationId() != null ? result.memoryConversationId()
                : request.memoryConversationId();
        if (memory != null) {
            prompt.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, memory));
        }
        return null;
    }

    private static void validateFinalSpec(ChatClient.ChatClientRequestSpec prompt, AgentClientConfig config,
            String expectedManagedMemoryId) {
        if (!(prompt instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
            return;
        }
        AdvisorCompositionValidator.validateRequest(nativeSpec.getAdvisors(), config.managedContext(),
                config.buildBudgetAdvisor(), config.answerHistory() != null, config.citedRagAdvisor(),
                config.managedMemoryAdvisor());
        if (config.managedMemoryAdvisor() != null && !Objects.equals(expectedManagedMemoryId,
                nativeSpec.getAdvisorParams().get(ChatMemory.CONVERSATION_ID))) {
            throw new IllegalArgumentException("managed memory conversation id was modified");
        }
        if (config.answerHistory() != null && nativeSpec.getAdvisorParams().containsKey(ChatMemory.CONVERSATION_ID)) {
            throw new IllegalArgumentException("ChatMemory.CONVERSATION_ID is not allowed with automatic history");
        }
    }

    private static void prependHistory(ChatClient.ChatClientRequestSpec prompt, List<Message> historyMessages) {
        if (historyMessages == null || historyMessages.isEmpty()) {
            return;
        }
        if (!(prompt instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
            throw new IllegalArgumentException(
                    "unsupported ChatClient request implementation: " + prompt.getClass().getName());
        }
        var existing = new ArrayList<>(nativeSpec.getMessages());
        nativeSpec.getMessages().clear();
        nativeSpec.messages(historyMessages);
        if (!existing.isEmpty()) {
            nativeSpec.messages(existing);
        }
    }

    private static void apply(ChatClient.ChatClientRequestSpec prompt, AgentPreparationResult result,
            AgentClientConfig config) {
        if (!(prompt instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
            if (hasNativeSlots(result)) {
                throw new IllegalArgumentException(
                        "unsupported ChatClient request implementation: " + prompt.getClass().getName());
            }
            return;
        }
        if (result.system() != null || result.user() != null) {
            replaceMessages(nativeSpec, result.system(), result.user());
        }
        addAdvisors(nativeSpec, result, config);
        applyOptions(prompt, result.options());
    }

    private static boolean hasNativeSlots(AgentPreparationResult result) {
        return result.system() != null || result.user() != null || result.options() != null
                || !result.advisors().isEmpty();
    }

    private static void applyOptions(ChatClient.ChatClientRequestSpec prompt,
            org.springframework.ai.chat.prompt.ChatOptions options) {
        if (options == null) {
            return;
        }
        prompt.options(options.mutate());
    }

    private static void replaceMessages(DefaultChatClient.DefaultChatClientRequestSpec prompt, SystemMessage system,
            UserMessage user) {
        renderRetainedMessages(prompt, system, user);
        if (system != null) {
            prompt.getSystemParams().clear();
            prompt.getSystemMetadata().clear();
            prompt.system(spec -> spec.text(system.getText()).metadata(system.getMetadata()));
        }
        if (user != null) {
            prompt.getUserParams().clear();
            prompt.getUserMetadata().clear();
            prompt.getMedia().clear();
            prompt.user(spec -> spec.text(user.getText())
                .metadata(user.getMetadata())
                .media(user.getMedia().toArray(org.springframework.ai.content.Media[]::new)));
        }
    }

    private static void renderRetainedMessages(DefaultChatClient.DefaultChatClientRequestSpec prompt,
            SystemMessage system, UserMessage user) {
        // 准备消息已经是成品；仅对保留的基础槽渲染一次，避免再次解释准备文本中的花括号。
        var renderer = prompt.getTemplateRenderer();
        if (system == null && prompt.getSystemText() != null) {
            prompt.system(renderer.apply(prompt.getSystemText(), prompt.getSystemParams()));
        }
        if (user == null && prompt.getUserText() != null) {
            prompt.user(renderer.apply(prompt.getUserText(), prompt.getUserParams()));
        }
        prompt.templateRenderer(new org.springframework.ai.template.NoOpTemplateRenderer());
    }

    private static void addAdvisors(DefaultChatClient.DefaultChatClientRequestSpec prompt,
            AgentPreparationResult result, AgentClientConfig config) {
        // 先校验内置职责唯一性，再对普通自定义 Advisor 按实例去重。
        var all = new java.util.ArrayList<>(prompt.getAdvisors());
        all.addAll(result.advisors());
        AdvisorCompositionValidator.validateRequest(all, config.managedContext(), config.buildBudgetAdvisor(),
                config.answerHistory() != null, config.citedRagAdvisor(), config.managedMemoryAdvisor());
        Set<Advisor> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        prompt.getAdvisors().clear();
        for (var advisor : all) {
            if (seen.add(advisor)) {
                prompt.advisors(advisor);
            }
        }
    }

}
