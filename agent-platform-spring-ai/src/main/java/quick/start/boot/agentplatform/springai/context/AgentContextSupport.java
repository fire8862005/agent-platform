package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;

/** 为普通 Agent 安装统一上下文装配、工具循环和最终预算检查。 */
public final class AgentContextSupport {

    private AgentContextSupport() {
    }

    public static ChatClient.Builder configure(ChatClient.Builder client, ContextBudgetAdvisor budget,
            ContextSectionSource... sources) {
        var sections = List.of(Objects.requireNonNull(sources, "sources"));
        return Objects.requireNonNull(client, "client")
            .defaultAdvisors(ToolCallingAdvisor.builder().build(), new ManagedToolLoopAdvisor(),
                    new ContextAssemblyAdvisor(sections), Objects.requireNonNull(budget, "budget"));
    }

}
