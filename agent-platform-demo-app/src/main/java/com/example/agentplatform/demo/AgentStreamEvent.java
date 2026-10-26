package com.example.agentplatform.demo;

/** SSE 对外协议名显式定义，不依赖枚举大小写转换。 */
public enum AgentStreamEvent {

    START("start"), DELTA("delta"), COMPLETE("complete"), ERROR("error");

    private final String eventName;

    AgentStreamEvent(String eventName) {
        this.eventName = eventName;
    }

    public String eventName() {
        return eventName;
    }

}
