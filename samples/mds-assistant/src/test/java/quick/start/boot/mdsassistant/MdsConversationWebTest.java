package quick.start.boot.mdsassistant;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MdsConversationWebTest {

    @TempDir
    Path directory;

    private static final String CONVERSATION_ID = "00000000-0000-4000-8000-000000000001";

    @Test
    void successfulConversationUsesMaxKeyIssuerAndSubjectAndRestoresHistoryForFollowUp() throws Exception {
        var store = new JdbcMdsConversationStore(
                new DriverManagerDataSource("jdbc:h2:file:" + directory.resolve("web").toAbsolutePath(), "sa", ""),
                Duration.ofDays(90), Clock.systemUTC());
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("flow.latest"));
        when(sessions.username(any())).thenReturn("MDS_USER");
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token", "refresh", 123));
        var business = mock(MdsBusinessQuery.class);
        var result = new AgentQueryResult<>(0, List.of(), "mds", "flow.latest", "table");
        when(business.run(anyString(), any(), anyList(), any(), any(), anyList()))
            .thenReturn(new MdsBusinessQuery.Reply(result, "", "本次查询返回 0 条。", MdsBusinessQuery.Intent.BUSINESS_QUERY));
        var web = new MdsWeb(sessions, business, URI.create("http://localhost:3000"),
                URI.create("http://localhost:8096/logout"), MdsQueryAuditStore.NOOP, MdsQueryMetrics.NOOP, store);
        var alice = user("https://maxkey.example/issuer", "subject-alice");
        var bob = user("https://maxkey.example/issuer", "subject-bob");

        var created = web.createConversation(alice).getBody();
        assertThat(java.util.UUID.fromString(created.id())).isNotNull();

        send(web, alice, "查询最新版流程");
        send(web, alice, "那它的部署状态呢？");

        var history = store.history(
                new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-alice"), CONVERSATION_ID);
        assertThat(history).extracting(JdbcMdsConversationStore.Turn::question).containsExactly("查询最新版流程", "那它的部署状态呢？");
        assertThat(store.history(new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-bob"),
                CONVERSATION_ID))
            .isEmpty();
        assertThat(store.history(new JdbcMdsConversationStore.Owner("https://other-issuer.example", "subject-alice"),
                CONVERSATION_ID))
            .isEmpty();
        org.mockito.Mockito.verify(business)
            .run(org.mockito.ArgumentMatchers.eq("那它的部署状态呢？"), any(),
                    org.mockito.ArgumentMatchers
                        .argThat(turns -> turns.size() == 1 && "查询最新版流程".equals(turns.getFirst().question())),
                    any(), any(), anyList());
        assertThat(web.conversation(bob, CONVERSATION_ID).getBody().turns()).isEmpty();
    }

    @Test
    void createConversationFailsWithServiceUnavailableWhenConversationStoreIsNotConfigured() throws Exception {
        var sessions = mock(MdsSessions.class);
        var business = mock(MdsBusinessQuery.class);
        var web = new MdsWeb(sessions, business, URI.create("http://localhost:3000"),
                URI.create("http://localhost:8096/logout"));
        var alice = user("https://maxkey.example/issuer", "subject-alice");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> web.createConversation(alice))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .satisfies(error -> assertThat(
                    ((org.springframework.web.server.ResponseStatusException) error).getStatusCode().value())
                .isEqualTo(503));
    }

    @Test
    void rejectedProposalOrDeniedCapabilityDoesNotSaveHistoryIssueCredentialsOrQueryMds() throws Exception {
        var store = new JdbcMdsConversationStore(
                new DriverManagerDataSource("jdbc:h2:file:" + directory.resolve("rejected").toAbsolutePath(), "sa", ""),
                Duration.ofDays(90), Clock.systemUTC());
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("equipment.master", "flow.latest"));
        when(sessions.username(any())).thenReturn("MDS_USER");
        org.mockito.Mockito
            .doThrow(new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN))
            .when(sessions)
            .authorizeQuery(any(), anyString());
        var queries = mock(MdsQueries.class);
        var alice = user("https://maxkey.example/issuer", "subject-alice");
        var proposals = List.of(ProposalFixtures.clarify(), ProposalFixtures.unsupported(),
                ProposalFixtures.targeted("equipment.master", java.util.Map.of()),
                ProposalFixtures.global("flow.latest", new MdsBusinessQuery.Page(0, 20)),
                ProposalFixtures.targeted("equipment.master", java.util.Map.of("ident", "EQ1")));
        for (var proposal : proposals) {
            var business = new MdsBusinessQuery(queries, (catalog, question, history) -> proposal);
            var web = new MdsWeb(sessions, business, URI.create("http://localhost:3000"),
                    URI.create("http://localhost:8096/logout"), MdsQueryAuditStore.NOOP, MdsQueryMetrics.NOOP, store);
            StepVerifier.create(web.chat(alice, new MockHttpSession(), new MdsWeb.Chat("问题", CONVERSATION_ID)))
                .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
                .assertNext(event -> assertThat(event.event()).isIn("mds-notice", "error"))
                .verifyComplete();
            assertThat(
                    store.history(new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-alice"),
                            CONVERSATION_ID))
                .isEmpty();
        }
        org.mockito.Mockito.verify(sessions, org.mockito.Mockito.never()).issue(any(), any());
        org.mockito.Mockito.verifyNoInteractions(queries);
    }

    private void send(MdsWeb web, OidcUser user, String message) {
        StepVerifier.create(web.chat(user, new MockHttpSession(), new MdsWeb.Chat(message, CONVERSATION_ID)))
            .expectNextCount(3)
            .verifyComplete();
    }

    private static OidcUser user(String issuer, String subject) throws Exception {
        var user = mock(OidcUser.class);
        when(user.getIssuer()).thenReturn(URI.create(issuer).toURL());
        when(user.getSubject()).thenReturn(subject);
        return user;
    }

}
