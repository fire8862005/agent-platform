package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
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
            public AgentClient.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
                return new AgentClient.Answer("此演示策略统一拦截回答。", AnswerEvidenceStatus.BLOCKED, "示例业务审核策略，未接入实际审核服务。",
                        trace.snapshot(), executionId);
            }

            @Override
            public boolean allowStream(EvidenceTrace trace) {
                return false;
            }
        };
    }

}
