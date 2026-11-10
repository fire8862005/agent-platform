package quick.start.boot.agentplatform.springai;

/** 受本次执行期限治理的同步准备策略；只返回配置，不启动模型。 */
@FunctionalInterface
public interface AgentRequestPreparer {

    AgentPreparationResult prepare(AgentPreparationInput input, AgentPreparationContext context);

}
