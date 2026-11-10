package quick.start.boot.agentplatform.springai;

/** 回答级来源状态，区别于单次工具执行状态；枚举名也是 JSON 协议值。 */
public enum AnswerEvidenceStatus {

    TOOL_RESULT_AVAILABLE, RETRIEVAL_SOURCE_AVAILABLE, MULTIPLE_SOURCE_TYPES, NO_SOURCE, BLOCKED

}
