package quick.start.boot.agentplatform.springai;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Set;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.DefaultChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

/** Spring AI 的请求槽适配集中在这里，应用不需要了解内部组装顺序。 */
final class PreparedRequestAssembly {

    private PreparedRequestAssembly() {
    }

    static ChatClient.ChatClientRequestSpec assemble(AgentDefinition definition, AgentRequest request,
            AgentRequestContext execution) {
        var result = request.prepare(execution);
        var context = new LinkedHashMap<String, Object>(request.toolContext());
        if (context.containsKey(AgentRequestContext.ADVISOR_CONTEXT_KEY)) {
            throw new IllegalArgumentException("request context contains platform reserved key");
        }
        context.putAll(result.toolContext());
        var prompt = definition.client().prompt().user(request.message());
        request.configure(prompt);
        apply(prompt, result);
        String memory = result.memoryConversationId() != null ? result.memoryConversationId()
                : request.memoryConversationId();
        if (memory != null) {
            prompt.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, memory));
        }
        execution.ensureActive();
        context.put(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution);
        var callbacks = execution.selectTools(new AgentToolRequest(request.message(), context));
        execution.ensureActive();
        return prompt.toolContext(context)
            .advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution)
                .advisors(new ManagedToolsAdvisor(callbacks)));
    }

    private static void apply(ChatClient.ChatClientRequestSpec prompt, AgentPreparationResult result) {
        var system = result.system();
        var user = result.user();
        var options = result.options();
        if (!(prompt instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
            if (system == null && user == null && options == null && result.advisors().isEmpty()) {
                return;
            }
            throw new IllegalArgumentException(
                    "unsupported ChatClient request implementation: " + prompt.getClass().getName());
        }
        if (system != null || user != null) {
            replaceMessages(nativeSpec, system, user);
        }
        addAdvisors(nativeSpec, result);
        applyOptions(prompt, options);
    }

    private static void applyOptions(ChatClient.ChatClientRequestSpec prompt,
            org.springframework.ai.chat.prompt.ChatOptions options) {
        if (options == null) {
            return;
        }
        prompt.options(options);
        if (options.getClass().getName().equals("org.springframework.ai.openai.OpenAiChatOptions")) {
            OpenAiPreparationOptions.preserveStreamOptions(prompt, options);
        }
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
            AgentPreparationResult result) {
        // 包括 Client 默认 Advisor；按实例去重，不合并不同实例的同类策略。
        var all = new java.util.ArrayList<>(prompt.getAdvisors());
        all.addAll(result.advisors());
        Set<Advisor> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        prompt.getAdvisors().clear();
        for (var advisor : all) {
            if (seen.add(advisor)) {
                prompt.advisors(advisor);
            }
        }
    }

}
