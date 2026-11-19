package quick.start.boot.agentplatform.sample.booking;

import java.util.Objects;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.state.TaskStateStore;

/**
 * Creates one owner-independent booking agent definition backed by shared application
 * services.
 */
public final class BookingAgentFactory {

    private final ChatModel model;

    private final ChatMemory memory;

    private final AgentClientFactory clients;

    public BookingAgentFactory(ChatModel model, ChatMemory memory, AgentClientFactory clients) {
        this.model = Objects.requireNonNull(model, "model");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.clients = Objects.requireNonNull(clients, "clients");
    }

    /** 供不使用 Spring 容器的命令行样例和测试使用。 */
    public BookingAgentFactory(ChatModel model, ChatMemory memory) {
        this(model, memory, BookingAgent.standaloneClientFactory());
    }

    public BookingAgent create(TaskStateStore<BookingTask> store, BookingService service) {
        return new BookingAgent(new BookingAgent.Dependencies(store, service), model, memory, clients);
    }

}
