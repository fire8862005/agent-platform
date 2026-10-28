package com.example.agentplatform.demo;

import com.example.agentplatform.core.ToolEvidence;
import java.util.List;

/** demo 自己选择的交付协议，框架执行器不要求使用这个类型。 */
public record ExecutionResult<T>(String executionId, T value, List<ToolEvidence> tools) {
}
