package quick.start.boot.agentplatform.springai;

import java.util.List;
import org.springframework.ai.chat.messages.Message;

/** 文本问答自动持久历史的受控窄扩展；仅由会话模块安装，不承载通用流程引擎。 */
public interface AgentAnswerHistory {

    /** 纯静态请求字段校验，不访问外部存储或网络。 */
    void validate(AgentRequest request);

    /** 在受管执行启动后打开本次历史快照，返回只属于本次执行的会话句柄。 */
    Session open(AgentRequest request, AgentPreparationContext control);

    interface Session {

        /** 返回按时间正序排列的近期历史消息。 */
        List<Message> messages();

        /** 在结果校验与必要准备资源释放完成后，提交本轮认可的问答。 */
        void commit(AgentClient.Answer answer, AgentPreparationContext control);

    }

}
