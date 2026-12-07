package quick.start.boot.mdsassistant;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import io.micrometer.core.instrument.MeterRegistry;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class MdsQueryAuditConfiguration {

    @Bean(name = "mdsAuditDataSource", destroyMethod = "close")
    HikariDataSource mdsAuditDataSource(@Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password,
            @Value("${mds.audit.schema:mds_audit}") String schema) {
        return hikariDataSource(url, username, password, schema, "mds-assistant-audit");
    }

    @Bean(name = "mdsConversationDataSource", destroyMethod = "close")
    HikariDataSource mdsConversationDataSource(@Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password,
            @Value("${mds.conversations.schema:mds_conversation}") String schema) {
        return hikariDataSource(url, username, password, schema, "mds-assistant-conversations");
    }

    private static HikariDataSource hikariDataSource(String url, String username, String password, String schema,
            String poolName) {
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setPoolName(poolName);
        config.setSchema(schema);
        config.setMaximumPoolSize(4);
        return new HikariDataSource(config);
    }

    @Bean
    MdsQueryAuditStore mdsQueryAuditStore(@Qualifier("mdsAuditDataSource") DataSource dataSource) {
        new ResourceDatabasePopulator(new ClassPathResource("db/mds-query-audit.sql")).execute(dataSource);
        var jdbc = new JdbcTemplate(dataSource);
        JdbcSchemaSupport.ensureIndex(jdbc, "MDS_ASSISTANT_QUERY_AUDIT", "IDX_MDS_ASSISTANT_QUERY_AUDIT_ACTOR_TIME",
                "actor, occurred_at");
        return new JdbcMdsQueryAuditStore(jdbc);
    }

    @Bean
    JdbcMdsConversationStore mdsConversationStore(@Qualifier("mdsConversationDataSource") DataSource dataSource,
            @Value("${mds.conversations.retention:90d}") Duration retention) {
        return new JdbcMdsConversationStore(dataSource, retention, Clock.systemUTC());
    }

    @Bean
    ConversationRetentionJob conversationRetentionJob(JdbcMdsConversationStore conversations) {
        return new ConversationRetentionJob(conversations);
    }

    @Bean
    MdsQueryMetrics mdsQueryMetrics(MeterRegistry registry, MdsCapabilityCatalog.Assembly assembly) {
        return new MicrometerMdsQueryMetrics(registry, assembly.metadata().capabilityIds());
    }

}

final class ConversationRetentionJob {

    private final JdbcMdsConversationStore conversations;

    ConversationRetentionJob(JdbcMdsConversationStore conversations) {
        this.conversations = conversations;
    }

    @Scheduled(fixedDelayString = "${mds.conversations.cleanup-interval:PT1H}")
    void purgeExpired() {
        conversations.purgeExpired();
    }

}
