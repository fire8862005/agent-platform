package com.example.onboarding;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationSupport;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.rag.AgentRag;
import quick.start.boot.agentplatform.springai.rag.CitationVerifier;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.DefaultAgentSseEventMapper;
import reactor.core.publisher.Flux;

/** G4 外部业务包持久 RAG 客服样例：仅按公开指南组合单构建链、文本预算、强制引用与持久作用域。 */
final class PersistentRagSupportService {

    static final String NAMESPACE = "external-support";

    private static final int OUTPUT_TOKENS = 128;

    private final ConversationSupport.Scoped conversations;

    private final AgentClient support;

    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));

    private final PublicEvents events = new PublicEvents();

    @FunctionalInterface
    interface PolicyLookup {

        List<Document> find(ExecutionMetadata caller, String query);

    }

    PersistentRagSupportService(AgentClientFactory factory, ChatModel model, ConversationHistoryStore store,
            PolicyLookup lookup) {
        this.conversations = ConversationSupport.scoped(store, NAMESPACE, 2);
        var budget = ContextBudgetAdvisor.textTokens(8192, OUTPUT_TOKENS, 128);
        this.support = factory.builder("external-support", model)
            .system("Explain refund policy strictly from numbered sources. Never issue refunds.")
            .options(ToolCallingChatOptions.builder().maxTokens(OUTPUT_TOKENS))
            .context(budget)
            .apply(AgentRag.grounded((caller, query) -> {
                var docs = lookup.find(caller, query);
                if (docs.isEmpty()) {
                    throw new IllegalStateException("no authorized policy");
                }
                return docs;
            }, PersistentRagSupportService::toSource))
            .apply(conversations.history())
            .build();
    }

    Reply answer(Key key, UUID turnId, String question) {
        return toReply(support.answer(conversations.request(key, turnId, question)));
    }

    Flux<ServerSentEvent<Object>> answerStream(Key key, UUID turnId, String question) {
        return sse.adapt(support.answerStream(conversations.request(key, turnId, question)), events);
    }

    private static RetrievalSource toSource(Document doc) {
        return new RetrievalSource("external-kb", doc.getId(), doc.getId(), doc.getId(), "external-kb", doc.getScore(),
                Map.of("title", String.valueOf(doc.getMetadata().getOrDefault("title", doc.getId()))),
                EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0L);
    }

    private static Reply toReply(AgentClient.Answer answer) {
        var sources = CitationVerifier.referencedSources(answer)
            .stream()
            .map(src -> new Source(src.sourceId(), String.valueOf(src.metadata().get("title"))))
            .toList();
        return new Reply(answer.answer(), sources);
    }

    record Reply(String answer, List<Source> sources) {
    }

    record Source(String id, String title) {
    }

    private static final class PublicEvents implements AgentSseEventMapper<Object> {

        private final DefaultAgentSseEventMapper defaults = new DefaultAgentSseEventMapper();

        @Override
        public ServerSentEvent<Object> map(AgentStreamEvent event) {
            var mapped = defaults.map(event);
            Object data = event instanceof AgentStreamEvent.Complete complete ? toReply(complete.result())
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
