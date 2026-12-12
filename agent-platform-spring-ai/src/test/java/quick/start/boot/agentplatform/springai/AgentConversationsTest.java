package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.DefaultChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentConversationsTest {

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

    private static ChatModel recordingModel(AtomicInteger calls, List<String> prompts, String reply) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                calls.incrementAndGet();
                if (prompts != null) {
                    prompts.add(prompt.getContents());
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
    void readsAndClearsHistoryUsingTheSameIsolatedStorageKey() {
        var memory = mock(ChatMemory.class);
        var conversations = new AgentConversations("support", memory);
        var key = new AgentConversations.Key("tenant-a", "user-a", "conversation-a");
        var request = conversations.request(key, "hello");
        List<Message> history = List.of(new UserMessage("previous question"));
        when(memory.get(request.memoryConversationId())).thenReturn(history);

        var loaded = conversations.history(key);
        assertThat(loaded).containsExactlyElementsOf(history);
        assertThatThrownBy(loaded::clear).isInstanceOf(UnsupportedOperationException.class);
        conversations.clear(key);

        verify(memory).get(request.memoryConversationId());
        verify(memory).clear(request.memoryConversationId());
    }

    @Test
    void separatesHistoryByNamespaceTenantSubjectAndConversation() {
        var memory = mock(ChatMemory.class);
        var conversations = new AgentConversations("support", memory);
        var key = new AgentConversations.Key("tenant-a", "user-a", "conversation-a");

        var sameKey = conversations.request(key, "one").memoryConversationId();
        var otherTenant = conversations
            .request(new AgentConversations.Key("tenant-b", "user-a", "conversation-a"), "one")
            .memoryConversationId();
        var otherSubject = conversations
            .request(new AgentConversations.Key("tenant-a", "user-b", "conversation-a"), "one")
            .memoryConversationId();
        var otherConversation = conversations
            .request(new AgentConversations.Key("tenant-a", "user-a", "conversation-b"), "one")
            .memoryConversationId();
        var otherNamespace = new AgentConversations("billing", memory).request(key, "one").memoryConversationId();

        assertThat(List.of(sameKey, otherTenant, otherSubject, otherConversation, otherNamespace))
            .doesNotHaveDuplicates();
    }

    @Test
    void buildTimeMemorySharesAcrossClientsIsolatesSubjectsAndValidatesBindingBeforeLifecycle() {
        var memory = MessageWindowChatMemory.builder().maxMessages(10).build();
        var conversationsA = new AgentConversations("support", memory);
        var conversationsB = new AgentConversations("support", memory);
        var alice = new AgentConversations.Key("shop", "alice", "shared-conv");
        var bob = new AgentConversations.Key("shop", "bob", "shared-conv");

        var promptsA = new CopyOnWriteArrayList<String>();
        var promptsB = new CopyOnWriteArrayList<String>();
        var callsA = new AtomicInteger();
        var callsB = new AtomicInteger();
        var clientA = factory().builder("a", recordingModel(callsA, promptsA, "reply-a"))
            .apply(conversationsA.memory())
            .build();
        var clientB = factory().builder("b", recordingModel(callsB, promptsB, "reply-b"))
            .apply(conversationsA.memory())
            .build();
        var plainClient = factory().builder("plain", recordingModel(new AtomicInteger(), null, "plain")).build();

        // Shared conversations across clientA and clientB; isolated by subject
        clientA.answer(conversationsA.request(alice, "alice turn 1"));
        clientB.answer(conversationsA.request(alice, "alice turn 2"));
        clientA.answer(conversationsA.request(bob, "bob turn 1"));

        assertThat(promptsB.getFirst()).contains("alice turn 1", "reply-a", "alice turn 2");
        assertThat(promptsA.get(1)).contains("bob turn 1").doesNotContain("alice turn 1");

        // Eager binding checks before lifecycle starts
        var lifecycleStarts = new AtomicInteger();
        java.util.function.Supplier<AgentExecutionLifecycle<AgentClient.Answer>> countingLifecycle = () -> new AgentExecutionLifecycle<>() {
            @Override
            public void onStart(AgentRequestContext context) {
                lifecycleStarts.incrementAndGet();
            }
        };

        // 1) Client has memory(), request is plain
        assertThatIllegalArgumentException()
            .isThrownBy(() -> clientA.answer(AgentRequest.of("plain"), countingLifecycle));
        // 2) Client has no memory(), request came from conversationsA
        assertThatIllegalArgumentException()
            .isThrownBy(() -> plainClient.answer(conversationsA.request(alice, "q"), countingLifecycle));
        // 3) Client bound to conversationsA, request came from conversationsB
        assertThatIllegalArgumentException()
            .isThrownBy(() -> clientA.answer(conversationsB.request(alice, "q"), countingLifecycle));
        // 4) Request tampered metadata or memoryConversationId after requestBuilder
        var tamperedTenant = conversationsA.requestBuilder(alice, "q").tenantId("other-tenant").build();
        assertThatIllegalArgumentException().isThrownBy(() -> clientA.answer(tamperedTenant, countingLifecycle));
        var tamperedMemoryId = conversationsA.requestBuilder(alice, "q").memoryConversationId("forged").build();
        assertThatIllegalArgumentException().isThrownBy(() -> clientA.answer(tamperedMemoryId, countingLifecycle));

        assertThat(lifecycleStarts).hasValue(0);

        // 5) Plain client with manual memoryConversationId (like TaskAgent) is NOT
        // blocked
        assertThat(plainClient.answer(AgentRequest.builder("task").memoryConversationId("task-1").build()).answer())
            .isEqualTo("plain");

        // 6) Child invocation rejects managed memory request before replacing identity
        assertThatIllegalArgumentException().isThrownBy(() -> conversationsA.request(alice, "child")
            .childMetadata(new quick.start.boot.agentplatform.core.ExecutionMetadata("p", "c", "u", "t")));
    }

    @Test
    void rejectsBuildAndDynamicTamperingOnManagedMemoryAndAutoHistoryAndReleasesPreparedResources() {
        var memory = MessageWindowChatMemory.builder().maxMessages(10).build();
        var conversations = new AgentConversations("support", memory);
        var key = new AgentConversations.Key("shop", "alice", "c1");
        var extraMemory = MessageChatMemoryAdvisor.builder(memory).build();
        var noopHistory = new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
            }

            @Override
            public Session open(AgentRequest request, AgentPreparationContext control) {
                return new Session() {
                    @Override
                    public List<Message> messages() {
                        return List.of();
                    }

                    @Override
                    public void commit(AgentClient.Answer answer, AgentPreparationContext commitControl) {
                    }
                };
            }
        };

        // Build-time conflicts
        assertThatIllegalStateException()
            .isThrownBy(() -> factory().builder("dup-mem", recordingModel(new AtomicInteger(), null, "ok"))
                .apply(conversations.memory())
                .apply(conversations.memory())
                .build());
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("mem-plus-extra", recordingModel(new AtomicInteger(), null, "ok"))
                .apply(conversations.memory())
                .advisors(extraMemory)
                .build());
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("mem-plus-hist", recordingModel(new AtomicInteger(), null, "ok"))
                .apply(conversations.memory())
                .answerHistory(noopHistory)
                .build());
        var harmlessAdvisor = new org.springframework.ai.chat.client.advisor.api.CallAdvisor() {
            @Override
            public String getName() {
                return "harmless";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public org.springframework.ai.chat.client.ChatClientResponse adviseCall(
                    org.springframework.ai.chat.client.ChatClientRequest request,
                    org.springframework.ai.chat.client.advisor.api.CallAdvisorChain chain) {
                return chain.nextCall(request);
            }
        };
        assertThatIllegalArgumentException().isThrownBy(() -> factory()
            .builder("mem-preset-id-native",
                    ChatClient.builder(recordingModel(new AtomicInteger(), null, "ok"))
                        .defaultAdvisors(harmlessAdvisor)
                        .defaultAdvisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "preset")))
            .apply(conversations.memory())
            .build());
        assertThatIllegalArgumentException().isThrownBy(
                () -> factory().builder("mem-preset-id-customizer", recordingModel(new AtomicInteger(), null, "ok"))
                    .nativeBuilder(b -> b.defaultAdvisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "preset")))
                    .apply(conversations.memory())
                    .build());
        assertThatIllegalArgumentException().isThrownBy(() -> factory()
            .builder("hist-preset-id-native",
                    ChatClient.builder(recordingModel(new AtomicInteger(), null, "ok"))
                        .defaultAdvisors(harmlessAdvisor)
                        .defaultAdvisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "preset")))
            .answerHistory(noopHistory)
            .build());
        assertThatIllegalArgumentException().isThrownBy(
                () -> factory().builder("hist-preset-id-customizer", recordingModel(new AtomicInteger(), null, "ok"))
                    .nativeBuilder(b -> b.defaultAdvisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "preset")))
                    .answerHistory(noopHistory)
                    .build());

        // Dynamic tampering on managed memory: releases prepared resources, 0 tool
        // select, 0 model calls
        var modelCalls = new AtomicInteger();
        var toolSelectCalls = new AtomicInteger();
        var client = factory().builder("dyn-mem", recordingModel(modelCalls, null, "ok")).toolResolver(req -> {
            toolSelectCalls.incrementAndGet();
            return List.of();
        }).apply(conversations.memory()).build();
        String derivedId = conversations.request(key, "hi").memoryConversationId();

        // a) configure sets ChatMemory.CONVERSATION_ID even to the SAME derived ID
        var closedA = new AtomicBoolean();
        var reqConfigureId = conversations.requestBuilder(key, "hi").prepare((in, ctx) -> {
            ctx.register(() -> closedA.set(true));
            return AgentPreparationResult.empty();
        }).configure(spec -> spec.advisors(a -> a.param(ChatMemory.CONVERSATION_ID, derivedId))).build();
        assertThatThrownBy(() -> client.answer(reqConfigureId)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(closedA).isTrue();

        // b) prepare sets memoryConversationId even to the SAME derived ID
        var closedB = new AtomicBoolean();
        var reqPrepareId = conversations.requestBuilder(key, "hi").prepare((in, ctx) -> {
            ctx.register(() -> closedB.set(true));
            return AgentPreparationResult.builder().memoryConversationId(derivedId).build();
        }).build();
        assertThatThrownBy(() -> client.answer(reqPrepareId)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(closedB).isTrue();

        // c) configure clears advisors (removing managed memory)
        var closedC = new AtomicBoolean();
        var reqRemoveAdvisor = conversations.requestBuilder(key, "hi").prepare((in, ctx) -> {
            ctx.register(() -> closedC.set(true));
            return AgentPreparationResult.empty();
        }).configure(spec -> {
            if (spec instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec) {
                nativeSpec.getAdvisors().clear();
            }
        }).build();
        assertThatThrownBy(() -> client.answer(reqRemoveAdvisor)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(closedC).isTrue();

        // c2) configure replaces managed memory with another MemoryAdvisor
        var closedC2 = new AtomicBoolean();
        var reqReplaceAdvisor = conversations.requestBuilder(key, "hi").prepare((in, ctx) -> {
            ctx.register(() -> closedC2.set(true));
            return AgentPreparationResult.empty();
        }).configure(spec -> {
            if (spec instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec) {
                nativeSpec.getAdvisors().clear();
                nativeSpec.getAdvisors().add(extraMemory);
            }
        }).build();
        assertThatThrownBy(() -> client.answer(reqReplaceAdvisor)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("managed MemoryAdvisor must not be replaced");
        assertThat(closedC2).isTrue();

        // d) configure adds extra MemoryAdvisor
        var closedD = new AtomicBoolean();
        var reqExtraMem = conversations.requestBuilder(key, "hi").prepare((in, ctx) -> {
            ctx.register(() -> closedD.set(true));
            return AgentPreparationResult.empty();
        }).configure(spec -> spec.advisors(extraMemory)).build();
        assertThatThrownBy(() -> client.answer(reqExtraMem)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(closedD).isTrue();

        assertThat(toolSelectCalls).hasValue(0);
        assertThat(modelCalls).hasValue(0);
        assertThat(conversations.history(key)).isEmpty();

        // e) Normal configure + prepare coexist cleanly
        var normalReq = conversations.requestBuilder(key, "ok")
            .prepare((in, ctx) -> AgentPreparationResult.builder().toolContext(Map.of("k", "v")).build())
            .configure(spec -> spec.advisors(a -> a.param("customParam", "1")))
            .build();
        assertThat(client.answer(normalReq).answer()).isEqualTo("ok");
        assertThat(conversations.history(key)).hasSize(2);

        // f) Auto-history also rejects configure/prepare setting
        // ChatMemory.CONVERSATION_ID with 0 commits
        var commits = new AtomicInteger();
        var histModelCalls = new AtomicInteger();
        var histClient = factory().builder("dyn-hist", recordingModel(histModelCalls, null, "ok"))
            .answerHistory(new AgentAnswerHistory() {
                @Override
                public void validate(AgentRequest request) {
                }

                @Override
                public Session open(AgentRequest request, AgentPreparationContext control) {
                    return new Session() {
                        @Override
                        public List<Message> messages() {
                            return List.of();
                        }

                        @Override
                        public void commit(AgentClient.Answer answer, AgentPreparationContext commitControl) {
                            commits.incrementAndGet();
                        }
                    };
                }
            })
            .build();
        var closedHist = new AtomicBoolean();
        var histBadReq = AgentRequest.builder("hi").turnId(UUID.randomUUID()).prepare((in, ctx) -> {
            ctx.register(() -> closedHist.set(true));
            return AgentPreparationResult.builder().memoryConversationId("hijack").build();
        }).build();
        assertThatThrownBy(() -> histClient.answer(histBadReq)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(closedHist).isTrue();
        assertThat(histModelCalls).hasValue(0);
        assertThat(commits).hasValue(0);
    }

    @Test
    void nativeMemoryWritesUserMessageBeforeModelFailure() {
        var memory = MessageWindowChatMemory.builder().maxMessages(10).build();
        var conversations = new AgentConversations("support", memory);
        var key = new AgentConversations.Key("shop", "alice", "fail-half-turn");
        ChatModel failingModel = prompt -> {
            throw new IllegalStateException("model boom");
        };
        var client = factory().builder("fail-mem", failingModel).apply(conversations.memory()).build();
        assertThatThrownBy(() -> client.answer(conversations.request(key, "half question")))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("model boom");
        // Native MessageChatMemoryAdvisor.before writes the user message before model
        // fails
        assertThat(conversations.history(key)).extracting(Message::getText).containsExactly("half question");
    }

}
