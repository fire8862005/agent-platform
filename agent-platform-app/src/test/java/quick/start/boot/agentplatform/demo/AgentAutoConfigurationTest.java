package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRegistry;
import quick.start.boot.agentplatform.springai.MutableAgentRegistry;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentAutoConfiguration;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentAutoConfigurationTest {

    @Test
    void boot4NativeJacksonAssemblesTheExecutorWithoutJackson2Configuration() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AgentAutoConfiguration.class,
                    org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration.class))
            .run(application -> assertThat(application).hasNotFailed()
                .hasSingleBean(tools.jackson.databind.ObjectMapper.class)
                .hasSingleBean(AgentRequestExecutor.class)
                .hasSingleBean(AgentClientFactory.class));
    }

    @Test
    void applicationToolResultPolicyIsAppliedByTheDefaultExecutor() {
        var tool = mock(org.springframework.ai.tool.ToolCallback.class);
        when(tool.getToolDefinition()).thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder()
            .name("business.query")
            .description("query")
            .inputSchema("{}")
            .build());
        when(tool.call("{}")).thenReturn("business-rejected");
        context
            .withBean(quick.start.boot.agentplatform.springai.ToolResultPolicy.class,
                    () -> (callback, result) -> quick.start.boot.agentplatform.core.EvidenceRecord.Status.FAILED)
            .run(application -> {
                assertThat(application).hasNotFailed();
                String value = application.getBean(AgentRequestExecutor.class).call(execution -> {
                    String result = execution.wrap(tool).call("{}");
                    assertThat(execution.evidence().getFirst().status())
                        .isEqualTo(quick.start.boot.agentplatform.core.EvidenceRecord.Status.FAILED);
                    return result;
                });
                assertThat(value).isEqualTo("business-rejected");
            });
    }

    @Test
    void runtimeAndDefaultServiceUseTheSameRegisteredDefaultClient() {
        var events = new java.util.concurrent.CopyOnWriteArrayList<AgentExecutionEvent>();
        context.withBean(ExecutionEventSink.class, () -> events::add).run(application -> {
            assertThat(application).hasSingleBean(AgentRuntime.class).hasSingleBean(AgentRegistry.class);
            var registry = application.getBean(AgentRegistry.class);
            assertThat(application).hasSingleBean(MutableAgentRegistry.class);
            assertThat(registry.find("default")).contains(application.getBean(AgentClient.class));
            when(application.getBean(ChatModel.class).call(any(Prompt.class))).thenReturn(response());
            application.getBean(AgentRuntime.class).answer(AgentRequest.builder("question").agentId("default").build());
            assertThat(events).hasSize(2)
                .allSatisfy(event -> assertThat(event.context().metadata().agentId()).isEqualTo("default"));
        });
    }

    @Test
    void clientBeansAreRegisteredWithoutCreatingDefaultClientWhileKeepingNativeChatClient() {
        context.withUserConfiguration(TwoBusinessAgentsConfiguration.class).run(application -> {
            assertThat(application).hasNotFailed()
                .hasSingleBean(AgentRuntime.class)
                .hasSingleBean(ChatClient.class)
                .doesNotHaveBean("agentClient");
            var registry = application.getBean(AgentRegistry.class);
            assertThat(registry.find("first")).contains(application.getBean("firstAgent", AgentClient.class));
            assertThat(registry.find("second")).contains(application.getBean("secondAgent", AgentClient.class));
            assertThat(registry.find("default")).isEmpty();
        });
    }

    @Test
    void agentsCanBeRegisteredAndRemovedThroughTheRegistryInterfaceAtRuntime() {
        var model = TestChatModels.create();
        context.run(application -> {
            var factory = application.getBean(AgentClientFactory.class);
            var dynamic = factory.builder("dynamic", ChatClient.builder(model)).build();
            var registry = application.getBean(MutableAgentRegistry.class);
            registry.register(dynamic);
            assertThatThrownBy(() -> registry.register(dynamic)).isInstanceOf(IllegalStateException.class)
                .hasMessage("agent already registered: dynamic");
            when(model.call(any(Prompt.class))).thenReturn(response());

            assertThat(application.getBean(AgentRuntime.class)
                .answer(AgentRequest.builder("question").agentId("dynamic").build())
                .answer()).isEqualTo("未经工具查询的模型文本");

            var replacement = factory.builder("dynamic", ChatClient.builder(TestChatModels.create())).build();
            registry.replace(replacement);
            assertThat(registry.find("dynamic")).contains(replacement);
            assertThat(registry.remove("dynamic")).isTrue();
            assertThat(registry.find("dynamic")).isEmpty();
            assertThatThrownBy(() -> registry.replace(dynamic)).isInstanceOf(IllegalStateException.class)
                .hasMessage("agent is not registered: dynamic");
        });
    }

    @Test
    void duplicateClientIdsFailAtStartup() {
        context.withUserConfiguration(DuplicateAgentsConfiguration.class).run(application -> {
            assertThat(application).hasFailed();
            assertThat(application.getStartupFailure()).hasRootCauseMessage("agent already registered: same");
        });
    }

    @Test
    void businessRegistryReplacesTheDefaultRegistryAndSkipsDefaultClientWhileKeepingNativeChatClient() {
        AgentRegistry registry = ignored -> java.util.Optional.empty();
        context.withBean(AgentRegistry.class, () -> registry).run(application -> {
            assertThat(application).hasSingleBean(AgentRuntime.class)
                .hasSingleBean(ChatClient.class)
                .doesNotHaveBean(MutableAgentRegistry.class)
                .doesNotHaveBean(AgentClient.class);
            assertThat(application.getBean(AgentRegistry.class)).isSameAs(registry);
        });
    }

    @Test
    void customExecutorTimeoutsApplyToDefaultAndFactoryAgents() {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofMillis(50), Duration.ofMillis(50),
                Duration.ofMillis(50));
        var executor = new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        context.withBean("businessExecutor", AgentRequestExecutor.class, () -> executor).run(application -> {
            assertThat(application).hasSingleBean(AgentRequestExecutor.class).doesNotHaveBean("agentRequestExecutor");
            ChatModel model = application.getBean(ChatModel.class);
            when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
                new java.util.concurrent.CountDownLatch(1).await(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                return response();
            });
            when(model.stream(any(Prompt.class))).thenReturn(Flux.never());
            var explicit = application.getBean(AgentClientFactory.class)
                .builder("explicit", application.getBean(ChatClient.class).mutate())
                .build();
            for (var agent : List.of(application.getBean(AgentClient.class), explicit)) {
                assertThatThrownBy(() -> agent.answer(AgentRequest.builder("查询").build()))
                    .isInstanceOf(AgentExecutionException.class)
                    .hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class);
                assertThatThrownBy(() -> agent.answerStream(AgentRequest.builder("查询").build())
                    .collectList()
                    .block(Duration.ofSeconds(2))).isInstanceOf(AgentExecutionException.class)
                    .hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class);
            }
        });
    }

    @Test
    void suppliedExecutorCanAssembleTheFactoryWithoutAnObjectMapperBean() {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(AgentAutoConfiguration.class))
            .withBean(AgentRequestExecutor.class, () -> executor)
            .withBean(ChatClient.class, () -> ChatClient.builder(TestChatModels.create()).build())
            .run(application -> assertThat(application).hasNotFailed()
                .doesNotHaveBean(ObjectMapper.class)
                .hasSingleBean(AgentClientFactory.class)
                .hasSingleBean(AgentClient.class));
    }

    @Test
    void toolBeansAreNotImplicitlyExposedAndMultipleClientsNeedExplicitBinding() {
        context.withBean(org.springframework.ai.tool.ToolCallbackProvider.class, () -> {
            var callback = mock(org.springframework.ai.tool.ToolCallback.class);
            when(callback.getToolDefinition())
                .thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder()
                    .name("unbound.query")
                    .description("unbound")
                    .inputSchema("{}")
                    .build());
            return org.springframework.ai.tool.ToolCallbackProvider.from(callback);
        }).run(application -> {
            assertThat(application).hasSingleBean(AgentClientFactory.class);
            assertThat(application.getBean(AgentToolResolver.class)
                .resolve(new quick.start.boot.agentplatform.springai.AgentToolRequest("question", Map.of()))).isEmpty();
        });
        context.withBean("firstClient", ChatClient.class, () -> ChatClient.builder(TestChatModels.create()).build())
            .withBean("secondClient", ChatClient.class, () -> ChatClient.builder(TestChatModels.create()).build())
            .run(application -> assertThat(application).hasNotFailed()
                .doesNotHaveBean(AgentClient.class)
                .hasSingleBean(AgentClientFactory.class));
    }

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AgentAutoConfiguration.class, ChatClientAutoConfiguration.class,
                ToolCallingAutoConfiguration.class, JacksonAutoConfiguration.class))
        .withBean(ChatModel.class, () -> TestChatModels.create());

    @Test
    void platformIsDiscoverableWithoutComponentScanning() {
        var candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates();
        assertThat(candidates).contains(AgentAutoConfiguration.class.getName());
        context.withPropertyValues("agent.system-prompt=platform-default").run(application -> {
            assertThat(application).hasSingleBean(ChatClient.class)
                .hasSingleBean(AgentClient.class)
                .hasSingleBean(ToolExecutionExceptionProcessor.class);
            ChatModel model = application.getBean(ChatModel.class);
            when(model.call(any(Prompt.class))).thenReturn(response());
            application.getBean(AgentClient.class).answer(AgentRequest.builder("查询").build());
            var prompt = ArgumentCaptor.forClass(Prompt.class);
            verify(model).call(prompt.capture());
            assertThat(prompt.getValue().getSystemMessage().getText()).isEqualTo("platform-default");
        });
    }

    @Test
    void applicationClientOverridesDefaultsForSyncAndStreamingWithoutBypassingEvidence() {
        context.withUserConfiguration(BusinessClientConfiguration.class)
            .withPropertyValues("agent.system-prompt=must-not-overwrite-business")
            .run(application -> {
                assertThat(application).hasSingleBean(ChatClient.class).doesNotHaveBean("agentChatClient");
                ChatModel model = application.getBean(ChatModel.class);
                when(model.call(any(Prompt.class))).thenReturn(response());
                when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response()));
                AgentClient agent = application.getBean(AgentClient.class);
                assertThat(agent.answer(AgentRequest.builder("查询").build()).evidenceStatus().name())
                    .isEqualTo("NO_SOURCE");
                var chunks = agent.answerStream(AgentRequest.builder("查询").build()).collectList().block();
                assertThat(chunks).hasSize(3);
                assertThat(chunks.getFirst()).isInstanceOf(AgentStreamEvent.Start.class);
                assertThat(chunks.get(1)).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                        delta -> assertThat(delta.text()).isEqualTo("未经工具查询的模型文本"));
                assertThat(chunks.getFirst().executionId()).isEqualTo(chunks.getLast().executionId());
                assertThat(chunks.getLast()).isInstanceOfSatisfying(AgentStreamEvent.Complete.class,
                        complete -> assertThat(complete.result().evidenceStatus().name()).isEqualTo("NO_SOURCE"));
                var sync = ArgumentCaptor.forClass(Prompt.class);
                var stream = ArgumentCaptor.forClass(Prompt.class);
                verify(model).call(sync.capture());
                verify(model).stream(stream.capture());
                assertThat(sync.getValue().getSystemMessage().getText()).isEqualTo("business-system");
                assertThat(stream.getValue().getSystemMessage().getText()).isEqualTo("business-system");
            });
    }

    @Test
    void applicationServiceAndExceptionProcessorTakePrecedence() {
        context.withUserConfiguration(BusinessServiceConfiguration.class).run(application -> {
            assertThat(application).hasSingleBean(ChatClient.class)
                .hasSingleBean(AgentClient.class)
                .doesNotHaveBean("agentClient")
                .hasSingleBean(ToolExecutionExceptionProcessor.class)
                .doesNotHaveBean("toolExecutionExceptionProcessor");
            assertThat(application.getBean(AgentClient.class)).isSameAs(application.getBean("businessAgentService"));
            assertThat(application.getBean(AgentRegistry.class).find("business"))
                .contains(application.getBean(AgentClient.class));
        });
    }

    @Test
    void applicationToolResolverTakesPrecedence() {
        context.withUserConfiguration(BusinessToolResolverConfiguration.class).run(application -> {
            assertThat(application).hasSingleBean(AgentToolResolver.class).doesNotHaveBean("agentToolResolver");
            assertThat(application.getBean(AgentToolResolver.class))
                .isSameAs(application.getBean("businessToolResolver"));
        });
    }

    @Test
    void applicationEvidencePolicyReplacesDefaultAndControlsBothDeliveryModes() {
        context.withUserConfiguration(BusinessEvidenceConfiguration.class).run(application -> {
            assertThat(application).hasSingleBean(EvidencePolicy.class).doesNotHaveBean("evidencePolicy");
            ChatModel model = application.getBean(ChatModel.class);
            when(model.call(any(Prompt.class))).thenReturn(response());
            when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response()));
            var agent = application.getBean(AgentClient.class);
            var sync = agent.answer(AgentRequest.builder("查询").build());
            var stream = agent.answerStream(AgentRequest.builder("查询").build())
                .ofType(AgentStreamEvent.Complete.class)
                .blockLast()
                .result();
            for (var result : List.of(sync, stream)) {
                assertThat(result.answer()).isEqualTo("业务审核未通过");
                assertThat(result.notice()).isEqualTo("自定义审核策略");
                assertThat(result.evidenceStatus())
                    .isEqualTo(quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.BLOCKED);
                assertThat(result.executionId()).isNotBlank();
            }
        });
    }

    @Test
    void missingModelDoesNotCreateAnUnusableChatService() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AgentAutoConfiguration.class, JacksonAutoConfiguration.class))
            .run(application -> assertThat(application).hasNotFailed()
                .doesNotHaveBean(ChatClient.class)
                .doesNotHaveBean(AgentClient.class)
                .hasSingleBean(AgentRequestExecutor.class));
    }

    @Test
    void nativeToolExceptionConfigurationIsRespected() {
        context.run(application -> assertThat(
                application.getBean(org.springframework.ai.model.tool.autoconfigure.ToolCallingProperties.class)
                    .isThrowExceptionOnError())
            .isFalse());
        context.withPropertyValues("spring.ai.tools.throw-exception-on-error=true")
            .run(application -> assertThat(
                    application.getBean(org.springframework.ai.model.tool.autoconfigure.ToolCallingProperties.class)
                        .isThrowExceptionOnError())
                .isTrue());
    }

    @Test
    void defaultClientDoesNotAddABusinessSystemPrompt() {
        context.run(application -> {
            ChatModel model = application.getBean(ChatModel.class);
            when(model.call(any(Prompt.class))).thenReturn(response());
            application.getBean(AgentClient.class).answer(AgentRequest.builder("问候").build());
            var prompt = ArgumentCaptor.forClass(Prompt.class);
            verify(model).call(prompt.capture());
            assertThat(prompt.getValue().getSystemMessage().getText()).isEmpty();
        });
    }

    private static ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("未经工具查询的模型文本"))));
    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessClientConfiguration {

        @Bean
        ChatClient businessClient(ChatClient.Builder builder) {
            return builder.defaultSystem("business-system").build();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessEvidenceConfiguration {

        @Bean
        EvidencePolicy businessEvidencePolicy() {
            return new EvidencePolicy() {
                @Override
                public AgentClient.Answer evaluate(String answer,
                        quick.start.boot.agentplatform.core.EvidenceTrace trace, String executionId) {
                    return new AgentClient.Answer("业务审核未通过",
                            quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.BLOCKED, "自定义审核策略",
                            trace.snapshot(), executionId);
                }
            };
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessServiceConfiguration {

        @Bean
        AgentClient businessAgentService() {
            var client = mock(AgentClient.class);
            when(client.id()).thenReturn("business");
            return client;
        }

        @Bean
        ToolExecutionExceptionProcessor businessExceptionProcessor() {
            return mock(ToolExecutionExceptionProcessor.class);
        }

        @Bean
        EvidencePolicy businessEvidencePolicy() {
            return new EvidencePolicy();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessToolResolverConfiguration {

        @Bean
        AgentToolResolver businessToolResolver() {
            return request -> List.of();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class TwoBusinessAgentsConfiguration {

        @Bean
        AgentClient firstAgent(AgentClientFactory factory, ChatClient.Builder builder) {
            return factory.builder("first", builder).build();
        }

        @Bean
        AgentClient secondAgent(AgentClientFactory factory, ChatClient.Builder builder) {
            return factory.builder("second", builder).build();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class DuplicateAgentsConfiguration {

        @Bean
        AgentClient firstAgent(AgentClientFactory factory, ChatClient.Builder builder) {
            return factory.builder("same", builder).build();
        }

        @Bean
        AgentClient secondAgent(AgentClientFactory factory, ChatClient.Builder builder) {
            return factory.builder("same", builder).build();
        }

    }

}
