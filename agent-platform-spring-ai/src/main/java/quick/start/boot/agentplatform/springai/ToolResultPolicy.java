package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import org.springframework.ai.tool.ToolCallback;

/**
 * 正常返回的工具结果判定策略；应用解释自己的业务协议，平台不识别业务错误码或文本标签。 实现须线程安全；返回非空状态，不改写原始结果，也不承担调用前授权或重试。
 */
@FunctionalInterface
public interface ToolResultPolicy {

    /** 默认只表示回调正常返回，不推断业务是否成功。抛出的异常始终由平台记为失败。 */
    ToolResultPolicy DEFAULT = (tool, result) -> EvidenceRecord.Status.SUCCEEDED;

    EvidenceRecord.Status status(ToolCallback tool, String result);

}
