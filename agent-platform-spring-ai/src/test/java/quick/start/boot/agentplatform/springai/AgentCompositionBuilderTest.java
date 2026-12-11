package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 步骤 2 组合 Builder 行为测试：最小创建、克隆隔离、按需安装、冲突拦截与全入口覆盖。 */
class AgentCompositionBuilderTest {

    private static AgentClientFactory factory() {
        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties);
    }

    private static ChatModel echoModel(String reply) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
    }

    @Test
    void minimalBuilderSupportsAllDeliveryEntrypointsAndExposesId() {
        var model = echoModel("{\"value\":\"ok\"}");
        var client = factory().builder("minimal", ChatClient.builder(model)).build();

        assertThat(client.id()).isEqualTo("minimal");
        assertThat(client.answer(AgentRequest.of("hello")).answer()).isEqualTo("{\"value\":\"ok\"}");
        assertThat(client.answerStream(AgentRequest.of("hello")).blockLast())
            .isInstanceOf(AgentStreamEvent.Complete.class);
        assertThat(client.entity(AgentRequest.of("hello"), Payload.class)).isEqualTo(new Payload("ok"));
        assertThat(client.chatResponse(AgentRequest.of("hello")).chatResponse().getResult().getOutput().getText())
            .isEqualTo("{\"value\":\"ok\"}");
        assertThat(client.chatResponseStream(AgentRequest.of("hello"))
            .blockLast()
            .chatResponse()
            .getResult()
            .getOutput()
            .getText()).isEqualTo("{\"value\":\"ok\"}");
    }

    @Test
    void builderClonesNativeBuilderSoSubsequentExternalMutationsDoNotLeak() {
        var prompts = new java.util.ArrayList<String>();
        ChatModel model = prompt -> {
            prompts.add(prompt.getContents());
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
        };
        var shared = ChatClient.builder(model).defaultSystem("initial-system");
        var first = factory().builder("first", shared).build();
        shared.defaultSystem("mutated-system");
        var second = factory().builder("second", shared).build();

        first.answer(AgentRequest.of("q1"));
        second.answer(AgentRequest.of("q2"));

        assertThat(prompts.get(0)).contains("initial-system").doesNotContain("mutated-system");
        assertThat(prompts.get(1)).contains("mutated-system");
    }

    @Test
    void rejectsNonIsolatedOrNullCloneAndUnsupportedChatClientImplementations() {
        var factory = factory();
        var nullClone = mock(ChatClient.Builder.class);
        when(nullClone.clone()).thenReturn(null);
        assertThatThrownBy(() -> factory.builder("bad-null", nullClone)).isInstanceOf(NullPointerException.class);

        var sameClone = mock(ChatClient.Builder.class);
        when(sameClone.clone()).thenReturn(sameClone);
        assertThatIllegalArgumentException().isThrownBy(() -> factory.builder("bad-same", sameClone));

        var customClient = mock(ChatClient.class);
        var customSpec = mock(ChatClient.ChatClientRequestSpec.class);
        when(customClient.prompt()).thenReturn(customSpec);
        var isolatedBuilder = mock(ChatClient.Builder.class);
        var clone = mock(ChatClient.Builder.class);
        when(isolatedBuilder.clone()).thenReturn(clone);
        when(clone.build()).thenReturn(customClient);
        assertThatIllegalArgumentException().isThrownBy(() -> factory.builder("unsupported", isolatedBuilder).build())
            .withMessageContaining("unsupported ChatClient");
    }

    @Test
    void contextInstallsBudgetAndSourcesAndRunsOrderedWithBusinessAdvisors() {
        var model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                assertThat(prompt.getContents()).contains("ctx-section", "question");
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
        var advisorCalls = new AtomicInteger();
        var customAdvisor = new CallAdvisor() {
            @Override
            public String getName() {
                return "custom";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
                advisorCalls.incrementAndGet();
                return chain.nextCall(request);
            }
        };
        var budget = new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100),
                prompt -> prompt.getContents().length());
        var client = factory()
            .builder("ctx-agent",
                    ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(100)))
            .context(budget, ContextSectionSource.of("sec", () -> "ctx-section"))
            .advisors(customAdvisor)
            .build();

        assertThat(client.answer(AgentRequest.of("question")).answer()).isEqualTo("ok");
        assertThat(advisorCalls).hasValue(1);
    }

    @Test
    void rejectsDuplicateContextAndDuplicateBuiltInAdvisorsAtBuildAndRequestTime() {
        var factory = factory();
        var model = echoModel("ok");
        var budget1 = new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100), p -> 10);
        var budget2 = new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100), p -> 10);

        // 1. Same Builder calling .context twice
        assertThatIllegalStateException()
            .isThrownBy(() -> factory.builder("dup-ctx", ChatClient.builder(model)).context(budget1).context(budget2));

        // 2. Native Builder already has ContextBudgetAdvisor + .context(budget)
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory.builder("dup-ext-budget", ChatClient.builder(model).defaultAdvisors(budget1))
                .context(budget2)
                .build());

        // 3. Native Builder already has ToolCallingAdvisor + .context(budget)
        assertThatIllegalArgumentException().isThrownBy(() -> factory
            .builder("dup-tool-loop", ChatClient.builder(model).defaultAdvisors(ToolCallingAdvisor.builder().build()))
            .context(budget1)
            .build());

        // 4. Request-time configure adding second ContextBudgetAdvisor
        var client = factory
            .builder("req-dup-budget",
                    ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(100)))
            .context(budget1)
            .build();
        var badRequest = AgentRequest.builder("hello").configure(spec -> spec.advisors(budget2)).build();
        assertThatThrownBy(() -> client.answer(badRequest)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void applyCustomizerAndToolsResolverWorkWithoutScanningOtherAgents() {
        var toolCalls = new AtomicInteger();
        var tool = new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("ping").description("ping").inputSchema("{}").build();
            }

            @Override
            public String call(String input) {
                toolCalls.incrementAndGet();
                return "pong";
            }
        };
        ChatModel model = prompt -> {
            var options = (ToolCallingChatOptions) prompt.getOptions();
            if (options.getToolCallbacks().isEmpty()) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("no-tools"))));
            }
            options.getToolCallbacks().getFirst().call("{}");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("used-tool"))));
        };
        var withTools = factory().builder("with-tools", ChatClient.builder(model))
            .apply(b -> b.toolResolver(ignored -> List.of(tool)))
            .build();
        var withoutTools = factory().builder("no-tools", ChatClient.builder(model)).build();

        assertThat(withTools.answer(AgentRequest.of("hi")).answer()).isEqualTo("used-tool");
        assertThat(withoutTools.answer(AgentRequest.of("hi")).answer()).isEqualTo("no-tools");
        assertThat(toolCalls).hasValue(1);
    }

    @Test
    void nonDefaultRequestSpecRejectsPreparedNativeSlotsAndAcceptsEmptyPreparation() {
        var spec = org.mockito.Mockito.mock(ChatClient.ChatClientRequestSpec.class, org.mockito.Mockito.RETURNS_SELF);
        var client = org.mockito.Mockito.mock(ChatClient.class);
        org.mockito.Mockito.when(client.prompt()).thenReturn(spec);
        var config = new AgentClientConfig("custom", client, ignored -> List.of(), new EvidencePolicy(),
                AgentExecutionPolicy.INHERIT, false, null);
        var context = new AgentRequestContext("custom", ignored -> List.of(), new ObjectMapper());

        assertThat(PreparedRequestAssembly.assemble(config,
                AgentRequest.builder("q").prepare((i, c) -> AgentPreparationResult.empty()).build(), context))
            .isSameAs(spec);
        for (var prepared : List.of(
                AgentPreparationResult.builder()
                    .system(new org.springframework.ai.chat.messages.SystemMessage("s"))
                    .build(),
                AgentPreparationResult.builder()
                    .user(new org.springframework.ai.chat.messages.UserMessage("u"))
                    .build(),
                AgentPreparationResult.builder()
                    .options(org.springframework.ai.chat.prompt.ChatOptions.builder().temperature(0.2).build())
                    .build(),
                AgentPreparationResult.builder()
                    .advisors(List
                        .of(org.mockito.Mockito.mock(org.springframework.ai.chat.client.advisor.api.Advisor.class)))
                    .build())) {
            assertThatIllegalArgumentException().isThrownBy(() -> PreparedRequestAssembly.assemble(config,
                    AgentRequest.builder("q").prepare((i, c) -> prepared).build(), context));
        }
    }

    record Payload(String value) {
    }

}
