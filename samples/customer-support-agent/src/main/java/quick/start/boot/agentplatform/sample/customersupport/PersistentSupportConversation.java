package quick.start.boot.agentplatform.sample.customersupport;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationSupport;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.rag.CitationVerifier;
import quick.start.boot.agentplatform.springai.rag.CitedQueryAugmenter;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.DefaultAgentSseEventMapper;
import reactor.core.publisher.Flux;

/** 单路授权检索、持久多轮与 SSE 的最小组合；调用方先完成身份和会话归属校验。 */
public final class PersistentSupportConversation {

    static final String NAMESPACE = "customer-support";

    private static final PublicEvents PUBLIC_EVENTS = new PublicEvents();

    private final AgentClient policy;

    // 离线样例关闭心跳；业务应用可使用按配置装配的 AgentSseSupport。
    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));

    public PersistentSupportConversation(AgentClientFactory factory, ChatModel model, ConversationHistoryStore history,
            SupportKnowledge knowledge, ContextBudgetAdvisor budget) {
        var rag = RetrievalAugmentationAdvisor.builder().documentRetriever(query -> {
            var caller = AgentRequestContext.fromContext(query.context()).executionContext().metadata();
            var documents = knowledge.refundPolicies(caller);
            if (documents.isEmpty()) {
                throw new IllegalStateException("no visible refund policy");
            }
            return documents;
        })
            .queryAugmenter(CitedQueryAugmenter.builder().sourceMapper(CustomerSupportAgent::source).build())
            // 单路本地检索沿用 Agent 执行线程，避免离线入口创建无人关闭的 Advisor 线程池。
            .taskExecutor(Runnable::run)
            .scheduler(reactor.core.scheduler.Schedulers.immediate())
            .build();
        var nativeBuilder = ChatClient.builder(Objects.requireNonNull(model, "model"))
            .defaultSystem("Explain the retrieved refund policy with source numbers. Never issue refunds.")
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(CustomerSupportAgent.OUTPUT_TOKENS));
        policy = Objects.requireNonNull(factory, "factory")
            .builder("support-persistent-policy", nativeBuilder)
            .context(budget)
            .advisors(rag)
            .evidencePolicy(verifiedCitationPolicy())
            .apply(ConversationSupport.history(history, NAMESPACE, 2))
            .build();
    }

    AgentClient client() {
        return policy;
    }

    public CustomerSupportAgent.Reply answer(Key key, UUID turnId, String question) {
        return publicReply(policy.answer(request(key, turnId, question)));
    }

    public Flux<ServerSentEvent<Object>> answerStream(Key key, UUID turnId, String question) {
        return sse.adapt(policy.answerStream(request(key, turnId, question)), PUBLIC_EVENTS);
    }

    private static AgentRequest request(Key key, UUID turnId, String question) {
        Objects.requireNonNull(key, "key");
        if (!NAMESPACE.equals(key.namespace())) {
            throw new IllegalArgumentException("unexpected conversation namespace: " + key.namespace());
        }
        return AgentRequest.builder(question)
            .tenantId(key.tenant())
            .subjectId(key.subject())
            .conversationId(key.conversationId())
            .turnId(turnId)
            .build();
    }

    /** 构建期固定的引用校验策略；覆盖常规回答与 Advisor override 候选，校验失败直接抛异常阻断历史提交与成功终态。 */
    static EvidencePolicy verifiedCitationPolicy() {
        return new EvidencePolicy() {
            @Override
            public AgentClient.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
                return verifyGrounded(super.evaluate(answer, trace, executionId));
            }

            @Override
            public AgentClient.Answer evaluateOverride(AgentClient.Answer override, EvidenceTrace trace,
                    String executionId) {
                return verifyGrounded(Objects.requireNonNull(override, "override"));
            }

            private AgentClient.Answer verifyGrounded(AgentClient.Answer candidate) {
                if (candidate.evidenceStatus() == AnswerEvidenceStatus.BLOCKED
                        || !CitationVerifier.verify(candidate).isGrounded()) {
                    throw new IllegalStateException("answer has missing or invalid citations");
                }
                return candidate;
            }
        };
    }

    /** 公开层无状态脱敏投影：仅基于已认可回答按首次引用顺序选择来源字段，不重新做策略校验。 */
    static CustomerSupportAgent.Reply publicReply(AgentClient.Answer answer) {
        var sources = CitationVerifier.referencedSources(answer)
            .stream()
            .map(source -> new CustomerSupportAgent.Source(source.sourceId(), (String) source.metadata().get("title")))
            .toList();
        return new CustomerSupportAgent.Reply(answer.answer(), sources);
    }

    private static final class PublicEvents implements AgentSseEventMapper<Object> {

        private final DefaultAgentSseEventMapper defaults = new DefaultAgentSseEventMapper();

        @Override
        public ServerSentEvent<Object> map(AgentStreamEvent event) {
            var mapped = defaults.map(event);
            Object data = event instanceof AgentStreamEvent.Complete complete ? publicReply(complete.result())
                    : mapped.data();
            return ServerSentEvent.builder(data).event(mapped.event()).build();
        }

        @Override
        public ServerSentEvent<Object> mapError(Throwable error, String executionId) {
            var mapped = defaults.mapError(error, executionId);
            return ServerSentEvent.<Object>builder(mapped.data()).event(mapped.event()).build();
        }

    }

}
