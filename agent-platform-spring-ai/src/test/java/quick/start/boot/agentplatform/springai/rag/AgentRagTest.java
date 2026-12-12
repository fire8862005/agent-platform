package quick.start.boot.agentplatform.springai.rag;

import com.openai.models.chat.completions.ChatCompletion;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.DefaultChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeTypeUtils;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.postretrieval.document.DocumentPostProcessor;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentConversations;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.InMemoryAgentRegistry;
import quick.start.boot.agentplatform.springai.RetrievalEvidenceQueryAugmenter;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D3 / G2 行为测试：AgentRag 组合、不可变性、上下文保护、顺序、调度、工具多轮与严格引用边界。 */
class AgentRagTest {

    @Test
    void onlyEmptyRetrievalIsClassifiedAsNoDocuments() {
        var require = AgentRag.requireDocuments();
        var query = Query.builder().text("manual").build();
        var docs = List.of(new Document("public", "help", Map.of("private", "internal")));
        assertThat(require.process(query, docs)).containsExactlyElementsOf(docs);
        var source = AgentRag.source("manual", "public", docs.getFirst(), Map.of("title", "Guide"));
        assertThat(source.metadata()).containsOnlyKeys("title");
        assertThatThrownBy(() -> require.process(query, List.of()))
            .satisfies(error -> assertThat(AgentRag.isNoDocuments(new IllegalStateException(error))).isTrue());
        assertThat(AgentRag.isNoDocuments(new IllegalStateException(new SecurityException()))).isFalse();
    }

    private static AgentProperties properties() {
        var timeout = Duration.ofSeconds(5);
        return new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
    }

    private static AgentClientFactory factory() {
        var props = properties();
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), props,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, props);
    }

    private static RetrievalSource mapSource(Document doc) {
        return new RetrievalSource("kb", doc.getId(), doc.getId(), doc.getId(), "kb", doc.getScore(),
                Map.of("title", String.valueOf(doc.getMetadata().getOrDefault("title", doc.getId()))),
                EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0L);
    }

    private static ChatModel staticModel(String reply, List<String> capturedPrompts) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                if (capturedPrompts != null) {
                    capturedPrompts.add(prompt.getContents());
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
    }

    @Test
    void citedIsImmutableSupportsCompositionTerminalEmptyShortCircuitAndRejectsDoubleMapper() {
        var retrievedQueries = new CopyOnWriteArrayList<String>();
        var capturedPrompts = new CopyOnWriteArrayList<String>();
        var docA = Document.builder().id("a").text("Alpha rule").metadata(Map.of("title", "Alpha")).score(0.2).build();
        var docB = Document.builder().id("b").text("Beta rule").metadata(Map.of("title", "Beta")).score(0.9).build();

        var base = AgentRag.cited((caller, queryText) -> {
            retrievedQueries.add(queryText);
            return "empty".equals(caller.tenantId()) ? List.of() : List.of(docA, docB);
        }, AgentRagTest::mapSource);

        // Template with pre-configured sourceMapper must be rejected
        var withMapper = CitedQueryAugmenter.builder().sourceMapper(AgentRagTest::mapSource).build();
        assertThatIllegalArgumentException().isThrownBy(() -> base.withAugmenter(withMapper));

        var synonyms = SynonymQueryTransformer.builder().synonym("refund", "return_policy").build();
        DocumentPostProcessor rerankAndFilter = (query,
                docs) -> docs.stream().filter(d -> d.getScore() != null && d.getScore() >= 0.5).toList();
        DocumentPostProcessor rejectEmpty = (query, docs) -> {
            if (docs.isEmpty()) {
                throw new EmptyDocsException();
            }
            return docs;
        };
        var template = CitedQueryAugmenter.builder().instruction("Cite sources strictly as [1].").build();

        // Derive two independent configs from base; base itself must remain unmodified
        // (un-grounded, no transformers)
        var derivedGrounded = base.requireGrounded()
            .withQueryTransformers(List.of(synonyms))
            .withPostProcessors(List.of(rerankAndFilter, rejectEmpty))
            .withAugmenter(template)
            .requireGrounded(); // idempotent and cannot be cleared by later with...

        var plainClient = factory().builder("plain", staticModel("Answer without citation", capturedPrompts))
            .apply(base)
            .build();
        // Base is NOT grounded, so answer without citation succeeds
        assertThat(plainClient.answer(AgentRequest.builder("refund?").tenantId("t1").build()).answer())
            .isEqualTo("Answer without citation");
        assertThat(retrievedQueries).containsExactly("refund?");

        capturedPrompts.clear();
        retrievedQueries.clear();
        var groundedClient = factory().builder("grounded", staticModel("Beta applies [1][1].", capturedPrompts))
            .apply(derivedGrounded)
            .build();
        var answer = groundedClient.answer(AgentRequest.builder("refund?").tenantId("t1").subjectId("u1").build());
        assertThat(answer.answer()).isEqualTo("Beta applies [1][1].");
        // Retriever received synonym-expanded text; augmenter kept original user question
        // and renumbered surviving doc B as [1]
        assertThat(retrievedQueries).containsExactly("refund? return_policy");
        assertThat(capturedPrompts.getFirst()).contains("Cite sources strictly as [1].")
            .contains("[1]")
            .contains("Beta rule")
            .doesNotContain("Alpha rule")
            .endsWith("refund?");
        assertThat(CitationVerifier.referencedSources(answer)).extracting(RetrievalSource::sourceId)
            .containsExactly("b");

        // Terminal empty check short-circuits with zero model calls
        var emptyPrompts = new CopyOnWriteArrayList<String>();
        var emptyClient = factory().builder("grounded-empty", staticModel("never", emptyPrompts))
            .apply(derivedGrounded)
            .build();
        assertThatThrownBy(() -> emptyClient.answer(AgentRequest.builder("refund?").tenantId("empty").build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(EmptyDocsException.class);
        assertThat(emptyPrompts).isEmpty();
    }

    @Test
    void queryTransformersCannotDropReplaceOrMutateReservedExecutionContextAndDoNotPolluteOriginalQuery() {
        var retrieveCalls = new AtomicInteger();
        var base = AgentRag.cited((caller, q) -> {
            retrieveCalls.incrementAndGet();
            return List.of(new Document("d1", "doc", Map.of()));
        }, AgentRagTest::mapSource);

        // 1) Drops ADVISOR_CONTEXT_KEY
        QueryTransformer dropCtx = q -> Query.builder().text(q.text() + " x").context(Map.of()).build();
        var c1 = factory().builder("drop", staticModel("ok", null))
            .apply(base.withQueryTransformers(List.of(dropCtx)))
            .build();
        assertThatThrownBy(() -> c1.answer(AgentRequest.of("hi"))).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class);

        // 2) Replaces ADVISOR_CONTEXT_KEY with another AgentRequestContext
        var fakeCtx = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties(),
                ObservationRegistry.NOOP)
            .call(ctx -> ctx);
        QueryTransformer replaceCtx = q -> Query.builder()
            .text(q.text())
            .context(Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, fakeCtx))
            .build();
        var c2 = factory().builder("replace", staticModel("ok", null))
            .apply(base.withQueryTransformers(List.of(replaceCtx)))
            .build();
        assertThatThrownBy(() -> c2.answer(AgentRequest.of("hi"))).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class);

        // 3) Mutates query.context() in-place
        QueryTransformer mutateInPlace = q -> {
            q.context().put(AgentRequestContext.ADVISOR_CONTEXT_KEY, fakeCtx);
            return q;
        };
        var c3 = factory().builder("mutate", staticModel("ok", null))
            .apply(base.withQueryTransformers(List.of(mutateInPlace)))
            .build();
        assertThatThrownBy(() -> c3.answer(AgentRequest.of("hi"))).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class);

        assertThat(retrieveCalls).hasValue(0);

        // 4) Non-reserved mutation of defensive context/history does not leak to next
        // step
        var secondStepSawPoison = new AtomicReference<Boolean>();
        QueryTransformer mutatesCopy = q -> {
            q.context().put("poison", "bad");
            q.history().add(new UserMessage("injected"));
            return q.mutate().text(q.text() + " step1").build();
        };
        QueryTransformer inspectsNext = q -> {
            boolean leakedHistory = q.history().stream().anyMatch(m -> "injected".equals(m.getText()));
            secondStepSawPoison.set(q.context().containsKey("poison") || leakedHistory);
            return q.mutate().text(q.text() + " step2").build();
        };
        var seenText = new AtomicReference<String>();
        var c4 = factory().builder("clean-chain", staticModel("ok", null)).apply(AgentRag.cited((caller, text) -> {
            seenText.set(text);
            return List.of(new Document("d1", "doc", Map.of()));
        }, AgentRagTest::mapSource).withQueryTransformers(List.of(mutatesCopy, inspectsNext))).build();
        assertThat(c4.answer(AgentRequest.of("orig")).answer()).isEqualTo("ok");
        assertThat(secondStepSawPoison.get()).isFalse();
        assertThat(seenText.get()).isEqualTo("orig step1 step2");
    }

    @Test
    void concurrentCallersDoNotLeakIdentityOrEvidence() throws Exception {
        var client = factory().builder("concurrent", new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Reply [1]"))));
            }
        })
            .apply(AgentRag.grounded((caller,
                    q) -> List.of(Document.builder()
                        .id(caller.tenantId() + "-" + caller.subjectId())
                        .text("Secret for " + caller.subjectId())
                        .metadata(Map.of("title", caller.subjectId()))
                        .build()),
                    AgentRagTest::mapSource))
            .build();

        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                String tenant = "t" + (i % 3);
                String subject = "u" + i;
                tasks.add(() -> {
                    var answer = client.answer(AgentRequest.builder("q").tenantId(tenant).subjectId(subject).build());
                    var refs = CitationVerifier.referencedSources(answer);
                    assertThat(refs).singleElement()
                        .extracting(RetrievalSource::sourceId)
                        .isEqualTo(tenant + "-" + subject);
                    return subject;
                });
            }
            for (Future<String> future : pool.invokeAll(tasks)) {
                assertThat(future.get()).startsWith("u");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void groundedPolicyRejectsForgedOverrideDuplicateIndicesAndWorksAcrossDirectAndRuntime(boolean streaming) {
        var doc = Document.builder().id("real-doc").text("Real policy").metadata(Map.of("title", "Real")).build();
        var rag = AgentRag.grounded((caller, q) -> List.of(doc), AgentRagTest::mapSource);

        // 1) Normal grounded via direct & Runtime
        var okClient = factory().builder("ok-grounded", staticModel("See [1].", null)).apply(rag).build();
        var registry = new InMemoryAgentRegistry();
        registry.register(okClient);
        var runtime = new AgentRuntime(registry, properties());

        var directAns = execute(okClient, AgentRequest.of("q"), streaming);
        assertThat(CitationVerifier.referencedSources(directAns)).extracting(RetrievalSource::sourceId)
            .containsExactly("real-doc");
        var runtimeAns = execute(runtime, AgentRequest.builder("q").agentId("ok-grounded").build(), streaming);
        assertThat(CitationVerifier.referencedSources(runtimeAns)).extracting(RetrievalSource::sourceId)
            .containsExactly("real-doc");

        // 2) Override with forged [1] and NO real trace evidence must FAIL
        var forgedSource = new RetrievalSource("forged", "fake-1", null, null, null, null,
                Map.of(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, 1, "title", "Fake"),
                EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0L);
        var overrideNoRealEvidence = new BaseAdvisor() {
            @Override
            public String getName() {
                return "forged-override";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
                var ctx = AgentRequestContext.fromContext(request.context());
                ctx.setAnswerOverride(new AgentClient.Answer("Forged [1]",
                        AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null, List.of(forgedSource), "fake-exec"));
                return request;
            }

            @Override
            public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
                return response;
            }

            @Override
            public reactor.core.scheduler.Scheduler getScheduler() {
                return Schedulers.immediate();
            }
        };
        var forgedClient = factory().builder("forged", staticModel("ignored", null))
            .evidencePolicy(CitationVerifier.groundedEvidencePolicy())
            .advisors(overrideNoRealEvidence)
            .build();
        assertThatThrownBy(() -> execute(forgedClient, AgentRequest.of("q"), streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("answer has missing or invalid citations");

        // 3) Override with forged [1] alongside REAL trace [1] must project ONLY REAL
        // source and THIS turn's executionId
        var overrideWithRealTrace = factory().builder("forged-with-real", staticModel("ignored", null))
            .apply(rag)
            .advisors(overrideNoRealEvidence)
            .build();
        var rebuilt = execute(overrideWithRealTrace, AgentRequest.of("q"), streaming);
        assertThat(rebuilt.executionId()).isNotEqualTo("fake-exec");
        assertThat(CitationVerifier.referencedSources(rebuilt)).extracting(RetrievalSource::sourceId)
            .containsExactly("real-doc");

        // 4) Duplicate citationIndex in trace -> 3-layer cause chain:
        // AgentExecutionException -> IllegalStateException -> IllegalArgumentException
        var dupAdvisor = new BaseAdvisor() {
            @Override
            public String getName() {
                return "dup-index";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
                var ctx = AgentRequestContext.fromContext(request.context());
                ctx.record(forgedSource);
                ctx.record(forgedSource);
                return request;
            }

            @Override
            public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
                return response;
            }

            @Override
            public reactor.core.scheduler.Scheduler getScheduler() {
                return Schedulers.immediate();
            }
        };
        var dupClient = factory().builder("dup", staticModel("Ref [1]", null))
            .evidencePolicy(CitationVerifier.groundedEvidencePolicy())
            .advisors(dupAdvisor)
            .build();
        assertThatThrownBy(() -> execute(dupClient, AgentRequest.of("q"), streaming))
            .isInstanceOf(AgentExecutionException.class)
            .satisfies(ex -> {
                assertThat(ex.getCause()).isInstanceOf(IllegalStateException.class)
                    .hasMessage("answer has missing or invalid citations");
                assertThat(ex.getCause().getCause()).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("duplicate citationIndex: 1");
            });
    }

    @Test
    void enforcesMemoryBeforeRagCitedBeforeToolLoopSingleRetrievePerToolRoundAndNoExtraSchedulerHop() {
        // 1) Default Memory runs BEFORE CitedRag so saved user message does NOT contain
        // reference docs
        var memory = MessageWindowChatMemory.builder().build();
        var memAdvisor = MessageChatMemoryAdvisor.builder(memory).build();
        var rag = AgentRag.cited((caller, q) -> List.of(new Document("d1", "SECRET_REFERENCE_TEXT", Map.of())),
                AgentRagTest::mapSource);
        var client = factory().builder("mem-rag", staticModel("Answer [1]", null))
            .advisors(memAdvisor)
            .apply(rag)
            .build();
        client.answer(AgentRequest.builder("plain question").memoryConversationId("conv-clean").build());
        var stored = memory.get("conv-clean");
        assertThat(stored).hasSize(2);
        assertThat(stored.getFirst().getText()).isEqualTo("plain question").doesNotContain("SECRET_REFERENCE_TEXT");

        // 2) Memory order >= RAG order rejected at build time (same order and after)
        var memoryAtZero = MessageChatMemoryAdvisor.builder(memory).order(0).build();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("bad-mem-cited", staticModel("ok", null))
                .advisors(memoryAtZero)
                .apply(rag)
                .build())
            .withMessageContaining("MemoryAdvisor must precede");

        var nativeRagAtZero = RetrievalAugmentationAdvisor.builder()
            .documentRetriever(q -> List.of())
            .taskExecutor(Runnable::run)
            .scheduler(Schedulers.immediate())
            .build();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("bad-mem-native", staticModel("ok", null))
                .advisors(memoryAtZero, nativeRagAtZero)
                .build())
            .withMessageContaining("MemoryAdvisor must precede");

        // 3) Duplicate CitedRag or CitedRag + native RAG rejected
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("dup-cited", staticModel("ok", null)).apply(rag).apply(rag).build());
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("cited-and-native", staticModel("ok", null))
                .apply(rag)
                .advisors(nativeRagAtZero)
                .build());

        // 4) Dynamic removal or replacement of CitedRag rejected before calling model
        var dynModelCalls = new AtomicInteger();
        var dynClient = factory().builder("dyn-cited", new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                dynModelCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok [1]"))));
            }
        }).apply(rag).build();
        var removeReq = AgentRequest.builder("q").configure(spec -> {
            if (spec instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec) {
                nativeSpec.getAdvisors().clear();
            }
        }).build();
        assertThatThrownBy(() -> dynClient.answer(removeReq)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("CitedRagAdvisor must not be removed");
        var replacement = new CitedRagAdvisor(RetrievalAugmentationAdvisor.builder()
            .order(ToolCallingAdvisor.DEFAULT_ORDER - 1)
            .documentRetriever(q -> List.of())
            .taskExecutor(Runnable::run)
            .scheduler(Schedulers.immediate())
            .build());
        var replaceReq = AgentRequest.builder("q").configure(spec -> {
            if (spec instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec) {
                nativeSpec.getAdvisors().clear();
                nativeSpec.getAdvisors().add(replacement);
            }
        }).build();
        assertThatThrownBy(() -> dynClient.answer(replaceReq)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("CitedRagAdvisor must not be replaced");
        var plainClient = factory().builder("no-cited-build", staticModel("ok", null)).build();
        assertThatThrownBy(() -> plainClient
            .answer(AgentRequest.builder("q").configure(spec -> spec.advisors(replacement)).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("CitedRagAdvisor must be configured at build time");
        assertThat(dynModelCalls).hasValue(0);

        // 5) Real tool loop: CitedRag retrieves ONCE outside tool loop while budget runs
        // on EVERY round
        var retrieveCalls = new AtomicInteger();
        var budgetCalls = new AtomicInteger();
        var modelRound = new AtomicInteger();
        var tool = new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("ping").description("ping").inputSchema("{}").build();
            }

            @Override
            public String call(String input) {
                return "pong";
            }
        };
        ChatModel toolModel = prompt -> {
            if (modelRound.incrementAndGet() == 1) {
                var tc = new AssistantMessage.ToolCall("c1", "function", "ping", "{}");
                return new ChatResponse(
                        List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(tc)).build())));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("Final [1]"))));
        };
        var budget = ContextBudgetAdvisor.textTokens(4096, 128, 128)
            .withDecisionObserver(d -> budgetCalls.incrementAndGet());
        var toolClient = factory().builder("cited-tool", toolModel)
            .options(ToolCallingChatOptions.builder().maxTokens(128))
            .toolResolver(ignored -> List.of(tool))
            .context(budget)
            .apply(AgentRag.grounded((caller, q) -> {
                retrieveCalls.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AgentRagTest::mapSource))
            .build();
        assertThat(toolClient.answer(AgentRequest.of("go")).answer()).isEqualTo("Final [1]");
        assertThat(retrieveCalls).hasValue(1);
        assertThat(budgetCalls).hasValue(2);
        assertThat(modelRound).hasValue(2);

        // 6) Immediate scheduler check: upstream advisor thread == retrieve thread in
        // both sync & stream
        for (boolean stream : List.of(false, true)) {
            var upstreamThread = new AtomicReference<Thread>();
            var retrieveThread = new AtomicReference<Thread>();
            var probeAdvisor = new BaseAdvisor() {
                @Override
                public String getName() {
                    return "upstream-probe";
                }

                @Override
                public int getOrder() {
                    return ToolCallingAdvisor.DEFAULT_ORDER - 2;
                }

                @Override
                public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
                    upstreamThread.set(Thread.currentThread());
                    return request;
                }

                @Override
                public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
                    return response;
                }

                @Override
                public reactor.core.scheduler.Scheduler getScheduler() {
                    return Schedulers.immediate();
                }
            };
            var schedClient = factory().builder("sched-" + stream, staticModel("Ans [1]", null))
                .advisors(probeAdvisor)
                .apply(AgentRag.grounded((caller, q) -> {
                    retrieveThread.set(Thread.currentThread());
                    return List.of(new Document("d1", "doc", Map.of()));
                }, AgentRagTest::mapSource))
                .build();
            execute(schedClient, AgentRequest.of("q"), stream);
            assertThat(retrieveThread.get()).isSameAs(upstreamThread.get());
        }

        // 7) AgentRag.augmented uses order=0 and extracts caller metadata
        var augCaller = new AtomicReference<ExecutionMetadata>();
        var augClient = factory().builder("augmented", staticModel("ok", null))
            .apply(AgentRag.augmented((caller, q) -> {
                augCaller.set(caller);
                return List.of(new Document("d1", "aug-doc", Map.of()));
            }, new RetrievalEvidenceQueryAugmenter(ContextualQueryAugmenter.builder().build(),
                    AgentRagTest::mapSource)))
            .build();
        var augAns = augClient.answer(AgentRequest.builder("q").tenantId("t-aug").subjectId("u-aug").build());
        assertThat(augCaller.get().tenantId()).isEqualTo("t-aug");
        assertThat(augCaller.get().subjectId()).isEqualTo("u-aug");
        assertThat(augAns.evidence()).isNotEmpty();

        // 8) Dynamic Memory/RAG inversion via configure/prepare rejected before retrieve
        // or model call
        var invertedRetrieveCalls = new AtomicInteger();
        var invertedModelCalls = new AtomicInteger();
        var invertedClient = factory().builder("dyn-inv", new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                invertedModelCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok [1]"))));
            }
        }).apply(AgentRag.cited((caller, q) -> {
            invertedRetrieveCalls.incrementAndGet();
            return List.of(new Document("d1", "doc", Map.of()));
        }, AgentRagTest::mapSource)).build();
        var lateMem = MessageChatMemoryAdvisor.builder(memory).order(0).build();
        assertThatThrownBy(
                () -> invertedClient.answer(AgentRequest.builder("q").configure(s -> s.advisors(lateMem)).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("MemoryAdvisor must precede CitedRagAdvisor");
        assertThatThrownBy(() -> invertedClient.answer(AgentRequest.builder("q")
            .prepare((in, ctx) -> quick.start.boot.agentplatform.springai.AgentPreparationResult.builder()
                .advisors(List.of(lateMem))
                .build())
            .build())).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("MemoryAdvisor must precede CitedRagAdvisor");
        assertThat(invertedRetrieveCalls).hasValue(0);
        assertThat(invertedModelCalls).hasValue(0);

        // 9) Explicit custom ToolAdvisor at or before CitedRagAdvisor rejected
        var earlyTool = ToolCallingAdvisor.builder().advisorOrder(ToolCallingAdvisor.DEFAULT_ORDER - 1).build();
        assertThatIllegalArgumentException().isThrownBy(
                () -> factory().builder("early-tool", staticModel("ok", null)).advisors(earlyTool).apply(rag).build())
            .withMessage("CitedRagAdvisor must precede ToolAdvisor");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void autoRegisteredToolAdvisorOrderedAtOrBeforeCitedRagIsRejectedBeforeRetrievalToolOrModel(boolean streaming) {
        for (int toolOrder : new int[] { Integer.MIN_VALUE + 1, ToolCallingAdvisor.DEFAULT_ORDER - 2,
                ToolCallingAdvisor.DEFAULT_ORDER - 1 }) {
            var retrieveCalls = new AtomicInteger();
            var modelRound = new AtomicInteger();
            var toolCalls = new AtomicInteger();
            var nativeBuilder = ChatClient.builder(toolRoundModel(modelRound), ObservationRegistry.NOOP, null, null,
                    ToolCallingAdvisor.builder().advisorOrder(toolOrder));
            // 平台构建期看不到 Spring AI 在 call()/stream() 内部才插入的自动 ToolAdvisor，因此构建可以成功
            var client = factory().builder("auto-tool-early-" + toolOrder, nativeBuilder)
                .options(ToolCallingChatOptions.builder().maxTokens(128))
                .toolResolver(ignored -> List.of(pingTool(toolCalls)))
                .apply(AgentRag.grounded((caller, q) -> {
                    retrieveCalls.incrementAndGet();
                    return List.of(new Document("d1", "Tool doc", Map.of()));
                }, AgentRagTest::mapSource))
                .build();

            assertThatThrownBy(() -> execute(client, AgentRequest.of("go"), streaming))
                .isInstanceOf(AgentExecutionException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasRootCauseMessage("CitedRagAdvisor must precede ToolAdvisor");
            assertThat(retrieveCalls).hasValue(0);
            assertThat(modelRound).hasValue(0);
            assertThat(toolCalls).hasValue(0);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void autoRegisteredToolAdvisorOrderedAfterCitedRagRetrievesOnceAcrossRealToolRound(boolean streaming) {
        var retrieveCalls = new AtomicInteger();
        var modelRound = new AtomicInteger();
        var toolCalls = new AtomicInteger();
        var nativeBuilder = ChatClient.builder(toolRoundModel(modelRound), ObservationRegistry.NOOP, null, null,
                ToolCallingAdvisor.builder().advisorOrder(ToolCallingAdvisor.DEFAULT_ORDER + 50));
        var client = factory().builder("auto-tool-late", nativeBuilder)
            .toolResolver(ignored -> List.of(pingTool(toolCalls)))
            .apply(AgentRag.grounded((caller, q) -> {
                retrieveCalls.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AgentRagTest::mapSource))
            .build();

        var answer = execute(client, AgentRequest.of("go"), streaming);
        assertThat(answer.answer()).isEqualTo("Final [1]");
        assertThat(CitationVerifier.referencedSources(answer)).extracting(RetrievalSource::sourceId)
            .containsExactly("d1");
        assertThat(retrieveCalls).hasValue(1);
        assertThat(toolCalls).hasValue(1);
        assertThat(modelRound).hasValue(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void defaultAutoToolAdvisorRetrievesOnceAcrossRealToolRound(boolean streaming) {
        var retrieveCalls = new AtomicInteger();
        var modelRound = new AtomicInteger();
        var toolCalls = new AtomicInteger();
        var client = factory().builder("auto-tool-default", toolRoundModel(modelRound))
            .toolResolver(ignored -> List.of(pingTool(toolCalls)))
            .apply(AgentRag.grounded((caller, q) -> {
                retrieveCalls.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AgentRagTest::mapSource))
            .build();

        var answer = execute(client, AgentRequest.of("go"), streaming);
        assertThat(answer.answer()).isEqualTo("Final [1]");
        assertThat(retrieveCalls).hasValue(1);
        assertThat(toolCalls).hasValue(1);
        assertThat(modelRound).hasValue(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void explicitToolAdvisorAndManagedContextPathsRetrieveOnceAcrossRealToolRound(boolean streaming) {
        for (String path : List.of("explicit-tool", "managed-context")) {
            var retrieveCalls = new AtomicInteger();
            var modelRound = new AtomicInteger();
            var toolCalls = new AtomicInteger();
            var builder = factory().builder("tool-path-" + path, toolRoundModel(modelRound))
                .options(ToolCallingChatOptions.builder().maxTokens(128))
                .toolResolver(ignored -> List.of(pingTool(toolCalls)));
            if ("explicit-tool".equals(path)) {
                builder
                    .advisors(ToolCallingAdvisor.builder().advisorOrder(ToolCallingAdvisor.DEFAULT_ORDER + 50).build());
            }
            else {
                builder.context(ContextBudgetAdvisor.textTokens(4096, 128, 128));
            }
            var client = builder.apply(AgentRag.grounded((caller, q) -> {
                retrieveCalls.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AgentRagTest::mapSource)).build();

            var answer = execute(client, AgentRequest.of("go"), streaming);
            assertThat(answer.answer()).as(path).isEqualTo("Final [1]");
            assertThat(retrieveCalls).as(path).hasValue(1);
            assertThat(toolCalls).as(path).hasValue(1);
            assertThat(modelRound).as(path).hasValue(2);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void followUpAfterStreamIsolatesProviderMetadataOnlyForRewriting(boolean streaming) {
        var conversations = new AgentConversations("review", MessageWindowChatMemory.builder().build());
        var key = new AgentConversations.Key("tenant", "subject", "follow-up");
        var reason = ChatCompletion.Choice.FinishReason.STOP.value();
        var hashes = new AtomicInteger();
        var retrievalHashes = new AtomicInteger(-1);
        var annotation = new Object() {
            @Override
            public int hashCode() {
                hashes.incrementAndGet();
                return super.hashCode();
            }
        };
        var reply = AssistantMessage.builder()
            .content("first reply [1]")
            .properties(Map.of("id", "response-1", "finishReason", reason, "annotations", List.of(annotation)))
            .build();
        var seen = new AtomicReference<Message>();
        var promptHistory = new AtomicReference<Message>();
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                prompt.getInstructions()
                    .stream()
                    .filter(AssistantMessage.class::isInstance)
                    .findFirst()
                    .ifPresent(promptHistory::set);
                return new ChatResponse(List.of(new Generation(reply)));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
        var rag = AgentRag.cited((caller, q) -> List.of(new Document("d", "text", Map.of())), AgentRagTest::mapSource)
            .withQueryTransformers(List.of(q -> {
                q.history().stream().filter(AssistantMessage.class::isInstance).findFirst().ifPresent(seen::set);
                hashes.set(0);
                return q;
            }))
            .withPostProcessors(List.of((q, docs) -> {
                if (seen.get() != null) {
                    retrievalHashes.set(hashes.get());
                }
                return docs;
            }));
        var client = factory().builder("follow-up", model).apply(conversations.memory()).apply(rag).build();
        execute(client, conversations.request(key, "first"), true);
        var saved = conversations.history(key).getLast();
        assertThat(saved.getMetadata()).containsEntry("finishReason", reason);
        assertThat(execute(client, conversations.request(key, "second"), streaming).answer())
            .isEqualTo(reply.getText());
        assertThat(retrievalHashes).as("retrieval must not hash opaque provider metadata").hasValue(0);
        assertThat(seen.get().getText()).isEqualTo(reply.getText());
        assertThat(seen.get().getMetadata()).containsEntry("id", "response-1")
            .doesNotContainKeys("finishReason", "annotations");
        for (var original : List.of(saved, promptHistory.get())) {
            assertThat(original.getMetadata()).containsEntry("finishReason", reason)
                .containsEntry("annotations", List.of(annotation));
        }
    }

    /**
     * R4: 查询变换器原地修改 history 消息元数据、媒体或嵌套集合不得污染后续变换器、后处理器、模型 Prompt、ChatMemory
     * 及后续轮次，同时保留原始消息类型与语义。
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void queryTransformerMutationOfHistoryMessagesDoesNotPollutePipelineMemoryOrLaterTurns(boolean streaming) {
        for (boolean mutate : new boolean[] { false, true }) {
            var conversations = new AgentConversations("review", MessageWindowChatMemory.builder().build());
            var key = new AgentConversations.Key("tenant", "subject", "conv-" + mutate + "-" + streaming);
            var seen = new ConcurrentHashMap<String, Boolean>();
            var retrievedQueries = new CopyOnWriteArrayList<String>();
            ChatModel model = new ChatModel() {
                @Override
                public ChatResponse call(Prompt prompt) {
                    seen.put("model", hasProbeMark(prompt.getInstructions()));
                    return new ChatResponse(List.of(new Generation(new AssistantMessage("ok [1]"))));
                }

                @Override
                public Flux<ChatResponse> stream(Prompt prompt) {
                    return Flux.defer(() -> Flux.just(call(prompt)));
                }
            };
            var rag = AgentRag.cited((caller, q) -> {
                retrievedQueries.add(q);
                return List.of(new Document("doc", "text", Map.of()));
            }, AgentRagTest::mapSource).withQueryTransformers(List.of(q -> {
                if (mutate && "second".equals(q.text())) {
                    q.history().getFirst().getMetadata().put("probe-mark", "changed");
                }
                return q.mutate().text(q.text() + " rewritten").build();
            }, q -> {
                seen.put("next", hasProbeMark(q.history()));
                return q;
            })).withPostProcessors(List.of((q, d) -> {
                seen.put("post", hasProbeMark(q.history()));
                return d;
            }));
            var client = factory().builder("history-iso-" + mutate + "-" + streaming, model)
                .apply(conversations.memory())
                .apply(rag)
                .build();

            for (String turn : List.of("first", "second", "third")) {
                var answer = execute(client, conversations.request(key, turn), streaming);
                assertThat(answer.answer()).isEqualTo("ok [1]");
                assertThat(seen).as("turn=%s mutate=%s streaming=%s", turn, mutate, streaming)
                    .containsEntry("next", false)
                    .containsEntry("post", false)
                    .containsEntry("model", false);
                assertThat(hasProbeMark(conversations.history(key)))
                    .as("memory turn=%s mutate=%s streaming=%s", turn, mutate, streaming)
                    .isFalse();
            }
            assertThat(retrievedQueries).containsExactly("first rewritten", "second rewritten", "third rewritten");
        }
    }

    /**
     * R4: 隔离复制保留 UserMessage(含 Media)、AssistantMessage(含 ToolCall)、SystemMessage 和
     * ToolResponseMessage 类型与内容，且隔离嵌套可变内容。
     */
    @Test
    void queryTransformerIsolationPreservesAllMessageTypesMediaToolMessagesAndIsolatesNestedMutations() {
        byte[] imageBytes = new byte[] { 1, 2, 3, 4 };
        var userMedia = Media.builder().mimeType(MimeTypeUtils.IMAGE_PNG).data(imageBytes).name("img.png").build();
        var nestedList = new ArrayList<>(List.of("orig-tag"));
        var nestedSet = new java.util.LinkedHashSet<>(List.of("orig-flag"));
        var nestedMap = new java.util.LinkedHashMap<String, Object>();
        nestedMap.put("k", "orig-v");
        nestedMap.put("raw", new byte[] { 7, 8 });
        var userHistory = UserMessage.builder()
            .text("prior user")
            .media(userMedia)
            .metadata(Map.of("tags", nestedList, "flags", nestedSet, "nested", nestedMap))
            .build();
        var toolCall = new AssistantMessage.ToolCall("tc-1", "function", "lookup", "{\"id\":1}");
        var assistantHistory = AssistantMessage.builder()
            .content("calling tool")
            .toolCalls(new ArrayList<>(List.of(toolCall)))
            .properties(Map.of("role-note", "a"))
            .build();
        var toolResponse = new ToolResponseMessage.ToolResponse("tc-1", "lookup", "{\"ok\":true}");
        var toolHistory = ToolResponseMessage.builder()
            .responses(new ArrayList<>(List.of(toolResponse)))
            .metadata(Map.of("tool-meta", "t"))
            .build();
        var sysHistory = SystemMessage.builder().text("prior sys").metadata(Map.of("sys-meta", "s")).build();

        var step2SawTypes = new CopyOnWriteArrayList<Class<?>>();
        var step2SawMediaBytes = new AtomicReference<byte[]>();
        var step2SawTags = new AtomicReference<Object>();
        var step2SawToolCalls = new AtomicReference<List<AssistantMessage.ToolCall>>();
        var step2SawToolResponses = new AtomicReference<List<ToolResponseMessage.ToolResponse>>();
        var capturedPrompt = new AtomicReference<Prompt>();

        ChatModel model = prompt -> {
            capturedPrompt.set(prompt);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("done [1]"))));
        };

        var rag = AgentRag.cited((caller, q) -> List.of(new Document("d1", "ref", Map.of())), AgentRagTest::mapSource)
            .withQueryTransformers(List.of(q -> {
                for (Message m : q.history()) {
                    m.getMetadata().put("probe-mark", "mutated");
                    if (m.getMetadata().get("tags") instanceof List<?> tags) {
                        @SuppressWarnings("unchecked")
                        var mutableTags = (List<Object>) tags;
                        mutableTags.add("injected-tag");
                    }
                    if (m.getMetadata().get("flags") instanceof java.util.Set<?> flags) {
                        @SuppressWarnings("unchecked")
                        var mutableFlags = (java.util.Set<Object>) flags;
                        mutableFlags.add("injected-flag");
                    }
                    if (m.getMetadata().get("nested") instanceof Map<?, ?> nested) {
                        @SuppressWarnings("unchecked")
                        var mutableNested = (Map<Object, Object>) nested;
                        mutableNested.put("k", "mutated");
                        if (mutableNested.get("raw") instanceof byte[] raw) {
                            raw[0] = 42;
                        }
                    }
                    if (m instanceof UserMessage u && !u.getMedia().isEmpty()) {
                        byte[] bytes = u.getMedia().getFirst().getDataAsByteArray();
                        bytes[0] = 99;
                        u.getMedia().clear();
                    }
                }
                return q.mutate().text(q.text() + " clean").build();
            }, q -> {
                for (Message m : q.history()) {
                    step2SawTypes.add(m.getClass());
                    if (m instanceof UserMessage u && "prior user".equals(u.getText())) {
                        step2SawTags.set(u.getMetadata().get("tags"));
                        if (!u.getMedia().isEmpty()) {
                            step2SawMediaBytes.set(u.getMedia().getFirst().getDataAsByteArray());
                        }
                    }
                    if (m instanceof AssistantMessage a) {
                        step2SawToolCalls.set(a.getToolCalls());
                    }
                    if (m instanceof ToolResponseMessage t) {
                        step2SawToolResponses.set(t.getResponses());
                    }
                }
                assertThat(hasProbeMark(q.history())).isFalse();
                return q;
            }));

        var client = factory().builder("rich-history-iso", model).apply(rag).build();
        var req = AgentRequest.builder("current")
            .configure(spec -> spec.messages(sysHistory, userHistory, assistantHistory, toolHistory))
            .build();
        assertThat(client.answer(req).answer()).isEqualTo("done [1]");

        assertThat(step2SawTypes).contains(SystemMessage.class, UserMessage.class, AssistantMessage.class,
                ToolResponseMessage.class);
        assertThat(step2SawMediaBytes.get()).containsExactly(1, 2, 3, 4);
        assertThat(imageBytes).containsExactly(1, 2, 3, 4);
        assertThat(step2SawTags.get()).isEqualTo(List.of("orig-tag"));
        assertThat(nestedList).containsExactly("orig-tag");
        assertThat(nestedSet).containsExactly("orig-flag");
        assertThat(nestedMap.get("k")).isEqualTo("orig-v");
        assertThat((byte[]) nestedMap.get("raw")).containsExactly(7, 8);
        assertThat(step2SawToolCalls.get()).containsExactly(toolCall);
        assertThat(step2SawToolResponses.get()).containsExactly(toolResponse);
        assertThat(hasProbeMark(capturedPrompt.get().getInstructions())).isFalse();
        assertThat(userHistory.getMedia()).hasSize(1);
    }

    /** Round 3 P1: 数组（含基本类型/对象/嵌套数组）、context 参数隔离及嵌套 Map 键类型/数量完整保留（阻塞与流式）。 */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void queryTransformerIsolatesArraysContextParamsAndPreservesNestedMapKeyTypes(boolean streaming) {
        for (boolean mutate : new boolean[] { false, true }) {
            var conversations = new AgentConversations("probe", MessageWindowChatMemory.builder().build());
            var key = new AgentConversations.Key("tenant", "subject", "iso-arr-" + mutate + "-" + streaming);
            var seen = new ConcurrentHashMap<String, String>();
            ChatModel model = new ChatModel() {
                @Override
                public ChatResponse call(Prompt prompt) {
                    seen.put("model", summarizeArrayAndKeyState(prompt.getInstructions()));
                    return new ChatResponse(List.of(new Generation(new AssistantMessage("ok [1]"))));
                }

                @Override
                public Flux<ChatResponse> stream(Prompt prompt) {
                    return Flux.defer(() -> Flux.just(call(prompt)));
                }
            };
            var rag = AgentRag
                .cited((caller, q) -> List.of(new Document("doc", "text", Map.of())), AgentRagTest::mapSource)
                .withQueryTransformers(List.of(q -> {
                    if (mutate && "second".equals(q.text())) {
                        var m = q.history().getFirst().getMetadata();
                        ((String[]) m.get("tags"))[0] = "MOD";
                        ((int[]) m.get("scores"))[0] = 99;
                        ((String[][]) m.get("matrix"))[0][0] = "MOD";
                        ((String[]) q.context().get("labels"))[0] = "MOD";
                    }
                    return q;
                }, q -> {
                    seen.put("next", summarizeArrayAndKeyState(q.history()));
                    return q;
                }))
                .withPostProcessors(List.of((q, d) -> {
                    seen.put("post", summarizeArrayAndKeyState(q.history()));
                    return d;
                }));
            var client = factory().builder("iso-arr-" + mutate + "-" + streaming, model)
                .apply(conversations.memory())
                .apply(rag)
                .build();
            var labels = new String[] { "ok" };
            for (String turn : List.of("first", "second", "third")) {
                var req = conversations.requestBuilder(key, turn)
                    .configure(s -> s.advisors(a -> a.param("labels", labels)))
                    .build();
                assertThat(execute(client, req, streaming).answer()).isEqualTo("ok [1]");
                if ("first".equals(turn)) {
                    var meta = conversations.history(key).getFirst().getMetadata();
                    meta.put("tags", new String[] { "ok" });
                    meta.put("scores", new int[] { 1 });
                    meta.put("matrix", new String[][] { { "m0" } });
                    var byId = new java.util.LinkedHashMap<Object, String>();
                    byId.put(1, "int");
                    byId.put("1", "str");
                    meta.put("byId", byId);
                }
                else {
                    String expected = "ok:1:m0:2:int:str";
                    assertThat(seen).as("turn=%s mutate=%s streaming=%s", turn, mutate, streaming)
                        .containsEntry("next", expected)
                        .containsEntry("post", expected)
                        .containsEntry("model", expected);
                }
                assertThat(summarizeArrayAndKeyState(conversations.history(key))).isEqualTo("ok:1:m0:2:int:str");
                assertThat(labels).containsExactly("ok");
            }
        }
    }

    /**
     * Round 3 P1: 循环引用容器/对象数组 fail-fast 不栈溢出，共享非循环 DAG 正常深隔离，不支持的可变对象/含可变成员记录在变换器前明确拒绝。
     */
    @Test
    void queryTransformerRejectsCyclicContainersAndUnsupportedMutablesWhileIsolatingSharedDagAndImmutableRecords() {
        // 1) 循环引用 List / Map / Object[] 在进入变换器前明确 fail-fast（避免进入 Spring AI Query.hashCode
        // 栈溢出）
        var transformerRan = new AtomicInteger();
        var strictRag = AgentRag
            .cited((caller, q) -> List.of(new Document("d1", "doc", Map.of())), AgentRagTest::mapSource)
            .withQueryTransformers(List.of(q -> {
                transformerRan.incrementAndGet();
                return q;
            }));
        var strictClient = factory().builder("strict-iso", staticModel("ok [1]", null)).apply(strictRag).build();

        var cyclicList = new ArrayList<Object>();
        cyclicList.add(cyclicList);
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("cl", cyclicList))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("cyclic reference is not supported in query transformer isolation");

        var cyclicArray = new Object[1];
        cyclicArray[0] = cyclicArray;
        var cyclicArrayMsg = UserMessage.builder().text("prior").metadata(Map.of("ca", cyclicArray)).build();
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.messages(cyclicArrayMsg)).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("cyclic reference is not supported in query transformer isolation");

        var cyclicMap = new java.util.LinkedHashMap<Object, Object>();
        cyclicMap.put("self", cyclicMap);
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("cm", cyclicMap))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("cyclic reference is not supported in query transformer isolation");

        // 2) 不支持的任意可变对象、自定义 public record 与语义特殊包装容器均在进入变换器前明确拒绝，不静默共享
        var mutableParam = new StringBuilder("secret");
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("buf", mutableParam))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("unsupported value type in query transformer isolation: java.lang.StringBuilder");

        var mutableHistory = UserMessage.builder().text("hi").metadata(Map.of("cnt", new AtomicInteger(1))).build();
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.messages(mutableHistory)).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage(
                    "unsupported value type in query transformer isolation: java.util.concurrent.atomic.AtomicInteger");

        var mutableRecord = new MutableRecordHolder(new String[] { "a" });
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("rec", mutableRecord))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage(
                    "unsupported value type in query transformer isolation: " + MutableRecordHolder.class.getName());

        var customRecord = new ImmutableKeyRecord("tenant-a", 42);
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("key", customRecord))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage(
                    "unsupported value type in query transformer isolation: " + ImmutableKeyRecord.class.getName());

        var customUserMessage = new UserMessage("sub") {
        };
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.messages(customUserMessage)).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage(
                    "unsupported value type in query transformer isolation: " + customUserMessage.getClass().getName());

        var nestedReply = AssistantMessage.builder()
            .content("nested")
            .properties(Map.of("value", new Object()))
            .build();
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("nested", nestedReply))).build()))
            .hasRootCauseMessage("unsupported value type in query transformer isolation: java.lang.Object");

        var badMediaSubclass = new Media(MimeTypeUtils.TEXT_PLAIN, java.net.URI.create("https://example.com/x.txt")) {
        };
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("m", badMediaSubclass))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage(
                    "unsupported value type in query transformer isolation: " + badMediaSubclass.getClass().getName());

        var badMimeType = new org.springframework.util.MimeType("text", "plain") {
        };
        var badMimeMedia = Media.builder().mimeType(badMimeType).data("ok").build();
        assertThatThrownBy(() -> strictClient
            .answer(AgentRequest.builder("go").configure(s -> s.advisors(a -> a.param("m", badMimeMedia))).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage(
                    "unsupported value type in query transformer isolation: " + badMimeType.getClass().getName());
        assertThat(transformerRan).hasValue(0);

        // 3) 非循环共享 DAG
        // 在单步变换内线性复用隔离副本，与原始对象及后续变换器完全隔离；封闭标量（Instant/Optional/Media）正常放行
        var sharedArray = new String[] { "shared", null };
        var sharedByteMedia = Media.builder()
            .id("m1")
            .name("pic.png")
            .mimeType(MimeTypeUtils.IMAGE_PNG)
            .data(new byte[] { 1, 2 })
            .build();
        var uriMedia = Media.builder()
            .mimeType(MimeTypeUtils.TEXT_PLAIN)
            .data(java.net.URI.create("https://example.com/a.txt"))
            .build();
        var ts = java.time.Instant.parse("2026-12-12T00:00:00Z");
        var step2Saw = new AtomicReference<String>();
        var dagClient = factory().builder("dag-iso", staticModel("ok [1]", null))
            .apply(AgentRag.cited((caller, q) -> List.of(new Document("d1", "doc", Map.of())), AgentRagTest::mapSource)
                .withQueryTransformers(List.of(q -> {
                    String[] copyA = (String[]) q.context().get("a");
                    String[] copyB = (String[]) q.context().get("b");
                    assertThat(copyA).isSameAs(copyB).isNotSameAs(sharedArray);
                    assertThat(copyA).containsExactly("shared", null);
                    copyA[0] = "MOD-A";
                    Media m1 = (Media) q.context().get("m1");
                    Media m2 = (Media) q.context().get("m2");
                    assertThat(m1).isSameAs(m2).isNotSameAs(sharedByteMedia);
                    assertThat(m1.getId()).isEqualTo("m1");
                    assertThat(m1.getName()).isEqualTo("pic.png");
                    assertThat(q.context().get("uriMedia")).isSameAs(uriMedia);
                    assertThat(q.context().get("ts")).isEqualTo(ts);
                    assertThat(q.context().get("opt")).isEqualTo(java.util.Optional.of("v"));
                    return q;
                }, q -> {
                    step2Saw.set(((String[]) q.context().get("a"))[0]);
                    return q;
                })))
            .build();
        assertThat(dagClient
            .answer(AgentRequest.builder("go")
                .configure(s -> s.advisors(a -> a.param("a", sharedArray)
                    .param("b", sharedArray)
                    .param("m1", sharedByteMedia)
                    .param("m2", sharedByteMedia)
                    .param("uriMedia", uriMedia)
                    .param("ts", ts)
                    .param("opt", java.util.Optional.of("v"))))
                .build())
            .answer()).isEqualTo("ok [1]");
        assertThat(step2Saw).hasValue("shared");
        assertThat(sharedArray).containsExactly("shared", null);
    }

    public record ImmutableKeyRecord(String tenant, int rank) {

    }

    public record MutableRecordHolder(String[] items) {

    }

    /** Round 4 R1/R2/R3: 拒绝可变枚举/自定义记录/语义特殊集合/不兼容数组，DAG 线性复用副本不指数放大（阻塞与流式）。 */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void queryTransformerRejectsNonStandardValuesPreservesLinearDagAndIsolatesAcrossTransformers(boolean streaming) {
        var identityMap = new java.util.IdentityHashMap<String, String>();
        identityMap.put(new String("k"), "one");
        identityMap.put(new String("k"), "two");
        var caseInsensitiveMap = new java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        caseInsensitiveMap.put("Foo", "yes");
        var unmodifiableCaseMap = java.util.Collections.unmodifiableMap(caseInsensitiveMap);
        var caseInsensitiveSet = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        caseInsensitiveSet.add("Foo");
        var linkedListArray = new java.util.LinkedList[] { new java.util.LinkedList<>(List.of("ok")) };

        // 1) R1 + R2: 可变枚举、含可变枚举的 public record、IdentityHashMap、自定义比较器
        // TreeMap/TreeSet、unmodifiable 包装、LinkedList[] 均明确以 IllegalStateException
        // 拒绝，且零变换器/模型调用
        var unsupportedValues = new java.util.LinkedHashMap<String, Object>();
        unsupportedValues.put("mutableEnum", MutableBusinessEnum.DEFAULT);
        unsupportedValues.put("recordWithEnum", new MutableEnumWrapper(MutableBusinessEnum.DEFAULT));
        unsupportedValues.put("identityMap", identityMap);
        unsupportedValues.put("caseTreeMap", caseInsensitiveMap);
        unsupportedValues.put("unmodifiableCaseMap", unmodifiableCaseMap);
        unsupportedValues.put("caseTreeSet", caseInsensitiveSet);
        unsupportedValues.put("linkedListArray", linkedListArray);
        for (var entry : unsupportedValues.entrySet()) {
            MutableBusinessEnum.DEFAULT.label = "ok";
            var transformerRan = new AtomicInteger();
            var modelRan = new AtomicInteger();
            ChatModel model = new ChatModel() {
                @Override
                public ChatResponse call(Prompt prompt) {
                    modelRan.incrementAndGet();
                    return new ChatResponse(List.of(new Generation(new AssistantMessage("ok [1]"))));
                }

                @Override
                public Flux<ChatResponse> stream(Prompt prompt) {
                    return Flux.defer(() -> Flux.just(call(prompt)));
                }
            };
            var rag = AgentRag
                .cited((caller, q) -> List.of(new Document("d1", "doc", Map.of())), AgentRagTest::mapSource)
                .withQueryTransformers(List.of(q -> {
                    transformerRan.incrementAndGet();
                    return q;
                }));
            var client = factory().builder("r4-reject-" + entry.getKey() + "-" + streaming, model).apply(rag).build();
            var req = AgentRequest.builder("hello")
                .configure(s -> s.advisors(a -> a.param("value", entry.getValue())))
                .build();
            assertThatThrownBy(() -> execute(client, req, streaming))
                .as("case=%s streaming=%s", entry.getKey(), streaming)
                .isInstanceOf(AgentExecutionException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("unsupported value type in query transformer isolation: "
                        + (entry.getValue() instanceof java.util.LinkedList[] ? java.util.LinkedList.class.getName()
                                : entry.getValue().getClass().getName()));
            assertThat(transformerRan).as(entry.getKey()).hasValue(0);
            assertThat(modelRan).as(entry.getKey()).hasValue(0);
            assertThat(MutableBusinessEnum.DEFAULT.label).isEqualTo("ok");
        }

        // 2) R3: 11 个共享数组构成的深度 10 二叉 DAG 复制后仍为 11 个隔离副本（禁止 2047 指数放大），且跨变换器与原对象完全隔离
        Object dag = new int[] { 7 };
        for (int i = 0; i < 10; i++) {
            dag = new Object[] { dag, dag };
        }
        int originalCount = countDistinctArrays(dag);
        assertThat(originalCount).isEqualTo(11);
        var copyCount = new AtomicInteger();
        var secondTransformerLeaf = new AtomicInteger();
        var ragDag = AgentRag
            .cited((caller, q) -> List.of(new Document("d1", "doc", Map.of())), AgentRagTest::mapSource)
            .withQueryTransformers(List.of(q -> {
                Object copiedDag = q.context().get("dag");
                copyCount.set(countDistinctArrays(copiedDag));
                int[] leaf = leftmostLeaf(copiedDag);
                leaf[0] = 999;
                return q;
            }, q -> {
                secondTransformerLeaf.set(leftmostLeaf(q.context().get("dag"))[0]);
                return q;
            }));
        var dagClient = factory().builder("r4-dag-" + streaming, staticModel("ok [1]", null)).apply(ragDag).build();
        Object finalDag = dag;
        var dagReq = AgentRequest.builder("hello").configure(s -> s.advisors(a -> a.param("dag", finalDag))).build();
        assertThat(execute(dagClient, dagReq, streaming).answer()).isEqualTo("ok [1]");
        assertThat(copyCount).hasValue(11);
        assertThat(secondTransformerLeaf).hasValue(7);
        assertThat(leftmostLeaf(dag)[0]).isEqualTo(7);

        // 3) 正常业务对照：标准 List[]（含 ArrayList）正常通过并在变换器间完全隔离
        @SuppressWarnings("unchecked")
        List<String>[] listArray = new List[] { new ArrayList<>(List.of("ok")) };
        var secondSawListFirst = new AtomicReference<String>();
        var controlRag = AgentRag
            .cited((caller, q) -> List.of(new Document("d1", "doc", Map.of())), AgentRagTest::mapSource)
            .withQueryTransformers(List.of(q -> {
                @SuppressWarnings("unchecked")
                var arr = (List<String>[]) q.context().get("lists");
                arr[0].set(0, "mutated");
                return q;
            }, q -> {
                @SuppressWarnings("unchecked")
                var arr = (List<String>[]) q.context().get("lists");
                secondSawListFirst.set(arr[0].getFirst());
                return q;
            }));
        var controlClient = factory().builder("r4-control-" + streaming, staticModel("ok [1]", null))
            .apply(controlRag)
            .build();
        assertThat(execute(controlClient,
                AgentRequest.builder("hello").configure(s -> s.advisors(a -> a.param("lists", listArray))).build(),
                streaming)
            .answer()).isEqualTo("ok [1]");
        assertThat(secondSawListFirst).hasValue("ok");
        assertThat(listArray[0]).containsExactly("ok");
    }

    private static int countDistinctArrays(Object root) {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        visitArrays(root, seen);
        return seen.size();
    }

    private static void visitArrays(Object value, java.util.Set<Object> seen) {
        if (seen.add(value) && value instanceof Object[] arr) {
            for (Object item : arr) {
                visitArrays(item, seen);
            }
        }
    }

    private static int[] leftmostLeaf(Object node) {
        Object cur = node;
        while (cur instanceof Object[] arr) {
            cur = arr[0];
        }
        return (int[]) cur;
    }

    enum MutableBusinessEnum {

        DEFAULT;

        String label = "ok";

    }

    public record MutableEnumWrapper(MutableBusinessEnum value) {

    }

    private static String summarizeArrayAndKeyState(List<Message> messages) {
        var meta = messages.stream()
            .map(Message::getMetadata)
            .filter(m -> m.containsKey("tags"))
            .findFirst()
            .orElse(null);
        if (meta == null) {
            return "absent";
        }
        var byId = (Map<?, ?>) meta.get("byId");
        return ((String[]) meta.get("tags"))[0] + ":" + ((int[]) meta.get("scores"))[0] + ":"
                + ((String[][]) meta.get("matrix"))[0][0] + ":" + byId.size() + ":" + byId.get(1) + ":" + byId.get("1");
    }

    private static boolean hasProbeMark(List<Message> messages) {
        return messages.stream().anyMatch(m -> m.getMetadata().containsKey("probe-mark"));
    }

    private static ToolCallback pingTool(AtomicInteger calls) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("ping").description("ping").inputSchema("{}").build();
            }

            @Override
            public String call(String input) {
                calls.incrementAndGet();
                return "pong";
            }
        };
    }

    private static ChatModel toolRoundModel(AtomicInteger modelRound) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                if (modelRound.incrementAndGet() == 1) {
                    var tc = new AssistantMessage.ToolCall("c1", "function", "ping", "{}");
                    return new ChatResponse(List
                        .of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(tc)).build())));
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Final [1]"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
    }

    private static AgentClient.Answer execute(AgentClient client, AgentRequest request, boolean streaming) {
        if (!streaming) {
            return client.answer(request);
        }
        var complete = client.answerStream(request)
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5));
        assertThat(complete).isNotNull();
        return complete.result();
    }

    private static AgentClient.Answer execute(AgentRuntime runtime, AgentRequest request, boolean streaming) {
        if (!streaming) {
            return runtime.answer(request);
        }
        var complete = runtime.answerStream(request)
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5));
        assertThat(complete).isNotNull();
        return complete.result();
    }

    private static final class EmptyDocsException extends RuntimeException {

    }

}
