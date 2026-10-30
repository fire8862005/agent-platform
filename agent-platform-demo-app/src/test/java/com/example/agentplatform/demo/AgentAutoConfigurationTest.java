package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentRequest;
import com.example.agentplatform.core.AgentExecutionEvent;
import com.example.agentplatform.core.ExecutionEventSink;
import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentChatServiceFactory;
import com.example.agentplatform.springai.AgentStreamEvent;
import com.example.agentplatform.springai.AgentRequestExecutor;
import com.example.agentplatform.springai.AgentToolResolver;
import com.example.agentplatform.springai.AgentExecutionException;
import com.example.agentplatform.springai.AgentDefinition;
import com.example.agentplatform.springai.AgentRegistry;
import com.example.agentplatform.springai.AgentRuntime;
import com.example.agentplatform.springai.InMemoryAgentRegistry;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.config.AgentAutoConfiguration;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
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
    void applicationToolResultPolicyIsAppliedByTheDefaultExecutor() {
        var tool = mock(org.springframework.ai.tool.ToolCallback.class);
        when(tool.getToolDefinition()).thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder()
            .name("business.query")
            .description("query")
            .inputSchema("{}")
            .build());
        when(tool.call("{}")).thenReturn("business-rejected");
        context
            .withBean(com.example.agentplatform.springai.ToolResultPolicy.class,
                    () -> (callback, result) -> com.example.agentplatform.core.EvidenceRecord.Status.FAILED)
            .run(application -> {
                assertThat(application).hasNotFailed();
                String value = application.getBean(AgentRequestExecutor.class).call(execution -> {
                    String result = execution.wrap(tool).call("{}");
                    assertThat(execution.evidence().getFirst().status())
                        .isEqualTo(com.example.agentplatform.core.EvidenceRecord.Status.FAILED);
                    return result;
                });
                assertThat(value).isEqualTo("business-rejected");
            });
    }

    @Test
    void runtimeAndDefaultServiceUseTheSameRegisteredDefaultDefinition() {
        var events = new java.util.concurrent.CopyOnWriteArrayList<AgentExecutionEvent>();
        context.withBean(ExecutionEventSink.class, () -> events::add).run(application -> {
            assertThat(application).hasSingleBean(AgentRuntime.class).hasSingleBean(AgentRegistry.class);
            var registry = application.getBean(InMemoryAgentRegistry.class);
            assertThat(registry.find("default")).contains(application.getBean(AgentDefinition.class));
            when(application.getBean(ChatModel.class).call(any(Prompt.class))).thenReturn(response());
            application.getBean(AgentRuntime.class).answer(AgentRequest.builder("question").agentId("default").build());
            assertThat(events).hasSize(2)
                .allSatisfy(event -> assertThat(event.context().metadata().agentId()).isEqualTo("default"));
        });
    }

    @Test
    void definitionBeansAreRegisteredWithoutAnExtraRegistryConfiguration() {
        var client = ChatClient.builder(mock(ChatModel.class)).build();
        var first = AgentDefinition.builder("first", client).build();
        var second = AgentDefinition.builder("second", client).build();
        context.withBean("firstDefinition", AgentDefinition.class, () -> first)
            .withBean("secondDefinition", AgentDefinition.class, () -> second)
            .run(application -> {
                assertThat(application).hasNotFailed()
                    .hasSingleBean(AgentRuntime.class)
                    .doesNotHaveBean(AgentChatService.class);
                var registry = application.getBean(AgentRegistry.class);
                assertThat(registry.find("first")).contains(first);
                assertThat(registry.find("second")).contains(second);
                assertThat(registry.find("default")).isEmpty();
            });
    }

    @Test
    void duplicateDefinitionIdsFailAtStartup() {
        var client = ChatClient.builder(mock(ChatModel.class)).build();
        context
            .withBean("firstDefinition", AgentDefinition.class, () -> AgentDefinition.builder("same", client).build())
            .withBean("secondDefinition", AgentDefinition.class, () -> AgentDefinition.builder("same", client).build())
            .run(application -> {
                assertThat(application).hasFailed();
                assertThat(application.getStartupFailure()).hasRootCauseMessage("agent already registered: same");
            });
    }

    @Test
    void businessRegistryReplacesTheDefaultRegistry() {
        AgentRegistry registry = ignored -> java.util.Optional.empty();
        context.withBean(AgentRegistry.class, () -> registry).run(application -> {
            assertThat(application).hasSingleBean(AgentRuntime.class).doesNotHaveBean(InMemoryAgentRegistry.class);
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
            var explicit = application.getBean(AgentChatServiceFactory.class)
                .create(application.getBean(AgentDefinition.class));
            for (var agent : List.of(application.getBean(AgentChatService.class), explicit)) {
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
            .withBean(ChatClient.class, () -> ChatClient.builder(mock(ChatModel.class)).build())
            .run(application -> assertThat(application).hasNotFailed()
                .doesNotHaveBean(ObjectMapper.class)
                .hasSingleBean(AgentChatServiceFactory.class)
                .hasSingleBean(AgentChatService.class));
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
            assertThat(application).hasSingleBean(AgentChatServiceFactory.class);
            assertThat(application.getBean(AgentToolResolver.class)
                .resolve(new com.example.agentplatform.springai.AgentToolRequest("question", Map.of()))).isEmpty();
        });
        context.withBean("firstClient", ChatClient.class, () -> ChatClient.builder(mock(ChatModel.class)).build())
            .withBean("secondClient", ChatClient.class, () -> ChatClient.builder(mock(ChatModel.class)).build())
            .run(application -> assertThat(application).hasNotFailed()
                .doesNotHaveBean(AgentChatService.class)
                .hasSingleBean(AgentChatServiceFactory.class));
    }

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AgentAutoConfiguration.class, ChatClientAutoConfiguration.class,
                ToolCallingAutoConfiguration.class, JacksonAutoConfiguration.class))
        .withBean(ChatModel.class, () -> mock(ChatModel.class));

    @Test
    void platformIsDiscoverableWithoutComponentScanning() {
        var candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates();
        assertThat(candidates).contains(AgentAutoConfiguration.class.getName());
        context.withPropertyValues("agent.system-prompt=platform-default").run(application -> {
            assertThat(application).hasSingleBean(ChatClient.class)
                .hasSingleBean(AgentChatService.class)
                .hasSingleBean(ToolExecutionExceptionProcessor.class);
            ChatModel model = application.getBean(ChatModel.class);
            when(model.call(any(Prompt.class))).thenReturn(response());
            application.getBean(AgentChatService.class).answer(AgentRequest.builder("查询").build());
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
                AgentChatService agent = application.getBean(AgentChatService.class);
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
            assertThat(application).hasSingleBean(AgentChatService.class)
                .doesNotHaveBean("agentChatService")
                .hasSingleBean(ToolExecutionExceptionProcessor.class)
                .doesNotHaveBean("toolExecutionExceptionProcessor");
            assertThat(application.getBean(AgentChatService.class))
                .isSameAs(application.getBean("businessAgentService"));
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
            var agent = application.getBean(AgentChatService.class);
            var sync = agent.answer(AgentRequest.builder("查询").build());
            var stream = agent.answerStream(AgentRequest.builder("查询").build())
                .ofType(AgentStreamEvent.Complete.class)
                .blockLast()
                .result();
            for (var result : List.of(sync, stream)) {
                assertThat(result.answer()).isEqualTo("业务审核未通过");
                assertThat(result.notice()).isEqualTo("自定义审核策略");
                assertThat(result.evidenceStatus())
                    .isEqualTo(com.example.agentplatform.springai.AnswerEvidenceStatus.BLOCKED);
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
                .doesNotHaveBean(AgentChatService.class)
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
            application.getBean(AgentChatService.class).answer(AgentRequest.builder("问候").build());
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
                public AgentChatService.Answer evaluate(String answer,
                        com.example.agentplatform.core.EvidenceTrace trace, String executionId) {
                    return new AgentChatService.Answer("业务审核未通过",
                            com.example.agentplatform.springai.AnswerEvidenceStatus.BLOCKED, "自定义审核策略",
                            trace.snapshot(), executionId);
                }
            };
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessServiceConfiguration {

        @Bean
        AgentChatService businessAgentService() {
            return mock(AgentChatService.class);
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

}
