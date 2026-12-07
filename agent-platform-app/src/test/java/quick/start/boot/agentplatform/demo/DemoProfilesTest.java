package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.demo.config.DemoClientConfiguration;
import quick.start.boot.agentplatform.demo.config.DemoEvidenceConfiguration;
import quick.start.boot.agentplatform.demo.config.DemoToolRoutingConfiguration;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentToolRequest;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.config.AgentAutoConfiguration;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DemoProfilesTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AgentAutoConfiguration.class, ChatClientAutoConfiguration.class,
                JacksonAutoConfiguration.class))
        .withUserConfiguration(DemoEvidenceConfiguration.class, DemoToolRoutingConfiguration.class,
                DemoClientConfiguration.class)
        .withBean(ChatModel.class, () -> TestChatModels.create())
        .withBean("localCustomerTools", ToolCallbackProvider.class, () -> provider("local.query"))
        .withBean("remoteCustomerTools", ToolCallbackProvider.class, () -> provider("remote.query"));

    @Test
    void defaultDemoExplicitlyBindsItsOwnProvidersAndUsesFrameworkPolicy() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            var resolver = application.getBean(AgentToolResolver.class);
            assertThat(resolver.resolve(new AgentToolRequest("问候", Map.of())))
                .extracting(tool -> tool.getToolDefinition().name())
                .containsExactlyInAnyOrder("local.query", "remote.query");
            var model = application.getBean(ChatModel.class);
            when(model.call(any(Prompt.class))).thenReturn(response());
            var answer = application.getBean(AgentClient.class).answer(AgentRequest.builder("问候").build());
            assertThat(answer.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.NO_SOURCE);
            assertThat(answer.answer()).isEqualTo("模型回答");
        });
    }

    @Test
    void optionalPoliciesControlSyncAndStreamingWithoutLeakingRejectedText() {
        for (String profile : List.of("strict-evidence", "review-policy")) {
            context.withPropertyValues("spring.profiles.active=" + profile).run(application -> {
                assertThat(application).hasNotFailed();
                var model = application.getBean(ChatModel.class);
                when(model.call(any(Prompt.class))).thenReturn(response());
                when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response()));
                var agent = application.getBean(AgentClient.class);
                assertThat(agent.answer(AgentRequest.builder("问候").build()).evidenceStatus())
                    .isEqualTo(AnswerEvidenceStatus.BLOCKED);
                var chunks = agent.answerStream(AgentRequest.builder("问候").build()).collectList().block();
                assertThat(chunks).hasSize(2).noneMatch(event -> event instanceof AgentStreamEvent.Delta);
                assertThat(chunks.getLast()).isInstanceOfSatisfying(AgentStreamEvent.Complete.class,
                        complete -> assertThat(complete.result().evidenceStatus())
                            .isEqualTo(AnswerEvidenceStatus.BLOCKED));
            });
        }
    }

    @Test
    void groupedRoutingSelectsOneProviderAndUnknownGroupsSelectNothing() {
        context.withPropertyValues("spring.profiles.active=grouped-tools").run(application -> {
            assertThat(application).hasNotFailed();
            var resolver = application.getBean(AgentToolResolver.class);
            for (String group : List.of("local", "remote")) {
                assertThat(resolver.resolve(new AgentToolRequest("查询", Map.of("toolGroup", group))))
                    .extracting(tool -> tool.getToolDefinition().name())
                    .containsExactly(group + ".query");
            }
            assertThat(resolver.resolve(new AgentToolRequest("查询", Map.of("toolGroup", "unknown")))).isEmpty();
            assertThat(resolver.resolve(new AgentToolRequest("查询", Map.of()))).isEmpty();
        });
    }

    @Test
    void customSseDoesNotForwardClientToolGroupInGroupedProfile() {
        context.withPropertyValues("spring.profiles.active=grouped-tools").run(application -> {
            var model = application.getBean(ChatModel.class);
            when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response()));
            var sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));
            var http = MockMvcBuilders
                .standaloneSetup(new CustomStreamController(application.getBean(AgentClient.class), sse,
                        new DemoSseEventMapper()))
                .build();
            var stream = http
                .perform(post("/api/examples/text/custom-stream").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"hello\",\"toolGroup\":\"remote\"}"))
                .andReturn();
            var body = http.perform(asyncDispatch(stream)).andExpect(status().isOk()).andReturn();
            assertThat(body.getResponse().getContentAsString()).contains("event:finished");
            var prompt = ArgumentCaptor.forClass(Prompt.class);
            verify(model).stream(prompt.capture());
            assertThat(((ToolCallingChatOptions) prompt.getValue().getOptions()).getToolCallbacks()).isEmpty();
        });
    }

    @Test
    void customRoutingUsesExplicitContextRegardlessOfMessage() {
        context.withPropertyValues("spring.profiles.active=custom-routing").run(application -> {
            assertThat(application).hasNotFailed();
            var resolver = application.getBean(AgentToolResolver.class);
            assertThat(resolver.resolve(new AgentToolRequest("远程查询", Map.of("toolGroup", "local"))))
                .extracting(tool -> tool.getToolDefinition().name())
                .containsExactly("local.query");
            assertThat(resolver.resolve(new AgentToolRequest("本地查询", Map.of()))).isEmpty();
            assertThat(resolver.resolve(new AgentToolRequest("远程查询", Map.of("toolGroup", "unknown")))).isEmpty();
            assertThat(resolver.resolve(new AgentToolRequest("未分类", Map.of()))).isEmpty();
        });
    }

    @Test
    void bothRoutingProfilesExposeOnlyOneResolver() {
        context.withPropertyValues("spring.profiles.active=grouped-tools,custom-routing").run(application -> {
            assertThat(application).hasNotFailed().hasSingleBean(AgentToolResolver.class);
        });
    }

    @Test
    void businessClientDefaultsAreUsedAndNativeRequestSettingsCanOverrideThem() {
        context.withPropertyValues("spring.profiles.active=custom-client", "agent.system-prompt=unused-platform-prompt")
            .run(application -> {
                assertThat(application).hasNotFailed().doesNotHaveBean("agentChatClient");
                var model = application.getBean(ChatModel.class);
                when(model.call(any(Prompt.class))).thenReturn(response());
                var agent = application.getBean(AgentClient.class);
                agent.answer(AgentRequest.builder("默认").build());
                agent.answer(AgentRequest.builder("覆盖")
                    .configure(request -> request.system("本次 system")
                        .options(org.springframework.ai.chat.prompt.ChatOptions.builder().temperature(0.1)))
                    .build());
                var captor = ArgumentCaptor.forClass(Prompt.class);
                verify(model, times(2)).call(captor.capture());
                assertThat(captor.getAllValues().getFirst().getSystemMessage().getText()).contains("演示业务助手");
                assertThat(captor.getAllValues().getFirst().getOptions().getTemperature()).isEqualTo(0.2);
                assertThat(captor.getAllValues().getLast().getSystemMessage().getText()).isEqualTo("本次 system");
                assertThat(captor.getAllValues().getLast().getOptions().getTemperature()).isEqualTo(0.1);
            });
    }

    private ToolCallbackProvider provider(String name) {
        var callback = mock(ToolCallback.class);
        when(callback.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        return ToolCallbackProvider.from(callback);
    }

    private ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("模型回答"))));
    }

}
