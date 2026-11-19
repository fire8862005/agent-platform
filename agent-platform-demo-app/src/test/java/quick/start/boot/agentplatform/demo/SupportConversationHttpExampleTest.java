package quick.start.boot.agentplatform.demo;

import io.micrometer.observation.ObservationRegistry;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentConversations;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentToolGroupRegistry;
import quick.start.boot.agentplatform.springai.AgentToolGroupResolver;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.web.AgentPublicAnswer;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SupportConversationHttpExampleTest {

    private static final String TOOL_GROUP = "toolGroup";

    @TempDir
    Path workspace;

    @Test
    void reopensJdbcHistoryAndIsolatesToolPermissionsForUsersWithSameExternalId() throws Exception {
        var prompts = new CopyOnWriteArrayList<PromptObservation>();
        var first = open(prompts);
        first.perform(post("/support").contentType(MediaType.APPLICATION_JSON).content(body("not authorized")))
            .andExpect(status().isUnauthorized());
        assertThat(prompts).isEmpty();
        var sync = first
            .perform(post("/support").principal(() -> "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("alice first turn")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(sync).contains("support answer").doesNotContain("evidence\"", "private result", "private argument");

        var restarted = open(prompts);
        assertPublicStream(restarted, "alice", "alice follow-up");
        var reopened = open(prompts);
        reopened
            .perform(post("/support").principal(() -> "bob")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("bob first turn")))
            .andExpect(status().isOk());
        assertPublicStream(reopened, "bob", "bob follow-up");
        reopened
            .perform(post("/support").principal(() -> "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("alice third turn")))
            .andExpect(status().isOk());
        assertThat(prompts.get(0).messages()).containsExactly("alice first turn");
        assertThat(prompts.get(1).messages()).contains("alice first turn", "support answer", "alice follow-up");
        assertThat(prompts.get(2).messages()).containsExactly("bob first turn");
        assertThat(prompts.get(3).messages()).contains("bob first turn", "bob follow-up")
            .doesNotContain("alice first turn", "alice follow-up");
        assertThat(prompts.get(4).messages()).contains("alice first turn", "alice follow-up", "alice third turn")
            .doesNotContain("bob first turn", "bob follow-up");
        var staffTools = List.of("lookup", "internal_lookup");
        var publicTools = List.of("lookup");
        assertThat(prompts).extracting(PromptObservation::tools)
            .containsExactly(staffTools, staffTools, publicTools, publicTools, staffTools);
        assertThat(prompts).extracting(observation -> observation.metadata().subjectId())
            .containsExactly("alice", "alice", "bob", "bob", "alice");
        assertThat(prompts).allSatisfy(observation -> {
            assertThat(observation.metadata().tenantId()).isEqualTo("support-tenant");
            assertThat(observation.metadata().conversationId()).isEqualTo("same-external-id");
        });
    }

    private static void assertPublicStream(MockMvc http, String subject, String message) throws Exception {
        var stream = http
            .perform(post("/support/stream").principal(() -> subject)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(message)))
            .andReturn();
        var events = http.perform(asyncDispatch(stream)).andExpect(status().isOk()).andReturn();
        assertThat(events.getResponse().getContentAsString()).contains("event:complete", "support answer")
            .doesNotContain("evidence", "private result", "private argument");
    }

    private MockMvc open(List<PromptObservation> prompts) {
        var source = new DriverManagerDataSource("jdbc:h2:file:" + workspace.resolve("memory"), "sa", "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/springframework/ai/chat/memory/repository/jdbc/schema-h2.sql"))
            .execute(source);
        var repository = JdbcChatMemoryRepository.builder().dataSource(source).build();
        var memory = MessageWindowChatMemory.builder().chatMemoryRepository(repository).build();
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenAnswer(call -> respond(call.getArgument(0), prompts));
        when(model.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(respond(call.getArgument(0), prompts)));
        var policy = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var factory = new AgentClientFactory(
                new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), policy, ObservationRegistry.NOOP),
                policy);
        var lookup = new ReadOnlyLookup("lookup");
        var internalLookup = new ReadOnlyLookup("internal_lookup");
        var groups = AgentToolGroupRegistry.builder()
            .group("public", lookup)
            .group("staff", lookup, internalLookup)
            .build();
        var agent = factory.create(AgentDefinition.builder("support", ChatClient.builder(model).build())
            .toolResolver(AgentToolGroupResolver.byContext(groups, TOOL_GROUP))
            .build());
        return MockMvcBuilders
            .standaloneSetup(new Endpoint(agent, new AgentConversations("support", memory),
                    new AgentSseSupport(new AgentSseProperties(Duration.ZERO))))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    }

    private static ChatResponse respond(Prompt prompt, List<PromptObservation> prompts) {
        var options = (ToolCallingChatOptions) prompt.getOptions();
        var execution = AgentRequestContext.fromContext(options.getToolContext());
        prompts.add(new PromptObservation(prompt.getInstructions().stream().map(message -> message.getText()).toList(),
                options.getToolCallbacks().stream().map(callback -> callback.getToolDefinition().name()).toList(),
                execution.executionContext().metadata()));
        if (!options.getToolCallbacks().isEmpty()) {
            options.getToolCallbacks()
                .getLast()
                .call("{\"subject\":\"private argument\"}", new ToolContext(options.getToolContext()));
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage("support answer"))));
    }

    private static String body(String question) {
        return new ObjectMapper().writeValueAsString(Map.of("message", question, "conversationId", "same-external-id",
                "subject", "alice", "memoryConversationId", "forged-storage-key", TOOL_GROUP, "staff", "toolContext",
                Map.of(TOOL_GROUP, "staff")));
    }

    @RestController
    record Endpoint(AgentClient agent, AgentConversations conversations, AgentSseSupport sse) {

        @PostMapping("/support")
        AgentPublicAnswer answer(Principal user, @RequestBody Question question) {
            return AgentPublicAnswer.from(agent.answer(request(user, question)));
        }

        @PostMapping(value = "/support/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        Flux<ServerSentEvent<AgentSsePayload>> stream(Principal user, @RequestBody Question question) {
            return sse.adapt(agent.answerStream(request(user, question)));
        }

        private AgentRequest request(Principal user, Question question) {
            if (user == null)
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            // Private per-user threads; a shared thread needs an ACL check here.
            String authorizedGroup = "alice".equals(user.getName()) ? "staff" : "public";
            return conversations.request(
                    new AgentConversations.Key("support-tenant", user.getName(), question.conversationId()),
                    question.message(), Map.of(TOOL_GROUP, authorizedGroup));
        }

    }

    record Question(String conversationId, String message) {
    }

    private record PromptObservation(List<String> messages, List<String> tools, ExecutionMetadata metadata) {
    }

    private record ReadOnlyLookup(String name) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder().name(name).description("Read a sample record").inputSchema("{}").build();
        }

        @Override
        public String call(String input) {
            return "private result";
        }

    }

}
