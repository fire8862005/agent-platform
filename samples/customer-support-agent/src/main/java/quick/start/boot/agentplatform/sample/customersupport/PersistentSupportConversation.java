package quick.start.boot.agentplatform.sample.customersupport;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationSupport;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.rag.AgentRag;
import quick.start.boot.agentplatform.springai.rag.CitationVerifier;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import reactor.core.publisher.Flux;

/** 单路授权检索、持久多轮与 SSE 的最小组合；调用方先完成身份和会话归属校验。 */
public final class PersistentSupportConversation {

    static final String NAMESPACE = "customer-support";

    private final ConversationSupport.Scoped conversations;

    private final AgentClient policy;

    // 离线样例关闭心跳；业务应用可使用按配置装配的 AgentSseSupport。
    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));

    public PersistentSupportConversation(AgentClientFactory factory, ChatModel model, ConversationHistoryStore history,
            SupportKnowledge knowledge, ContextBudgetAdvisor budget) {
        Objects.requireNonNull(knowledge, "knowledge");
        conversations = ConversationSupport.scoped(history, NAMESPACE, 2);
        policy = Objects.requireNonNull(factory, "factory")
            .builder("support-persistent-policy", Objects.requireNonNull(model, "model"))
            .system("Explain the retrieved refund policy with source numbers. Never issue refunds.")
            .options(ToolCallingChatOptions.builder().maxTokens(CustomerSupportAgent.OUTPUT_TOKENS))
            .context(budget)
            .apply(AgentRag.grounded((caller, query) -> {
                var documents = knowledge.refundPolicies(caller);
                if (documents.isEmpty()) {
                    throw new IllegalStateException("no visible refund policy");
                }
                return documents;
            }, CustomerSupportAgent::source))
            .apply(conversations.history())
            .build();
    }

    AgentClient client() {
        return policy;
    }

    public CustomerSupportAgent.Reply answer(Key key, UUID turnId, String question) {
        return publicReply(policy.answer(conversations.request(key, turnId, question)));
    }

    public Flux<ServerSentEvent<Object>> answerStream(Key key, UUID turnId, String question) {
        return sse.adaptAnswer(policy.answerStream(conversations.request(key, turnId, question)),
                PersistentSupportConversation::publicReply);
    }

    /** 公开层无状态脱敏投影：仅基于已认可回答按首次引用顺序选择来源字段，不重新做策略校验。 */
    static CustomerSupportAgent.Reply publicReply(AgentClient.Answer answer) {
        var sources = CitationVerifier.referencedSources(answer)
            .stream()
            .map(source -> new CustomerSupportAgent.Source(source.sourceId(), (String) source.metadata().get("title")))
            .toList();
        return new CustomerSupportAgent.Reply(answer.answer(), sources);
    }

}
