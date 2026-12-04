package quick.start.boot.mdsassistant;

import java.util.Set;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import quick.start.boot.agentplatform.core.ScopedBusinessQueryExecutor;
import quick.start.boot.agentplatform.mcp.McpAdapterConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * MDS MCP 服务条件装配：复用唯一业务目录（{@link MdsCapabilityCatalog.Assembly}），默认仅暴露 Stage 0 的 1 项原子查询与
 * 1 项固定组合，不引入内部 Planner 或 HYBRID。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "mds.mcp", name = "enabled", havingValue = "true")
@ImportAutoConfiguration(McpAdapterConfiguration.class)
@EnableConfigurationProperties(MdsMcpConfiguration.Properties.class)
class MdsMcpConfiguration {

    @Bean
    ScopedBusinessQueryExecutor<String> mdsMcpExposedExecutor(MdsCapabilityCatalog.Assembly assembly,
            Properties properties) {
        Set<String> exposed = properties.exposedCapabilities();
        if (properties.requireNonEmptyExposure() && exposed.isEmpty()) {
            throw new IllegalStateException("MDS MCP deployment requires at least one exposed capability");
        }
        return assembly.exposedExecutor(exposed);
    }

    @Bean
    MdsMcpToolAdapter mdsMcpToolAdapter(ScopedBusinessQueryExecutor<String> mdsMcpExposedExecutor, JsonMapper json,
            ObjectProvider<MdsQueryMetrics> metricsProvider) {
        return new MdsMcpToolAdapter(mdsMcpExposedExecutor, json,
                metricsProvider.getIfAvailable(() -> MdsQueryMetrics.NOOP));
    }

    @Bean
    ToolCallbackProvider mdsMcpToolCallbacks(MdsMcpToolAdapter adapter) {
        return adapter::toolCallbacks;
    }

    @ConfigurationProperties("mds.mcp")
    record Properties(boolean enabled, Set<String> exposedCapabilities, boolean requireNonEmptyExposure) {

        Properties {
            exposedCapabilities = exposedCapabilities == null ? MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS
                    : Set.copyOf(exposedCapabilities);
        }

    }

}
