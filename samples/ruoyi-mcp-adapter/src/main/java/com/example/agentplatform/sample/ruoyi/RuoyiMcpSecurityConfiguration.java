package com.example.agentplatform.sample.ruoyi;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class RuoyiMcpSecurityConfiguration {

    @Bean
    RuoyiDelegationStore delegationStore(@Value("${sample.ruoyi.delegations-file}") Path file, ObjectMapper json) {
        return new RuoyiDelegationStore(file, json);
    }

    @Bean
    SecurityFilterChain mcpSecurity(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(requests -> requests.requestMatchers("/mcp")
                .hasAuthority("SCOPE_ruoyi.read")
                .anyRequest()
                .denyAll())
            .oauth2ResourceServer(server -> server.opaqueToken(Customizer.withDefaults()))
            .build();
    }

    @Bean
    WebMvcStatelessServerTransport webMvcStatelessServerTransport(ObjectMapper json) {
        return WebMvcStatelessServerTransport.builder()
            .jsonMapper(new JacksonMcpJsonMapper(json))
            .messageEndpoint("/mcp")
            .contextExtractor(request -> {
                if (request.servletRequest().getUserPrincipal() instanceof BearerTokenAuthentication authentication) {
                    var credentials = authentication.getTokenAttributes().get(RuoyiCredentials.CONTEXT_KEY);
                    return McpTransportContext.create(Map.of(RuoyiCredentials.CONTEXT_KEY, credentials));
                }
                throw new IllegalStateException("Authenticated MCP principal is required");
            })
            .build();
    }

}
