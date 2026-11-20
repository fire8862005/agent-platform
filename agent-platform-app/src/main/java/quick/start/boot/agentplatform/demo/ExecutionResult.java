package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import java.util.List;

/** demo 自己选择的交付协议，框架执行器不要求使用这个类型。 */
public record ExecutionResult<T>(String executionId, T value, List<EvidenceRecord> evidence) {
}
