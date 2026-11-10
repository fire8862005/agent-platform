package quick.start.boot.agentplatform.springai;

/** FAIL_FAST 取消批次其余订阅；COLLECT 保留各项失败，父取消和期限仍终止整个批次。 */
public enum AgentChildFailureMode {

    FAIL_FAST, COLLECT

}
