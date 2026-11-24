package quick.start.boot.mdsassistant;

import jakarta.servlet.Filter;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = MdsWebSecurityTest.SecurityApp.class,
        properties = { "mds.ui-origin=http://127.0.0.1:3000", "spring.main.banner-mode=off" })
class MdsWebSecurityTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    private Filter securityFilterChain;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
    }

    @Test
    void launchEndpointsArePublicAndRedirectToOAuth2Authorization() throws Exception {
        mockMvc.perform(get("/launch/mds"))
            .andExpect(status().isSeeOther())
            .andExpect(header().string("Location", "/oauth2/authorization/mds"));
        mockMvc.perform(get("/launch/assistant"))
            .andExpect(status().isSeeOther())
            .andExpect(header().string("Location", "/oauth2/authorization/assistant"));
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void unauthenticatedRequestsRedirectToAssistantLogin() throws Exception {
        mockMvc.perform(get("/api/session"))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/launch/assistant"));
        mockMvc.perform(get("/unknown-path"))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/launch/assistant"));
    }

    @Test
    void applicationLaunchAccessIsolatesAssistantAndMdsEndpoints() throws Exception {
        var session = authenticatedSession("subject-1", "assistant");

        mockMvc.perform(get("/api/session").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value("MDS_USER"));
        mockMvc.perform(get("/mds/complete").session(session)).andExpect(status().isForbidden());
        mockMvc.perform(get("/unknown-path").session(session)).andExpect(status().isForbidden());
    }

    @Test
    void mdsSessionExemptsCsrfAndEnforcesConfiguredOrigin() throws Exception {
        var session = authenticatedSession("subject-2", "mds");

        mockMvc.perform(post("/mds/session").session(session).header("Origin", "http://127.0.0.1:3000"))
            .andExpect(status().isOk())
            .andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:3000"))
            .andExpect(jsonPath("$.access_token").value("token-1"));

        mockMvc.perform(post("/mds/session").session(session).header("Origin", "http://evil.example"))
            .andExpect(status().isForbidden());
    }

    @Test
    void missingEndSessionEndpointFailsFastWithClearError() {
        var registration = ClientRegistration.withRegistrationId("assistant")
            .clientId("assistant-client")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .authorizationUri("https://maxkey.example/authorize")
            .tokenUri("https://maxkey.example/token")
            .jwkSetUri("https://maxkey.example/jwks")
            .providerConfigurationMetadata(Map.of())
            .build();

        assertThatThrownBy(
                () -> MdsWeb.Security.requireEndSessionEndpoint(new InMemoryClientRegistrationRepository(registration)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("end_session_endpoint");
        assertThatThrownBy(() -> MdsWeb.Security.requireEndSessionEndpoint(registrationId -> null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("assistant");
    }

    private static MockHttpSession authenticatedSession(String subject, String registrationId) {
        var token = new OidcIdToken("id-token", Instant.now(), Instant.now().plusSeconds(300),
                Map.of("iss", "https://maxkey.example/issuer", "sub", subject, "preferred_username", "MDS_USER"));
        OidcUser user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("ROLE_USER"), token);
        var auth = new OAuth2AuthenticationToken(user, user.getAuthorities(), registrationId);
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(auth));
        MdsWeb.LaunchAccess.remember(session, auth);
        return session;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(MdsWeb.Security.class)
    static class SecurityApp {

        @Bean
        ClientRegistrationRepository clientRegistrations() {
            var assistant = ClientRegistration.withRegistrationId("assistant")
                .clientId("assistant-client")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://maxkey.example/authorize")
                .tokenUri("https://maxkey.example/token")
                .jwkSetUri("https://maxkey.example/jwks")
                .providerConfigurationMetadata(Map.of("end_session_endpoint", "https://maxkey.example/logout"))
                .build();
            var mds = ClientRegistration.withRegistrationId("mds")
                .clientId("mds-client")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://maxkey.example/authorize")
                .tokenUri("https://maxkey.example/token")
                .jwkSetUri("https://maxkey.example/jwks")
                .providerConfigurationMetadata(Map.of("end_session_endpoint", "https://maxkey.example/logout"))
                .build();
            return new InMemoryClientRegistrationRepository(List.of(assistant, mds));
        }

        @Bean
        MdsSessions mdsSessions() {
            var sessions = mock(MdsSessions.class);
            when(sessions.username(any())).thenReturn("MDS_USER");
            when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token-1", "refresh-1", 300));
            return sessions;
        }

        @Bean
        MdsWeb mdsWeb(MdsSessions sessions) {
            return new MdsWeb(sessions, mock(MdsBusinessQuery.class), URI.create("http://127.0.0.1:3000"),
                    URI.create("http://127.0.0.1:8096/logout"));
        }

        @RestController
        static class HealthProbe {

            @GetMapping("/actuator/health")
            Map<String, String> health() {
                return Map.of("status", "UP");
            }

        }

    }

}
