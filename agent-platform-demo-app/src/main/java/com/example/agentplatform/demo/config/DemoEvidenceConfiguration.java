package com.example.agentplatform.demo.config;

import com.example.agentplatform.core.EvidenceTrace;
import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AnswerEvidenceStatus;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.StrictEvidencePolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 默认不提供策略 Bean，使用框架的放行策略；其他策略按场景显式启用。 */
@Configuration(proxyBeanMethods = false)
public class DemoEvidenceConfiguration {

    @Bean
    @Profile("strict-evidence")
    EvidencePolicy strictEvidencePolicy() {
        return new StrictEvidencePolicy();
    }

    @Bean
    @Profile("review-policy")
    EvidencePolicy reviewEvidencePolicy() {
        return new EvidencePolicy() {
            @Override
            public AgentChatService.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
                return new AgentChatService.Answer("此演示策略统一拦截回答。", AnswerEvidenceStatus.BLOCKED, "示例业务审核策略，未接入实际审核服务。",
                        trace.snapshot(), executionId);
            }

            @Override
            public boolean allowStream(EvidenceTrace trace) {
                return false;
            }
        };
    }

}
