package com.example.agentplatform.springai;

import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;

/**
 * 一份可执行 Agent 的运行时定义。
 *
 * <p>
 * 定义只描述运行所需的 Spring AI 组件，不携带数据库实体、用户权限或会话状态。 这些业务信息由应用在创建定义前解析，并通过 resolver、policy 或请求
 * context 传入。
 * </p>
 */
public record AgentDefinition(String id, ChatClient client, AgentToolResolver toolResolver,
        EvidencePolicy evidencePolicy) {

    public AgentDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("agent id must not be blank");
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(toolResolver, "toolResolver");
        Objects.requireNonNull(evidencePolicy, "evidencePolicy");
    }

}
