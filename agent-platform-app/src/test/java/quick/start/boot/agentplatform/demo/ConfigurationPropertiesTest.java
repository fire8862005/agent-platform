package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.sample.remote.RemoteToolProperties;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import static org.assertj.core.api.Assertions.assertThat;

class ConfigurationPropertiesTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(PropertiesConfiguration.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({ AgentProperties.class, RemoteToolProperties.class, AgentSseProperties.class })
    static class PropertiesConfiguration {

    }

    @Test
    void defaultsAndExternalOverridesAreBoundBySpring() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            assertThat(application.getBean(AgentProperties.class).maxMessageLength()).isEqualTo(2000);
            assertThat(application.getBean(AgentProperties.class).streamIdleTimeout())
                .isEqualTo(Duration.ofSeconds(60));
            assertThat(application.getBean(AgentProperties.class).executionTimeout()).isEqualTo(Duration.ofMinutes(3));
            assertThat(application.getBean(AgentProperties.class).maxOutputLength()).isEqualTo(32000);
            assertThat(application.getBean(AgentProperties.class).systemPrompt()).isEmpty();
            assertThat(application.getBean(AgentProperties.class).registryLookupTimeout())
                .isEqualTo(Duration.ofSeconds(60));
            assertThat(application.getBean(RemoteToolProperties.class).readTimeout()).isEqualTo(Duration.ofSeconds(10));
        });
        context
            .withPropertyValues("agent.max-message-length=100", "agent.stream-idle-timeout=500ms",
                    "agent.system-prompt=custom-prompt", "agent.execution-timeout=30s", "agent.max-output-length=500",
                    "agent.registry-lookup-timeout=2s", "agent.sse.heartbeat-interval=3s",
                    "sample.remote-base-url=http://localhost:19091", "sample.read-timeout=7s")
            .run(application -> {
                assertThat(application).hasNotFailed();
                var properties = application.getBean(AgentProperties.class);
                assertThat(properties.maxMessageLength()).isEqualTo(100);
                assertThat(properties.streamIdleTimeout()).isEqualTo(Duration.ofMillis(500));
                assertThat(properties.systemPrompt()).isEqualTo("custom-prompt");
                assertThat(properties.registryLookupTimeout()).isEqualTo(Duration.ofSeconds(2));
                assertThat(properties.executionTimeout()).isEqualTo(Duration.ofSeconds(30));
                assertThat(properties.maxOutputLength()).isEqualTo(500);
                assertThat(application.getBean(AgentSseProperties.class).heartbeatInterval())
                    .isEqualTo(Duration.ofSeconds(3));
                assertThat(application.getBean(RemoteToolProperties.class).remoteBaseUrl().getPort()).isEqualTo(19091);
                assertThat(application.getBean(RemoteToolProperties.class).readTimeout())
                    .isEqualTo(Duration.ofSeconds(7));
            });
    }

    @Test
    void invalidConfigurationFailsAtStartup() {
        for (String property : new String[] { "agent.max-message-length=0", "agent.stream-idle-timeout=0s",
                "agent.execution-timeout=-1s", "agent.execution-timeout=0s", "agent.registry-lookup-timeout=0s",
                "agent.registry-lookup-timeout=-1s", "agent.max-output-length=0", "agent.sse.heartbeat-interval=-1s",
                "sample.read-timeout=0s", "sample.remote-base-url=file:///tmp/customers" }) {
            context.withPropertyValues(property).run(application -> assertThat(application).hasFailed());
        }
    }

}
