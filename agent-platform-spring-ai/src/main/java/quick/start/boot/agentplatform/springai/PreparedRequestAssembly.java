package quick.start.boot.agentplatform.springai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
        request.configure(prompt);
        apply(prompt, result, config);
        request.appendImages(prompt);
        String memory = result.memoryConversationId() != null ? result.memoryConversationId()
                : request.memoryConversationId();
        if (memory != null) {
            prompt.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, memory));
        }
        prependHistory(prompt, historyMessages);
        if (prompt instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec) {
            AdvisorCompositionValidator.validate(nativeSpec.getAdvisors(), config.managedContext(),
                    config.answerHistory() != null);
        }
        execution.ensureActive();
        context.put(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution);
        var callbacks = execution.selectTools(new AgentToolRequest(request.message(), context));
        execution.ensureActive();
        return prompt.toolContext(context)
            .advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution)
                .advisors(new ManagedToolsAdvisor(callbacks, context)));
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
        AdvisorCompositionValidator.validate(all, config.managedContext(), config.answerHistory() != null);
        Set<Advisor> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        prompt.getAdvisors().clear();
        for (var advisor : all) {
            if (seen.add(advisor)) {
                prompt.advisors(advisor);
            }
        }
    }

}
