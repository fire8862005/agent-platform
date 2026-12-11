package quick.start.boot.agentplatform.sample.legal;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import reactor.core.publisher.Flux;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.core.task.TaskExecutor;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentStreamExecution;
import quick.start.boot.agentplatform.springai.RetrievalEvidenceQueryAugmenter;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskSnapshot;
import quick.start.boot.agentplatform.state.TaskStateStore;
import quick.start.boot.agentplatform.state.TaskStatePatchAccess;
import quick.start.boot.agentplatform.state.TaskStatePatchResolution;

/** 法律问答组合案件状态和法规检索；案件授权与检索 ACL 由应用负责。 */
public final class LegalCaseAgent {

    private static final String AGENT_ID = "legal-case";

    private static final int OUTPUT_TOKENS = 512;

    private static final int HISTORY_MESSAGES = 10;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final TaskAgentSupport<CaseContext> taskAgent;

    private final AgentClient client;

    private final RetrievalAugmentationAdvisor retrieval;

    private final TaskStatePatchAccess<CaseContext, LegalCasePatchTool.Patch> casePatches;

    public record Dependencies(TaskStateStore<CaseContext> store, DocumentRetriever retriever,
            Function<Document, RetrievalSource> sourceMapper, TaskExecutor retrievalExecutor) {
        public Dependencies {
            Objects.requireNonNull(store, "store");
            Objects.requireNonNull(retriever, "retriever");
            Objects.requireNonNull(sourceMapper, "sourceMapper");
            Objects.requireNonNull(retrievalExecutor, "retrievalExecutor");
        }
    }

    public record CaseContext(String caseId, String jurisdiction, String matter, String objective) {
        public CaseContext {
            requireText(caseId);
            requireText(jurisdiction);
            requireText(matter);
            requireText(objective);
        }

        private static void requireText(String value) {
            if (value == null || value.isBlank())
                throw new IllegalArgumentException("case context fields must not be blank");
        }
    }

    public LegalCaseAgent(Dependencies dependencies, ChatModel model) {
        this(dependencies, model, MessageWindowChatMemory.builder().maxMessages(HISTORY_MESSAGES).build());
    }

    public LegalCaseAgent(Dependencies dependencies, ChatModel model, ChatMemory memory) {
        taskAgent = TaskAgentSupport.of(dependencies.store(), LegalCaseAgent::project);
        casePatches = taskAgent.statePatches(CaseContext.class, LegalCaseAgent::reviewObjective);
        var augmenter = new RetrievalEvidenceQueryAugmenter(
                ContextualQueryAugmenter.builder().allowEmptyContext(false).build(), dependencies.sourceMapper());
        retrieval = RetrievalAugmentationAdvisor.builder()
            .documentRetriever(dependencies.retriever())
            .queryAugmenter(augmenter)
            .taskExecutor(dependencies.retrievalExecutor())
            .build();
        var client = ChatClient.builder(Objects.requireNonNull(model, "model"))
            .defaultSystem("你是法律信息助手。区分案件材料与法规资料；引用不足时说明不确定，不把检索结果当作法律意见。")
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(OUTPUT_TOKENS))
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(Objects.requireNonNull(memory, "memory")).build(),
                    retrieval);
        taskAgent.configure(client, new ContextBudgetAdvisor(new ContextBudget(8192, OUTPUT_TOKENS, 512),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator())));
        var patchTool = LegalCasePatchTool.create(casePatches);
        var definition = AgentDefinition.builder(AGENT_ID, client.build())
            .toolResolver(ignored -> List.of(patchTool))
            .build();
        var properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(1), Duration.ofSeconds(30),
                Duration.ofSeconds(10));
        var executor = new AgentRequestExecutor(ignored -> List.of(), JSON, properties, ObservationRegistry.NOOP);
        this.client = new AgentClientFactory(executor, properties).create(definition);
    }

    private static TaskStatePatchResolution<CaseContext> reviewObjective(TaskSnapshot<CaseContext> observed,
            TaskSnapshot<CaseContext> current, LegalCasePatchTool.Patch patch) {
        if (patch.objective() == null)
            return new TaskStatePatchResolution.ClarificationRequired<>(List.of("请明确新的案件工作目标。"));
        if (patch.objective().isBlank())
            return new TaskStatePatchResolution.Rejected<>("案件工作目标不能为空");
        if (!observed.state().objective().equals(current.state().objective())
                && !current.state().objective().equals(patch.objective()))
            return new TaskStatePatchResolution.Conflict<>(List.of("objective"), "案件工作目标在本轮处理期间已被修改");
        var updated = new CaseContext(current.state().caseId(), current.state().jurisdiction(),
                current.state().matter(), patch.objective());
        if (observed.version() == current.version())
            return new TaskStatePatchResolution.Apply<>(updated);
        return new TaskStatePatchResolution.Rebase<>(updated, "案件身份和案件事实保持当前值，仅更新工作目标");
    }

    public AgentClient.Answer answer(TaskKey owner, String message) {
        return client.answer(taskAgent.request(owner, message));
    }

    public AgentClient.Answer answer(TaskKey owner, String conversationId, String message) {
        return client.answer(taskAgent.request(owner, conversationId, message));
    }

    public Flux<AgentStreamEvent> answerStream(TaskKey owner, String message) {
        return client.answerStream(taskAgent.request(owner, message));
    }

    public Flux<AgentStreamEvent> answerStream(TaskKey owner, String conversationId, String message) {
        return client.answerStream(taskAgent.request(owner, conversationId, message));
    }

    public AgentStreamExecution streamExecution(TaskKey owner, String message) {
        return client.streamExecution(taskAgent.request(owner, message));
    }

    private static String project(TaskSnapshot<CaseContext> snapshot) {
        try {
            return "当前案件状态（版本 " + snapshot.version() + "）：" + JSON.writeValueAsString(snapshot.state());
        }
        catch (JacksonException error) {
            throw new IllegalStateException("cannot project legal case context", error);
        }
    }

}
