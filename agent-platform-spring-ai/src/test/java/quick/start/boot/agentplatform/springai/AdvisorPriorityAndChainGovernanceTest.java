package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.ToolAdvisor;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.rag.AgentRag;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** R1 / R2 回归测试：覆盖 PriorityOrdered、同序入栈反转、自动/显式 ToolAdvisor、阻塞/流式及零副作用边界。 */
class AdvisorPriorityAndChainGovernanceTest {

    private static AgentClientFactory factory() {
        var timeout = Duration.ofSeconds(8);
        var props = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), props,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, props);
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

    private static ChatModel twoRoundToolModel(AtomicInteger modelCalls) {
        return new ChatModel() {
            @Override
            public ChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                if (modelCalls.incrementAndGet() == 1) {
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

    private static RetrievalSource mapSource(Document doc) {
        return new RetrievalSource("kb", doc.getId(), doc.getId(), doc.getId(), "kb", doc.getScore(), Map.of(),
                EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0L);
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

    private static final class PriorityToolCallingAdvisor extends ToolCallingAdvisor implements PriorityOrdered {

        PriorityToolCallingAdvisor(int order) {
            super(ToolCallingManager.builder().build(), DEFAULT_TOOL_EXECUTION_ELIGIBILITY_CHECKER, order, true);
        }

    }

    private static final class AutoPriorityToolBuilder extends ToolCallingAdvisor.Builder<AutoPriorityToolBuilder> {

        private final int order;

        AutoPriorityToolBuilder(int order) {
            this.order = order;
            advisorOrder(order);
        }

        @Override
        public ToolCallingAdvisor.Builder<?> copy() {
            return new AutoPriorityToolBuilder(order);
        }

        @Override
        public ToolCallingAdvisor build() {
            return new PriorityToolCallingAdvisor(order);
        }

    }

    /** R1: PriorityOrdered ToolAdvisor 不得绕过工具授权（resolver 返回空列表、同名替换或允许工具）。 */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void priorityOrderedToolAdvisorCannotBypassToolAuthorizationInExplicitOrAutoModes(boolean streaming) {
        for (boolean autoRegistered : new boolean[] { false, true }) {
            // 1) defaultTools 挂了原生 ping，resolver 返回空列表 -> 原生 ping 必须执行 0 次
            var nativeCalls = new AtomicInteger();
            var modelCalls = new AtomicInteger();
            var nativeBuilder = autoRegistered
                    ? ChatClient.builder(twoRoundToolModel(modelCalls), ObservationRegistry.NOOP, null, null,
                            new AutoPriorityToolBuilder(ToolCallingAdvisor.DEFAULT_ORDER))
                    : ChatClient.builder(twoRoundToolModel(modelCalls));
            nativeBuilder.defaultTools(pingTool(nativeCalls));
            var deniedBuilder = factory().builder("prio-denied-" + autoRegistered, nativeBuilder)
                .options(ToolCallingChatOptions.builder().maxTokens(128))
                .toolResolver(ignored -> List.of());
            if (!autoRegistered) {
                deniedBuilder.advisors(new PriorityToolCallingAdvisor(ToolCallingAdvisor.DEFAULT_ORDER));
            }
            var deniedClient = deniedBuilder.build();
            assertThatThrownBy(() -> execute(deniedClient, AgentRequest.of("go"), streaming))
                .isInstanceOf(AgentExecutionException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("No ToolCallback found for tool name: ping");
            assertThat(nativeCalls).hasValue(0);
            assertThat(modelCalls).hasValue(1);

            // 2) 同名替换：defaultTools 有原生 ping，resolver 返回受管 ping -> 只执行受管 ping，原生 0 次
            var nativeReplaced = new AtomicInteger();
            var managedCalls = new AtomicInteger();
            var replaceModelCalls = new AtomicInteger();
            var replaceNativeBuilder = autoRegistered
                    ? ChatClient.builder(twoRoundToolModel(replaceModelCalls), ObservationRegistry.NOOP, null, null,
                            new AutoPriorityToolBuilder(ToolCallingAdvisor.DEFAULT_ORDER))
                    : ChatClient.builder(twoRoundToolModel(replaceModelCalls));
            replaceNativeBuilder.defaultTools(pingTool(nativeReplaced));
            var replaceBuilder = factory().builder("prio-replace-" + autoRegistered, replaceNativeBuilder)
                .options(ToolCallingChatOptions.builder().maxTokens(128))
                .toolResolver(ignored -> List.of(pingTool(managedCalls)));
            if (!autoRegistered) {
                replaceBuilder.advisors(new PriorityToolCallingAdvisor(ToolCallingAdvisor.DEFAULT_ORDER));
            }
            var answer = execute(replaceBuilder.build(), AgentRequest.of("go"), streaming);
            assertThat(answer.answer()).isEqualTo("Final [1]");
            assertThat(nativeReplaced).hasValue(0);
            assertThat(managedCalls).hasValue(1);
            assertThat(replaceModelCalls).hasValue(2);

            // 3) 仅允许工具（无 defaultTools）：受管工具正常执行 1 次
            var allowedCalls = new AtomicInteger();
            var allowedModelCalls = new AtomicInteger();
            var allowedNativeBuilder = autoRegistered
                    ? ChatClient.builder(twoRoundToolModel(allowedModelCalls), ObservationRegistry.NOOP, null, null,
                            new AutoPriorityToolBuilder(ToolCallingAdvisor.DEFAULT_ORDER))
                    : ChatClient.builder(twoRoundToolModel(allowedModelCalls));
            var allowedBuilder = factory().builder("prio-allowed-" + autoRegistered, allowedNativeBuilder)
                .options(ToolCallingChatOptions.builder().maxTokens(128))
                .toolResolver(ignored -> List.of(pingTool(allowedCalls)));
            if (!autoRegistered) {
                allowedBuilder.advisors(new PriorityToolCallingAdvisor(ToolCallingAdvisor.DEFAULT_ORDER));
            }
            var allowedAnswer = execute(allowedBuilder.build(), AgentRequest.of("go"), streaming);
            assertThat(allowedAnswer.answer()).isEqualTo("Final [1]");
            assertThat(allowedCalls).hasValue(1);
            assertThat(allowedModelCalls).hasValue(2);
        }
    }

    /**
     * R1: PriorityOrdered ToolAdvisor 叠加编号 RAG 时（显式或自动）因先于 CitedRagAdvisor 必须拒绝，且零副作用。
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void priorityOrderedToolAdvisorWithCitedRagIsRejectedWithZeroSideEffects(boolean streaming) {
        // 1) 显式 PriorityOrdered ToolAdvisor + CitedRag -> 构建期直接拒绝
        var explicitRetrieve = new AtomicInteger();
        var explicitModel = new AtomicInteger();
        var explicitNative = new AtomicInteger();
        var explicitNativeBuilder = ChatClient.builder(twoRoundToolModel(explicitModel))
            .defaultTools(pingTool(explicitNative));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("prio-rag-explicit", explicitNativeBuilder)
                .options(ToolCallingChatOptions.builder().maxTokens(128))
                .advisors(new PriorityToolCallingAdvisor(ToolCallingAdvisor.DEFAULT_ORDER))
                .apply(AgentRag.grounded((caller, q) -> {
                    explicitRetrieve.incrementAndGet();
                    return List.of(new Document("d1", "Tool doc", Map.of()));
                }, AdvisorPriorityAndChainGovernanceTest::mapSource))
                .build())
            .withMessage("CitedRagAdvisor must precede ToolAdvisor");
        assertThat(explicitRetrieve).hasValue(0);
        assertThat(explicitModel).hasValue(0);
        assertThat(explicitNative).hasValue(0);

        // 2) 自动注册 PriorityOrdered ToolAdvisor + CitedRag + Memory(MIN_VALUE) ->
        // 链首拒绝，零记忆/检索/工具/模型副作用
        var memory = MessageWindowChatMemory.builder().build();
        var autoRetrieve = new AtomicInteger();
        var autoModel = new AtomicInteger();
        var autoNative = new AtomicInteger();
        var autoManaged = new AtomicInteger();
        var autoNativeBuilder = ChatClient
            .builder(twoRoundToolModel(autoModel), ObservationRegistry.NOOP, null, null,
                    new AutoPriorityToolBuilder(ToolCallingAdvisor.DEFAULT_ORDER))
            .defaultTools(pingTool(autoNative));
        var autoClient = factory().builder("prio-rag-auto", autoNativeBuilder)
            .options(ToolCallingChatOptions.builder().maxTokens(128))
            .toolResolver(ignored -> List.of(pingTool(autoManaged)))
            .advisors(MessageChatMemoryAdvisor.builder(memory).order(Integer.MIN_VALUE).build())
            .apply(AgentRag.grounded((caller, q) -> {
                autoRetrieve.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AdvisorPriorityAndChainGovernanceTest::mapSource))
            .build();
        assertThatThrownBy(
                () -> execute(autoClient, AgentRequest.builder("go").memoryConversationId("conv-p").build(), streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("CitedRagAdvisor must precede ToolAdvisor");
        assertThat(memory.get("conv-p")).isEmpty();
        assertThat(autoRetrieve).hasValue(0);
        assertThat(autoNative).hasValue(0);
        assertThat(autoManaged).hasValue(0);
        assertThat(autoModel).hasValue(0);
    }

    /**
     * R2: MessageChatMemoryAdvisor(Integer.MIN_VALUE) 叠加非法自动 ToolAdvisor
     * 时，阻塞和流式均零记忆/检索/工具/模型副作用。
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void minOrderMemoryAdvisorProducesZeroSideEffectsWhenAutoToolOrderIsIllegal(boolean streaming) {
        var memory = MessageWindowChatMemory.builder().build();
        var retrieveCalls = new AtomicInteger();
        var modelCalls = new AtomicInteger();
        var nativeCalls = new AtomicInteger();
        var managedCalls = new AtomicInteger();
        var nativeBuilder = ChatClient
            .builder(twoRoundToolModel(modelCalls), ObservationRegistry.NOOP, null, null,
                    ToolCallingAdvisor.builder().advisorOrder(ToolCallingAdvisor.DEFAULT_ORDER - 2))
            .defaultTools(pingTool(nativeCalls));
        var client = factory().builder("min-mem-illegal-tool", nativeBuilder)
            .options(ToolCallingChatOptions.builder().maxTokens(128))
            .toolResolver(ignored -> List.of(pingTool(managedCalls)))
            .advisors(MessageChatMemoryAdvisor.builder(memory).order(Integer.MIN_VALUE).build())
            .apply(AgentRag.grounded((caller, q) -> {
                retrieveCalls.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AdvisorPriorityAndChainGovernanceTest::mapSource))
            .build();

        assertThatThrownBy(
                () -> execute(client, AgentRequest.builder("go").memoryConversationId("conv-min").build(), streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("CitedRagAdvisor must precede ToolAdvisor");
        assertThat(memory.get("conv-min")).isEmpty();
        assertThat(retrieveCalls).hasValue(0);
        assertThat(nativeCalls).hasValue(0);
        assertThat(managedCalls).hasValue(0);
        assertThat(modelCalls).hasValue(0);
    }

    /**
     * R2: 禁止外部 Advisor 抢占 PriorityOrdered + HIGHEST_PRECEDENCE，也覆盖 PriorityOrdered 在
     * context 下合法工具多轮仅检索一次。
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void rejectsExternalPriorityHighestPrecedenceAndPreservesValidContextAndRagSingleRetrieve(boolean streaming) {
        var conflictingAdvisor = new PriorityHighestAdvisor();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("prio-min-conflict", twoRoundToolModel(new AtomicInteger()))
                .advisors(conflictingAdvisor)
                .build())
            .withMessageContaining("PriorityOrdered HIGHEST_PRECEDENCE");

        // 合法组合：.context(...) 下即使原生 Builder 配置了自动 PriorityOrdered ToolBuilder，也由受管
        // ToolCallingAdvisor 接管且编号 RAG 仅检索一次
        var retrieveCalls = new AtomicInteger();
        var modelCalls = new AtomicInteger();
        var nativeCalls = new AtomicInteger();
        var managedCalls = new AtomicInteger();
        var nativeBuilder = ChatClient
            .builder(twoRoundToolModel(modelCalls), ObservationRegistry.NOOP, null, null,
                    new AutoPriorityToolBuilder(Integer.MIN_VALUE + 1))
            .defaultTools(pingTool(nativeCalls));
        var client = factory().builder("ctx-valid-rag", nativeBuilder)
            .options(ToolCallingChatOptions.builder().maxTokens(128))
            .toolResolver(ignored -> List.of(pingTool(managedCalls)))
            .context(ContextBudgetAdvisor.textTokens(4096, 128, 128))
            .apply(AgentRag.grounded((caller, q) -> {
                retrieveCalls.incrementAndGet();
                return List.of(new Document("d1", "Tool doc", Map.of()));
            }, AdvisorPriorityAndChainGovernanceTest::mapSource))
            .build();
        var answer = execute(client, AgentRequest.of("go"), streaming);
        assertThat(answer.answer()).isEqualTo("Final [1]");
        assertThat(retrieveCalls).hasValue(1);
        assertThat(nativeCalls).hasValue(0);
        assertThat(managedCalls).hasValue(1);
        assertThat(modelCalls).hasValue(2);

        // Call-only / Stream-only 自定义 ToolAdvisor 若早于 CitedRagAdvisor，构建期即拒绝
        ToolAdvisor callOnlyEarlyTool = new CallOnlyToolAdvisor(ToolCallingAdvisor.DEFAULT_ORDER - 2);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory().builder("call-only-early-tool", twoRoundToolModel(new AtomicInteger()))
                .advisors(callOnlyEarlyTool)
                .apply(AgentRag.grounded((caller, q) -> List.of(new Document("d1", "doc", Map.of())),
                        AdvisorPriorityAndChainGovernanceTest::mapSource))
                .build())
            .withMessage("CitedRagAdvisor must precede ToolAdvisor");
    }

    private static final class PriorityHighestAdvisor implements CallAdvisor, StreamAdvisor, PriorityOrdered {

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            return chain.nextCall(request);
        }

        @Override
        public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
            return chain.nextStream(request);
        }

        @Override
        public String getName() {
            return "PriorityHighestAdvisor";
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

    }

    private static final class CallOnlyToolAdvisor implements CallAdvisor, ToolAdvisor {

        private final int order;

        CallOnlyToolAdvisor(int order) {
            this.order = order;
        }

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            return chain.nextCall(request);
        }

        @Override
        public String getName() {
            return "CallOnlyToolAdvisor";
        }

        @Override
        public int getOrder() {
            return order;
        }

    }

}
