package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.ToolAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextAssemblyAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;

/** 单个 AgentClient 的不可变运行时配置；不含本次请求的会话、证据或资源状态。 */
record AgentClientConfig(String id, ChatClient client, AgentToolResolver toolResolver, EvidencePolicy evidencePolicy,
        AgentExecutionPolicy executionPolicy, ManagedContextAdvisors managedContext, Advisor buildBudgetAdvisor,
        AgentAnswerHistory answerHistory, Advisor citedRagAdvisor, Advisor managedMemoryAdvisor,
        String managedMemoryNamespace) {

    AgentClientConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("agent id must not be blank");
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(toolResolver, "toolResolver");
        Objects.requireNonNull(evidencePolicy, "evidencePolicy");
        Objects.requireNonNull(executionPolicy, "executionPolicy");
        if (managedContext != null && buildBudgetAdvisor != null) {
            throw new IllegalArgumentException("buildBudgetAdvisor must be null when managedContext is configured");
        }
        if ((managedMemoryAdvisor == null) != (managedMemoryNamespace == null)) {
            throw new IllegalArgumentException("managedMemoryAdvisor and managedMemoryNamespace must be paired");
        }
    }

    /** 构建期 .context(...) 实际安装的受管组件实例快照，用于请求期防止移除或同类型替换。 */
    record ManagedContextAdvisors(Advisor tool, Advisor loop, Advisor assembly, Advisor budget) {

        ManagedContextAdvisors {
            Objects.requireNonNull(tool, "tool");
            Objects.requireNonNull(loop, "loop");
            Objects.requireNonNull(assembly, "assembly");
            Objects.requireNonNull(budget, "budget");
        }

        static ManagedContextAdvisors fromPipeline(List<Advisor> pipeline) {
            Advisor tool = null;
            Advisor loop = null;
            Advisor assembly = null;
            Advisor budget = null;
            for (Advisor advisor : pipeline) {
                if (advisor instanceof ToolAdvisor) {
                    tool = advisor;
                }
                else if (ContextAssemblyAdvisor.isManagedToolLoop(advisor)) {
                    loop = advisor;
                }
                else if (advisor instanceof ContextAssemblyAdvisor) {
                    assembly = advisor;
                }
                else if (advisor instanceof ContextBudgetAdvisor) {
                    budget = advisor;
                }
            }
            return new ManagedContextAdvisors(tool, loop, assembly, budget);
        }

    }

}
