package quick.start.boot.agentplatform.sample.customersupport;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationSupport;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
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

    private final ConversationSupport conversations;

    private final AgentClient policy;

    // 离线样例关闭心跳；业务应用可使用按配置装配的 AgentSseSupport。
    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));

    public PersistentSupportConversation(AgentClientFactory factory, ChatModel model, ConversationHistoryStore history,
            SupportKnowledge knowledge, ContextBudgetAdvisor budget) {
        conversations = new ConversationSupport(history, 2);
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
        var client = CustomerSupportAgent.client(model, budget,
                "Explain the retrieved refund policy with source numbers. Never issue refunds.");
        policy = factory
            .create(AgentDefinition.builder("support-persistent-policy", client.defaultAdvisors(rag).build()).build());
    }

    public CustomerSupportAgent.Reply answer(Key key, UUID turnId, String question) {
        return conversations.execute(key, turnId, question,
                snapshot -> reply(policy.answer(ConversationSupport.request(key, question, snapshot).build())),
                result -> Optional.of(result.answer()));
    }

    public Flux<ServerSentEvent<Object>> answerStream(Key key, UUID turnId, String question) {
        var stream = conversations.answerStream(key, turnId, question, builder -> policy.answerStream(builder.build()),
                result -> Optional.of(reply(result).answer()));
        return sse.adapt(stream, new PublicEvents());
    }

    private static CustomerSupportAgent.Reply reply(AgentClient.Answer answer) {
        var projection = CitationVerifier.project(answer,
                source -> new CustomerSupportAgent.Source(source.sourceId(), (String) source.metadata().get("title")));
        if (answer.evidenceStatus() == AnswerEvidenceStatus.BLOCKED || !projection.verification().isGrounded()) {
            throw new IllegalStateException("answer has missing or invalid citations");
        }
        return new CustomerSupportAgent.Reply(answer.answer(), projection.sources());
    }

    private static final class PublicEvents implements AgentSseEventMapper<Object> {

        private final DefaultAgentSseEventMapper defaults = new DefaultAgentSseEventMapper();

        @Override
        public ServerSentEvent<Object> map(AgentStreamEvent event) {
            var mapped = defaults.map(event);
            Object data = event instanceof AgentStreamEvent.Complete complete ? reply(complete.result())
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
