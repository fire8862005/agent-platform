package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.DefaultChatClient.DefaultChatClientRequestSpec;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextAssemblyAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudgetDecision;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** F5 行为回归测试：覆盖已知 RAG 与 Memory Advisor 的统一顺序校验、全入口拦截、完整输入预算及工具后续轮次。 */
class AdvisorOrderingGovernanceTest {

    enum InstallPoint {

        NATIVE_DEFAULT_ADVISORS, PLATFORM_BUILDER_ADVISORS, REQUEST_CONFIGURE, REQUEST_PREPARE

    }

    enum IllegalOrderCase {

        AFTER_BUDGET(ContextBudgetAdvisor.DEFAULT_ORDER + 1), SAME_AS_BUDGET(ContextBudgetAdvisor.DEFAULT_ORDER),
        BETWEEN_ASSEMBLY_AND_BUDGET(ContextAssemblyAdvisor.ORDER + 1), SAME_AS_ASSEMBLY(ContextAssemblyAdvisor.ORDER),
        SAME_AS_TOOL_LOOP(ToolCallingAdvisor.DEFAULT_ORDER),
        SAME_AS_MANAGED_TOOL_LOOP(ToolCallingAdvisor.DEFAULT_ORDER + 1);

        final int order;

        IllegalOrderCase(int order) {
            this.order = order;
        }

    }

    private static AgentClientFactory factory() {
        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties);
    }

    private static RetrievalAugmentationAdvisor ragAdvisor(int order, String documentText,
            AtomicInteger retrieveCalls) {
        return RetrievalAugmentationAdvisor.builder().order(order).documentRetriever(query -> {
            if (retrieveCalls != null) {
                retrieveCalls.incrementAndGet();
            }
            return List.of(new Document(documentText));
        }).taskExecutor(Runnable::run).scheduler(Schedulers.immediate()).build();
    }

    private static ChatModel recordingModel(AtomicInteger calls, List<Integer> promptLengths) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                calls.incrementAndGet();
                promptLengths.add(prompt.getContents().length());
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
    }

    static Stream<Arguments> illegalRagMatrix() {
        return Stream.of(InstallPoint.values())
            .flatMap(point -> Stream.of(IllegalOrderCase.values())
                .flatMap(orderCase -> Stream.of(false, true)
                    .map(streaming -> Arguments.of(point, orderCase, streaming))));
    }

    static Stream<Arguments> validRagMatrix() {
        return Stream.of(InstallPoint.values())
            .flatMap(point -> Stream.of(false, true).map(streaming -> Arguments.of(point, streaming)));
    }

    /** 覆盖 4 安装入口 × 6 非法顺序 × 同步/流式：静态在 build 拒绝，动态在进入 Advisor 链前拒绝，模型调用数为 0。 */
    @ParameterizedTest
    @MethodSource("illegalRagMatrix")
    void rejectsIllegalKnownRagOrderAtBuildOrBeforeAdvisorChainWithoutCallingModel(InstallPoint installPoint,
            IllegalOrderCase orderCase, boolean streaming) {
        var modelCalls = new AtomicInteger();
        var modelLengths = new CopyOnWriteArrayList<Integer>();
        var model = recordingModel(modelCalls, modelLengths);
        var budget = new ContextBudgetAdvisor(new ContextBudget(200, 10, 0), p -> p.getContents().length());
        var rag = ragAdvisor(orderCase.order, "retrieved-".repeat(200), null);
        var nativeBuilder = ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10));

        if (installPoint == InstallPoint.NATIVE_DEFAULT_ADVISORS) {
            nativeBuilder.defaultAdvisors(rag);
            assertThatIllegalArgumentException()
                .isThrownBy(() -> factory().builder("rag-illegal", nativeBuilder).context(budget).build())
                .withMessageContaining("RetrievalAugmentationAdvisor");
            assertThat(modelCalls).hasValue(0);
            return;
        }
        if (installPoint == InstallPoint.PLATFORM_BUILDER_ADVISORS) {
            assertThatIllegalArgumentException()
                .isThrownBy(() -> factory().builder("rag-illegal", nativeBuilder).context(budget).advisors(rag).build())
                .withMessageContaining("RetrievalAugmentationAdvisor");
            assertThat(modelCalls).hasValue(0);
            return;
        }

        var client = factory().builder("rag-dynamic-illegal", nativeBuilder).context(budget).build();
        AgentRequest request = installPoint == InstallPoint.REQUEST_CONFIGURE
                ? AgentRequest.builder("q").configure(spec -> spec.advisors(rag)).build()
                : AgentRequest.builder("q")
                    .prepare((input, ctx) -> AgentPreparationResult.builder().advisors(List.of(rag)).build())
                    .build();

        assertThatThrownBy(() -> execute(client, request, streaming)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage(expectedMessage(orderCase, "RetrievalAugmentationAdvisor"));
        assertThat(modelCalls).hasValue(0);
    }

    /** 覆盖 4 安装入口 × 同步/流式：默认 order=0 的有效 RAG 大文档在模型前被预算拦截，小文档正常成功。 */
    @ParameterizedTest
    @MethodSource("validRagMatrix")
    void validKnownRagOrderEnforcesBudgetForLargeDocumentsAndSucceedsForSmallDocuments(InstallPoint installPoint,
            boolean streaming) {
        // 1) 超限大文档：预算看到扩充后的完整输入并拒绝，模型调用数为 0
        var blockedModelCalls = new AtomicInteger();
        var blockedModelLengths = new CopyOnWriteArrayList<Integer>();
        var estimatedLengths = new CopyOnWriteArrayList<Long>();
        var budget = new ContextBudgetAdvisor(new ContextBudget(200, 10, 0), prompt -> {
            long len = prompt.getContents().length();
            estimatedLengths.add(len);
            return len;
        });
        var largeRag = ragAdvisor(0, "retrieved-".repeat(200), null);
        var blockedClient = buildClient(installPoint, recordingModel(blockedModelCalls, blockedModelLengths), budget,
                largeRag);
        var blockedRequest = buildRequest(installPoint, largeRag);

        assertThatThrownBy(() -> execute(blockedClient, blockedRequest, streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("context budget exceeded: estimated=" + estimatedLengths.getLast() + ", limit=190");
        assertThat(blockedModelCalls).hasValue(0);
        assertThat(estimatedLengths).isNotEmpty().allSatisfy(len -> assertThat(len).isGreaterThan(190));

        // 2) 小文档对照：有效顺序在预算内正常调用模型并拿到扩充内容
        var okModelCalls = new AtomicInteger();
        var seenPrompts = new CopyOnWriteArrayList<String>();
        ChatModel okModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                okModelCalls.incrementAndGet();
                seenPrompts.add(prompt.getContents());
                return new ChatResponse(List.of(new Generation(new AssistantMessage("grounded-ok"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
        var okBudget = new ContextBudgetAdvisor(new ContextBudget(2000, 10, 0), p -> p.getContents().length());
        var smallRag = ragAdvisor(0, "small-policy-doc", null);
        var okClient = buildClient(installPoint, okModel, okBudget, smallRag);
        var okRequest = buildRequest(installPoint, smallRag);

        AgentClient.Answer answer = execute(okClient, okRequest, streaming);
        assertThat(answer.answer()).isEqualTo("grounded-ok");
        assertThat(okModelCalls).hasValue(1);
        assertThat(seenPrompts.getFirst()).contains("small-policy-doc");
    }

    /** 独立安装 ContextBudgetAdvisor（未走 .context(...)）时，位于预算后或同序的 RAG 同样在 build/组装期被拒绝。 */
    @ParameterizedTest
    @ValueSource(ints = { ContextBudgetAdvisor.DEFAULT_ORDER, ContextBudgetAdvisor.DEFAULT_ORDER + 1 })
    void standaloneBudgetAdvisorWithoutManagedContextStillRejectsRagAtOrAfterBudget(int badOrder) {
        var modelCalls = new AtomicInteger();
        var model = recordingModel(modelCalls, new CopyOnWriteArrayList<>());
        var budget = new ContextBudgetAdvisor(new ContextBudget(200, 10, 0), p -> p.getContents().length());
        var rag = ragAdvisor(badOrder, "retrieved-".repeat(200), null);

        assertThatIllegalArgumentException()
            .isThrownBy(
                    () -> factory()
                        .builder("standalone-budget",
                                ChatClient.builder(model)
                                    .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
                                    .defaultAdvisors(budget, rag))
                        .build())
            .withMessageContaining("RetrievalAugmentationAdvisor must precede ContextBudgetAdvisor");
        assertThat(modelCalls).hasValue(0);

        var client = factory()
            .builder("standalone-budget-dyn",
                    ChatClient.builder(model)
                        .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
                        .defaultAdvisors(budget))
            .build();
        var request = AgentRequest.builder("q").configure(spec -> spec.advisors(rag)).build();
        assertThatThrownBy(() -> client.answer(request)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("RetrievalAugmentationAdvisor must precede ContextBudgetAdvisor");
        assertThat(modelCalls).hasValue(0);
    }

    /** 工具后续轮次（同步与流式）：验证历史 + 检索资料 + 可省略上下文段 + 工具回填后的完整预算检查、裁剪重算及超限拦截。 */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void subsequentToolRoundsRunPerRoundRagAndEnforceCompleteBudgetWithOmissionAndOverflowRejection(boolean streaming) {
        // 1) 超限场景：首轮通过，工具返回超大内容后第二轮在模型前被预算拒绝（modelCalls == 1）
        var overflowModelCalls = new AtomicInteger();
        var overflowRetrieves = new AtomicInteger();
        var overflowDecisions = new CopyOnWriteArrayList<ContextBudgetDecision>();
        var overflowToolCalls = new AtomicInteger();
        var hugeTool = toolCallback("lookup", "tool-payload-".repeat(120), overflowToolCalls);
        var overflowModel = toolThenAnswerModel(overflowModelCalls, new CopyOnWriteArrayList<>(), "lookup", "done");

        var overflowBudget = new ContextBudgetAdvisor(new ContextBudget(2200, 10, 0),
                p -> p.getInstructions().toString().length(), overflowDecisions::add);
        var overflowClient = factory()
            .builder("tool-rag-overflow",
                    ChatClient.builder(overflowModel).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10)))
            .toolResolver(ignored -> List.of(hugeTool))
            .context(overflowBudget,
                    ContextSectionSource.of("optional-note", () -> "opt-".repeat(20)).omittableUnderBudget(1))
            .advisors(ragAdvisor(0, "rag-fact-alpha", overflowRetrieves))
            .answerHistory(fixedHistory("prior-q", "prior-a"))
            .build();

        assertThatThrownBy(() -> execute(overflowClient, AgentRequest.of("check"), streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("context budget exceeded: estimated="
                    + overflowDecisions.getLast().finalEstimatedInputTokens() + ", limit=2190");
        assertThat(overflowToolCalls).hasValue(1);
        assertThat(overflowModelCalls).hasValue(1);
        assertThat(overflowRetrieves).hasValue(2);
        assertThat(overflowDecisions).hasSize(2);
        assertThat(overflowDecisions.get(0).accepted()).isTrue();
        assertThat(overflowDecisions.get(1).accepted()).isFalse();
        assertThat(overflowDecisions.get(1).omittedSectionIds()).containsExactly("optional-note");

        // 2) 裁剪后通过场景：第二轮加上工具结果超限，省略可省略段后重新计数通过并到达模型
        var omitModelCalls = new AtomicInteger();
        var omitPrompts = new CopyOnWriteArrayList<String>();
        var omitRetrieves = new AtomicInteger();
        var omitDecisions = new CopyOnWriteArrayList<ContextBudgetDecision>();
        var omitToolCalls = new AtomicInteger();
        var mediumTool = toolCallback("lookup", "tool-result-42-" + "m".repeat(500), omitToolCalls);
        var omitModel = toolThenAnswerModel(omitModelCalls, omitPrompts, "lookup", "final-after-tool");

        var optionalText = "removable-".repeat(70);
        var omitBudget = new ContextBudgetAdvisor(new ContextBudget(1900, 10, 0),
                p -> p.getInstructions().toString().length(), omitDecisions::add);
        var omitClient = factory()
            .builder("tool-rag-omit",
                    ChatClient.builder(omitModel).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10)))
            .toolResolver(ignored -> List.of(mediumTool))
            .context(omitBudget, ContextSectionSource.of("optional-note", () -> optionalText).omittableUnderBudget(1))
            .advisors(ragAdvisor(0, "rag-fact-beta", omitRetrieves))
            .answerHistory(fixedHistory("prior-q", "prior-a"))
            .build();

        AgentClient.Answer answer = execute(omitClient, AgentRequest.of("check"), streaming);
        assertThat(answer.answer()).isEqualTo("final-after-tool");
        assertThat(omitToolCalls).hasValue(1);
        assertThat(omitModelCalls).hasValue(2);
        assertThat(omitRetrieves).hasValue(2);
        assertThat(omitDecisions).hasSize(2);
        assertThat(omitDecisions.get(0).accepted()).isTrue();
        assertThat(omitDecisions.get(0).omittedSectionIds()).isEmpty();
        assertThat(omitDecisions.get(1).accepted()).isTrue();
        assertThat(omitDecisions.get(1).omittedSectionIds()).containsExactly("optional-note");
        assertThat(omitDecisions.get(1).finalEstimatedInputTokens())
            .isLessThan(omitDecisions.get(1).initialEstimatedInputTokens());
        assertThat(omitPrompts.get(1)).contains("prior-q", "prior-a", "rag-fact-beta", "tool-result-42")
            .doesNotContain(optionalText);
    }

    /** 显式将 RAG 置于工具循环之前（单次检索）：仅检索一次，但工具后续轮次仍携带检索内容并受完整预算检查。 */
    @Test
    void oncePerTurnRagBeforeToolLoopRetrievesOnceAndStillEnforcesBudgetOnSubsequentToolRound() {
        var modelCalls = new AtomicInteger();
        var prompts = new CopyOnWriteArrayList<String>();
        var retrieveCalls = new AtomicInteger();
        var toolCalls = new AtomicInteger();
        var tool = toolCallback("lookup", "tool-value-ok", toolCalls);
        var model = toolThenAnswerModel(modelCalls, prompts, "lookup", "once-rag-done");

        var budget = new ContextBudgetAdvisor(new ContextBudget(4000, 10, 0),
                p -> p.getInstructions().toString().length());
        var onceRag = ragAdvisor(ToolCallingAdvisor.DEFAULT_ORDER - 10, "once-per-turn-doc", retrieveCalls);
        var client = factory()
            .builder("once-rag",
                    ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10)))
            .toolResolver(ignored -> List.of(tool))
            .context(budget)
            .advisors(onceRag)
            .build();

        assertThat(client.answer(AgentRequest.of("check")).answer()).isEqualTo("once-rag-done");
        assertThat(retrieveCalls).hasValue(1);
        assertThat(toolCalls).hasValue(1);
        assertThat(modelCalls).hasValue(2);
        assertThat(prompts.get(0)).contains("once-per-turn-doc");
        assertThat(prompts.get(1)).contains("once-per-turn-doc", "tool-value-ok");
    }

    /** 已知 MemoryAdvisor 同样遵守统一顺序规则：默认 order（工具循环外）有效且计入预算；同序或位于装配/预算之后被拒绝。 */
    @ParameterizedTest
    @EnumSource(IllegalOrderCase.class)
    void rejectsIllegalKnownMemoryAdvisorOrdersAndAllowsDefaultMemoryOrderWithContext(IllegalOrderCase orderCase) {
        var memory = MessageWindowChatMemory.builder().build();
        var modelCalls = new AtomicInteger();
        var model = recordingModel(modelCalls, new CopyOnWriteArrayList<>());
        var budget = new ContextBudgetAdvisor(new ContextBudget(200, 10, 0), p -> p.getContents().length());
        var badMemory = MessageChatMemoryAdvisor.builder(memory).order(orderCase.order).build();

        assertThatIllegalArgumentException()
            .isThrownBy(
                    () -> factory()
                        .builder("bad-mem",
                                ChatClient.builder(model)
                                    .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10)))
                        .context(budget)
                        .advisors(badMemory)
                        .build())
            .withMessageContaining("MemoryAdvisor");

        var dynClient = factory()
            .builder("bad-mem-dyn",
                    ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10)))
            .context(budget)
            .build();
        assertThatThrownBy(
                () -> dynClient.answer(AgentRequest.builder("q").configure(s -> s.advisors(badMemory)).build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage(expectedMessage(orderCase, "MemoryAdvisor"));
        assertThat(modelCalls).hasValue(0);
    }

    @Test
    void defaultMemoryAdvisorOutsideToolLoopIsAllowedWithContextAndCountedByBudget() {
        var memory = MessageWindowChatMemory.builder().build();
        memory.add("conv-1", List.of(new UserMessage("remembered-".repeat(30))));
        var modelCalls = new AtomicInteger();
        var model = recordingModel(modelCalls, new CopyOnWriteArrayList<>());
        var budget = new ContextBudgetAdvisor(new ContextBudget(200, 10, 0), p -> p.getContents().length());
        var defaultMemory = MessageChatMemoryAdvisor.builder(memory).build();

        var client = factory()
            .builder("default-mem",
                    ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10)))
            .context(budget)
            .advisors(defaultMemory)
            .build();

        var req = AgentRequest.builder("q")
            .configure(s -> s.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "conv-1")))
            .build();
        assertThatThrownBy(() -> client.answer(req)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .satisfies(err -> assertThat(err.getCause().getMessage()).contains("context budget exceeded"));
        assertThat(modelCalls).hasValue(0);
    }

    @Test
    void rejectsKnownRagOrMemoryWedgedBetweenCustomToolAdvisorAndManagedToolLoop() {
        var earlyTool = ToolCallingAdvisor.builder().advisorOrder(ToolCallingAdvisor.DEFAULT_ORDER - 10).build();
        var budget = new ContextBudgetAdvisor(new ContextBudget(200, 10, 0), p -> p.getContents().length());
        var managed = ContextAssemblyAdvisor.managedPipeline(budget, List.of());
        var loop = managed.get(1);
        var assembly = managed.get(2);
        var wedgedRag = ragAdvisor(ToolCallingAdvisor.DEFAULT_ORDER - 5, "doc", null);

        assertThatIllegalArgumentException()
            .isThrownBy(() -> AdvisorCompositionValidator
                .validate(List.of(earlyTool, wedgedRag, loop, assembly, budget), true, false))
            .withMessage("RetrievalAugmentationAdvisor must not sit between ToolAdvisor and ManagedToolLoopAdvisor");
    }

    private static AgentClient buildClient(InstallPoint installPoint, ChatModel model, ContextBudgetAdvisor budget,
            RetrievalAugmentationAdvisor rag) {
        var nativeBuilder = ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10));
        if (installPoint == InstallPoint.NATIVE_DEFAULT_ADVISORS) {
            nativeBuilder.defaultAdvisors(rag);
        }
        var builder = factory().builder("rag-valid-" + installPoint, nativeBuilder).context(budget);
        if (installPoint == InstallPoint.PLATFORM_BUILDER_ADVISORS) {
            builder.advisors(rag);
        }
        return builder.build();
    }

    private static AgentRequest buildRequest(InstallPoint installPoint, RetrievalAugmentationAdvisor rag) {
        return switch (installPoint) {
            case NATIVE_DEFAULT_ADVISORS, PLATFORM_BUILDER_ADVISORS -> AgentRequest.of("q");
            case REQUEST_CONFIGURE -> AgentRequest.builder("q").configure(spec -> spec.advisors(rag)).build();
            case REQUEST_PREPARE -> AgentRequest.builder("q")
                .prepare((input, ctx) -> AgentPreparationResult.builder().advisors(List.of(rag)).build())
                .build();
        };
    }

    private static AgentClient.Answer execute(AgentClient client, AgentRequest request, boolean streaming) {
        if (!streaming) {
            return client.answer(request);
        }
        var event = client.answerStream(request)
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5));
        assertThat(event).isNotNull();
        return event.result();
    }

    private static String expectedMessage(IllegalOrderCase orderCase, String advisorName) {
        return switch (orderCase) {
            case AFTER_BUDGET, SAME_AS_BUDGET -> advisorName + " must precede ContextAssemblyAdvisor";
            case BETWEEN_ASSEMBLY_AND_BUDGET, SAME_AS_ASSEMBLY -> advisorName + " must precede ContextAssemblyAdvisor";
            case SAME_AS_TOOL_LOOP -> advisorName + " must not share order with ToolAdvisor";
            case SAME_AS_MANAGED_TOOL_LOOP -> advisorName + " must not share order with ManagedToolLoopAdvisor";
        };
    }

    private static ToolCallback toolCallback(String name, String result, AtomicInteger calls) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            @Override
            public String call(String input) {
                calls.incrementAndGet();
                return result;
            }
        };
    }

    /**
     * R3: 构建期 .context(...) 安装的受管 Tool、Loop、Assembly、Budget 实例在请求期不得被移除或同类型替换，同时保留普通原生
     * Advisor 扩展。
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void managedContextAdvisorsCannotBeRemovedOrReplacedAtRequestTimeWhileNativeAdvisorRemainsAllowed(
            boolean streaming) {
        var strict = new ContextBudgetAdvisor(new ContextBudget(32, 10, 0), p -> p.getContents().length());
        var wide = new ContextBudgetAdvisor(new ContextBudget(1024, 10, 0), p -> p.getContents().length());
        var modelCalls = new AtomicInteger();
        var model = recordingModel(modelCalls, new CopyOnWriteArrayList<>());
        var client = factory().builder("managed-immutable", model)
            .options(ToolCallingChatOptions.builder().maxTokens(10))
            .context(strict, ContextSectionSource.of("state", () -> "s"))
            .build();

        // 1) 替换 Budget
        var swapBudget = AgentRequest.builder("x".repeat(100)).configure(spec -> {
            var advisors = ((DefaultChatClientRequestSpec) spec).getAdvisors();
            advisors.removeIf(ContextBudgetAdvisor.class::isInstance);
            advisors.add(wide);
        }).build();
        assertThatThrownBy(() -> execute(client, swapBudget, streaming)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("managed context advisors must not be replaced");

        // 2) 替换整条 managedPipeline
        var swapPipeline = AgentRequest.builder("x".repeat(100)).configure(spec -> {
            var advisors = ((DefaultChatClientRequestSpec) spec).getAdvisors();
            advisors.clear();
            advisors.addAll(ContextAssemblyAdvisor.managedPipeline(wide, List.of()));
        }).build();
        assertThatThrownBy(() -> execute(client, swapPipeline, streaming)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("managed context advisors must not be replaced");

        // 3) 仅替换 ContextAssemblyAdvisor
        var swapAssembly = AgentRequest.builder("hi").configure(spec -> {
            var advisors = ((DefaultChatClientRequestSpec) spec).getAdvisors();
            advisors.removeIf(ContextAssemblyAdvisor.class::isInstance);
            advisors.add(new ContextAssemblyAdvisor(List.of()));
        }).build();
        assertThatThrownBy(() -> execute(client, swapAssembly, streaming)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("managed context advisors must not be replaced");

        // 4) 仅替换 ToolCallingAdvisor
        var swapTool = AgentRequest.builder("hi").configure(spec -> {
            var advisors = ((DefaultChatClientRequestSpec) spec).getAdvisors();
            advisors.removeIf(org.springframework.ai.chat.client.advisor.api.ToolAdvisor.class::isInstance);
            advisors.add(ToolCallingAdvisor.builder().build());
        }).build();
        assertThatThrownBy(() -> execute(client, swapTool, streaming)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("managed context advisors must not be replaced");

        // 5) 仅替换 ManagedToolLoopAdvisor（从新 pipeline 借用同类型实例）
        var foreignLoop = ContextAssemblyAdvisor.managedPipeline(wide, List.of())
            .stream()
            .filter(ContextAssemblyAdvisor::isManagedToolLoop)
            .findFirst()
            .orElseThrow();
        var swapLoop = AgentRequest.builder("hi").configure(spec -> {
            var advisors = ((DefaultChatClientRequestSpec) spec).getAdvisors();
            advisors.removeIf(ContextAssemblyAdvisor::isManagedToolLoop);
            advisors.add(foreignLoop);
        }).build();
        assertThatThrownBy(() -> execute(client, swapLoop, streaming)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("managed context advisors must not be replaced");

        // 6) 独立构建期 ContextBudgetAdvisor（未走 .context）同样不可被请求期移除或替换
        var standaloneClient = factory().builder("standalone-budget", model)
            .options(ToolCallingChatOptions.builder().maxTokens(10))
            .advisors(strict)
            .build();
        assertThatThrownBy(() -> execute(standaloneClient, swapBudget, streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("ContextBudgetAdvisor must not be replaced");
        var removeBudget = AgentRequest.builder("x".repeat(100))
            .configure(spec -> ((DefaultChatClientRequestSpec) spec).getAdvisors()
                .removeIf(ContextBudgetAdvisor.class::isInstance))
            .build();
        assertThatThrownBy(() -> execute(standaloneClient, removeBudget, streaming))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("ContextBudgetAdvisor must not be removed");

        assertThat(modelCalls).hasValue(0);

        // 7) 合法普通原生 Advisor 扩展仍可在请求期共存并执行
        var nativeHookRan = new AtomicInteger();
        var passthrough = new org.springframework.ai.chat.client.advisor.api.BaseAdvisor() {
            @Override
            public String getName() {
                return "native-ext";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public org.springframework.ai.chat.client.ChatClientRequest before(
                    org.springframework.ai.chat.client.ChatClientRequest req,
                    org.springframework.ai.chat.client.advisor.api.AdvisorChain chain) {
                nativeHookRan.incrementAndGet();
                return req;
            }

            @Override
            public org.springframework.ai.chat.client.ChatClientResponse after(
                    org.springframework.ai.chat.client.ChatClientResponse resp,
                    org.springframework.ai.chat.client.advisor.api.AdvisorChain chain) {
                return resp;
            }
        };
        var okClient = factory().builder("managed-ok-ext", model)
            .options(ToolCallingChatOptions.builder().maxTokens(10))
            .context(wide, ContextSectionSource.of("state", () -> "s"))
            .build();
        var okReq = AgentRequest.builder("hi").configure(spec -> spec.advisors(passthrough)).build();
        assertThat(execute(okClient, okReq, streaming).answer()).isEqualTo("ok");
        assertThat(nativeHookRan).hasValue(1);
    }

    private static ChatModel toolThenAnswerModel(AtomicInteger calls, List<String> prompts, String toolName,
            String finalAnswer) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                int round = calls.incrementAndGet();
                prompts.add(prompt.getInstructions().toString());
                if (round == 1) {
                    var call = new AssistantMessage.ToolCall("call-1", "function", toolName, "{}");
                    return new ChatResponse(List
                        .of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(call)).build())));
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage(finalAnswer))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
    }

    private static AgentAnswerHistory fixedHistory(String priorQuestion, String priorAnswer) {
        return new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
            }

            @Override
            public Session open(AgentRequest request, AgentPreparationContext control) {
                return new Session() {
                    @Override
                    public List<Message> messages() {
                        return List.of(new UserMessage(priorQuestion), new AssistantMessage(priorAnswer));
                    }

                    @Override
                    public void commit(AgentClient.Answer answer, AgentPreparationContext commitControl) {
                    }
                };
            }
        };
    }

}
