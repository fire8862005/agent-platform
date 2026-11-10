package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.web.config.AgentSseAutoConfiguration;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AgentSseAutoConfigurationTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AgentSseAutoConfiguration.class));

    @Test
    void optionalModuleIsDiscoverableAndDoesNotRequireAModelOrChatService() {
        assertThat(ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates())
            .contains(AgentSseAutoConfiguration.class.getName());
        context.run(application -> {
            assertThat(application).hasNotFailed()
                .hasSingleBean(AgentSseSupport.class)
                .doesNotHaveBean(AgentClient.class);
            assertThat(application.getBean(AgentSseProperties.class).heartbeatInterval())
                .isEqualTo(Duration.ofSeconds(2));
        });
    }

    @Test
    void applicationSupportReplacesTheDefault() {
        var replacement = mock(AgentSseSupport.class);
        context.withBean("businessSseSupport", AgentSseSupport.class, () -> replacement).run(application -> {
            assertThat(application).hasNotFailed()
                .hasSingleBean(AgentSseSupport.class)
                .doesNotHaveBean("agentSseSupport");
            assertThat(application.getBean(AgentSseSupport.class)).isSameAs(replacement);
        });
    }

    @Test
    void heartbeatBindingAcceptsZeroAndRejectsNegativeIntervals() {
        context.withPropertyValues("agent.sse.heartbeat-interval=0s").run(application -> {
            assertThat(application).hasNotFailed();
            assertThat(application.getBean(AgentSseProperties.class).heartbeatInterval()).isZero();
        });
        context.withPropertyValues("agent.sse.heartbeat-interval=-1s")
            .run(application -> assertThat(application).hasFailed());
    }

}
