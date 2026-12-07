package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MdsWebAuthorizationTest {

    @Test
    void plannerTimeoutIsReportedAsATimeoutRatherThanAnUnrecognizedQuestion() {
        var sessions = mock(MdsSessions.class);
        var audit = mock(MdsQueryAuditStore.class);
        var plannerFailure = new AgentExecutionException("planner-execution", List.of(), new TimeoutException());
        var business = new MdsBusinessQuery(mock(MdsQueries.class), (catalog, message, turns) -> {
            throw plannerFailure;
        });
        var web = new MdsWeb(sessions, business, java.net.URI.create("http://localhost:3000"),
                java.net.URI.create("http://localhost:8096/logout"), audit);

        StepVerifier.create(web.chat(mock(OidcUser.class), new MockHttpSession(), new MdsWeb.Chat("你有什么组合能力？")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("error");
                var payload = (AgentSsePayload) event.data();
                assertThat(payload.code()).isEqualTo("QUERY_PLANNER_TIMEOUT");
                assertThat(payload.notice()).contains("响应超时").doesNotContain("暂时无法识别");
            })
            .verifyComplete();
        verify(audit)
            .append(org.mockito.ArgumentMatchers.argThat(event -> event.outcome() == MdsQueryAudit.Outcome.TIMED_OUT
                    && "QUERY_PLANNER_TIMEOUT".equals(event.errorCode())));
    }

    @Test
    void successfulQueryWritesAnAuditRecordWithoutConversationContent() {
        var user = mock(OidcUser.class);
        var session = new MockHttpSession();
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("flow.detail"));
        when(sessions.username(user)).thenReturn("CODEX_MDS_ADMIN");
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token", "refresh", 123));
        var queries = mock(MdsQueries.class);
        when(queries.flowDetail("token", "P1.0")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("P1.0", List.of(), List.of(), List.of()),
                MdsQueries.DETAIL_SOURCE, MdsCapabilityCatalog.FLOW_DETAIL));
        var audit = mock(MdsQueryAuditStore.class);
        var metrics = mock(MdsQueryMetrics.class);
        doThrow(new IllegalStateException("metrics unavailable")).when(metrics)
            .record(any(), any(), any(), any(), anyLong(), any());
        var business = new MdsBusinessQuery(queries,
                (catalog, message, turns) -> new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY,
                        MdsCapabilityCatalog.FLOW_DETAIL, Map.of("ident", "P1.0"), MdsBusinessQuery.Scope.TARGETED,
                        null, null));
        var web = new MdsWeb(sessions, business, java.net.URI.create("http://localhost:3000"),
                java.net.URI.create("http://localhost:8096/logout"), audit, metrics);

        StepVerifier.create(web.chat(user, session, new MdsWeb.Chat("查询流程详情 P1.0")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> assertThat(event.event()).isEqualTo("mds-result"))
            .assertNext(event -> assertThat(event.event()).isEqualTo("complete"))
            .verifyComplete();

        verify(audit).append(org.mockito.ArgumentMatchers.argThat(event -> {
            assertThat(event.actor()).isEqualTo("CODEX_MDS_ADMIN");
            assertThat(event.intent()).isEqualTo("BUSINESS_QUERY");
            assertThat(event.capability()).isEqualTo(MdsCapabilityCatalog.FLOW_DETAIL);
            assertThat(event.outcome()).isEqualTo(MdsQueryAudit.Outcome.SUCCEEDED);
            assertThat(event.source()).isEqualTo(MdsQueries.DETAIL_SOURCE);
            assertThat(event.resultCount()).isEqualTo(1);
            return event.requestId() != null && event.durationMs() >= 0;
        }));
        verify(metrics).record(org.mockito.ArgumentMatchers.eq(MdsCapabilityCatalog.FLOW_DETAIL),
                org.mockito.ArgumentMatchers.eq(MdsBusinessQuery.Intent.BUSINESS_QUERY),
                org.mockito.ArgumentMatchers.eq(MdsQueries.DETAIL_SOURCE),
                org.mockito.ArgumentMatchers.eq(MdsQueryAudit.Outcome.SUCCEEDED), anyLong(),
                org.mockito.ArgumentMatchers.eq(1));
    }

    @Test
    void capabilityPermissionDenialKeepsTheTargetInAuditAndMetrics() {
        var user = mock(OidcUser.class);
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("equipment.master"));
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN))
            .when(sessions)
            .authorizeQuery(user, "equipment.master");
        var queries = mock(MdsQueries.class);
        var audit = mock(MdsQueryAuditStore.class);
        var metrics = mock(MdsQueryMetrics.class);
        var business = new MdsBusinessQuery(queries,
                (catalog, message, turns) -> ProposalFixtures.targeted("equipment.master", Map.of("ident", "EQ1")));
        var web = new MdsWeb(sessions, business, java.net.URI.create("http://localhost:3000"),
                java.net.URI.create("http://localhost:8096/logout"), audit, metrics);
        StepVerifier.create(web.chat(user, new MockHttpSession(), new MdsWeb.Chat("输入")))
            .expectNextCount(1)
            .assertNext(event -> assertThat(((AgentSsePayload) event.data()).code())
                .isEqualTo("BUSINESS_PERMISSION_DENIED"))
            .verifyComplete();
        verify(audit).append(org.mockito.ArgumentMatchers.argThat(event -> "BUSINESS_QUERY".equals(event.intent())
                && "equipment.master".equals(event.capability()) && event.outcome() == MdsQueryAudit.Outcome.DENIED));
        verify(metrics).record(org.mockito.ArgumentMatchers.eq("equipment.master"),
                org.mockito.ArgumentMatchers.eq(MdsBusinessQuery.Intent.BUSINESS_QUERY), any(),
                org.mockito.ArgumentMatchers.eq(MdsQueryAudit.Outcome.DENIED), anyLong(), any());
        org.mockito.Mockito.verifyNoInteractions(queries);
        org.mockito.Mockito.verify(sessions, org.mockito.Mockito.never()).issue(any(), any());
    }

    @Test
    void requiresTheApplicationToHaveBeenLaunchedForThisBrowserSession() throws Exception {
        var user = mock(OidcUser.class);
        when(user.getIssuer()).thenReturn(java.net.URI.create("https://issuer.test").toURL());
        when(user.getSubject()).thenReturn("subject-1");
        var session = new MockHttpSession();

        MdsWeb.LaunchAccess.remember(session, authentication(user, "mds"));

        assertThat(MdsWeb.LaunchAccess.decide(session, user, "mds").isGranted()).isTrue();
        assertThat(MdsWeb.LaunchAccess.decide(session, user, "assistant").isGranted()).isFalse();
        var other = mock(OidcUser.class);
        when(other.getIssuer()).thenReturn(java.net.URI.create("https://issuer.test").toURL());
        when(other.getSubject()).thenReturn("subject-2");
        assertThat(MdsWeb.LaunchAccess.decide(session, other, "mds").isGranted()).isFalse();
        assertThat(MdsWeb.LaunchAccess.decide(null, user, "mds").isGranted()).isFalse();
    }

    @Test
    void aSecondExplicitApplicationLaunchAddsOnlyThatApplication() throws Exception {
        var user = mock(OidcUser.class);
        when(user.getIssuer()).thenReturn(java.net.URI.create("https://issuer.test").toURL());
        when(user.getSubject()).thenReturn("subject-1");
        var session = new MockHttpSession();
        MdsWeb.LaunchAccess.remember(session, authentication(user, "mds"));
        MdsWeb.LaunchAccess.remember(session, authentication(user, "assistant"));

        assertThat(MdsWeb.LaunchAccess.decide(session, user, "mds").isGranted()).isTrue();
        assertThat(MdsWeb.LaunchAccess.decide(session, user, "assistant").isGranted()).isTrue();
    }

    @Test
    void deniedBusinessQueryReturnsAnErrorWithoutRowsOrSuccess() {
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("flow.detail"));
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("restricted-token", "refresh", 123));
        var queries = mock(MdsQueries.class);
        when(queries.flowDetail("restricted-token", "P1.0")).thenThrow(new MdsQueries.QueryDenied());

        StepVerifier
            .create(web(sessions, queries).chat(mock(OidcUser.class), new MockHttpSession(),
                    new MdsWeb.Chat("查询流程详情：P1.0")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("error");
                var payload = (AgentSsePayload) event.data();
                assertThat(payload.code()).isEqualTo("BUSINESS_PERMISSION_DENIED");
                assertThat(payload.notice()).contains("没有访问该 MDS 数据的权限");
            })
            .verifyComplete();
    }

    @Test
    void flowDetailIntentUsesTheRealMdsDetailQueryWithoutDependingOnModelToolSelection() throws Exception {
        var user = mock(OidcUser.class);
        var session = new MockHttpSession();
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("flow.detail"));
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token", "refresh", 123));
        var queries = mock(MdsQueries.class);
        when(queries.flowDetail("token", "B08DDFOXDWOXB.0"))
            .thenReturn(
                    MdsQueries.singleDetail(
                            new MdsDetailProjections.DetailOverview("B08DDFOXDWOXB.0", List.of(),
                                    List.of(new MdsDetailProjections.DetailSection("操作列表", 1, List.of(), List.of(), "",
                                            "")),
                                    List.of()),
                            MdsQueries.DETAIL_SOURCE, MdsCapabilityCatalog.FLOW_DETAIL));
        var web = web(sessions, queries);

        StepVerifier
            .create(web.chat(user, session,
                    new MdsWeb.Chat("\u67e5\u8be2\u6d41\u7a0b\u8be6\u60c5\uff1aB08DDFOXDWOXB.0")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("mds-result");
                assertThat(((MdsWeb.QueryResult) event.data()).total()).isEqualTo(1);
            })
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("complete");
                assertThat(((AgentSsePayload) event.data()).result().answer()).contains("B08DDFOXDWOXB.0");
            })
            .verifyComplete();
    }

    @Test
    void flowDetailIntentExplainsWhichParameterIsMissing() throws Exception {
        var user = mock(OidcUser.class);
        var session = new MockHttpSession();
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("flow.detail"));
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token", "refresh", 123));
        var queries = mock(MdsQueries.class);
        var web = web(sessions, queries);

        StepVerifier.create(web.chat(user, session, new MdsWeb.Chat("\u67e5\u8be2\u6d41\u7a0b\u8be6\u60c5")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("mds-notice");
                assertThat(((AgentSsePayload) event.data()).notice()).contains("对象标识");
            })
            .verifyComplete();
    }

    @Test
    void combinedFlowStepQueryReturnsTheUnifiedDetailResultAndAnswer() throws Exception {
        var user = mock(OidcUser.class);
        var session = new MockHttpSession();
        var sessions = mock(MdsSessions.class);
        when(sessions.queryCapabilities(any())).thenReturn(List.of("flow.step.overview"));
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token", "refresh", 123));
        var queries = mock(MdsQueries.class);
        when(queries.flowStepOverview("token", "B08DDFOXDWOXB.0")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("B08DDFOXDWOXB.0", List.of(), List.of(), List.of()),
                "flow-detail + step-master", MdsCapabilityCatalog.FLOW_STEP_OVERVIEW));
        var web = web(sessions, queries);

        StepVerifier.create(web.chat(user, session, new MdsWeb.Chat("B08DDFOXDWOXB.0 有哪些步骤，每个步骤的能力和部署状态是什么？")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("mds-result");
                var result = (MdsWeb.QueryResult) event.data();
                assertThat(result.capability()).isEqualTo("flow.step.overview");
                assertThat(result.displayMode()).isEqualTo("detail");
            })
            .assertNext(event -> assertThat(event.event()).isEqualTo("complete"))
            .verifyComplete();
    }

    @Test
    void logoutRevokesTheBusinessSessionBeforeInvalidatingTheBrowserSession() throws Exception {
        var user = mock(OidcUser.class);
        var session = new MockHttpSession();
        var sessions = mock(MdsSessions.class);
        var web = web(sessions, mock(MdsQueries.class));

        var response = web.logoutMds(user, session, "http://localhost:3000");

        org.mockito.Mockito.verify(sessions).revoke(session);
        assertThat(session.isInvalid()).isTrue();
        assertThat(response.getBody()).containsEntry("logoutUrl", "http://localhost:8096/logout");
    }

    @Test
    void logoutStillInvalidatesTheBrowserSessionWhenBusinessRevocationFails() throws Exception {
        var user = mock(OidcUser.class);
        var session = new MockHttpSession();
        var sessions = mock(MdsSessions.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("downstream unavailable")).when(sessions).revoke(session);
        var web = web(sessions, mock(MdsQueries.class));

        var response = web.logoutMds(user, session, "http://localhost:3000");

        org.mockito.Mockito.verify(sessions).revoke(session);
        assertThat(session.isInvalid()).isTrue();
        assertThat(response.getBody()).containsEntry("logoutUrl", "http://localhost:8096/logout");
    }

    @Test
    void conversationConflictForbiddenStatusAndUnexpectedFailureMapToSpecificErrorCodes() {
        var sessions = mock(MdsSessions.class);
        when(sessions.issue(any(), any())).thenReturn(new MdsSessions.Ticket("token", "refresh", 123));

        var conflictWeb = new MdsWeb(sessions,
                new MdsBusinessQuery(mock(MdsQueries.class), (catalog, message, turns) -> {
                    throw new java.util.ConcurrentModificationException("stale revision");
                }), java.net.URI.create("http://localhost:3000"), java.net.URI.create("http://localhost:8096/logout"));
        StepVerifier.create(conflictWeb.chat(mock(OidcUser.class), new MockHttpSession(), new MdsWeb.Chat("查询最新版流程")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> assertThat(((AgentSsePayload) event.data()).code()).isEqualTo("CONVERSATION_CONFLICT"))
            .verifyComplete();

        var forbiddenWeb = new MdsWeb(sessions,
                new MdsBusinessQuery(mock(MdsQueries.class), (catalog, message, turns) -> {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.FORBIDDEN);
                }), java.net.URI.create("http://localhost:3000"), java.net.URI.create("http://localhost:8096/logout"));
        StepVerifier.create(forbiddenWeb.chat(mock(OidcUser.class), new MockHttpSession(), new MdsWeb.Chat("查询最新版流程")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> assertThat(((AgentSsePayload) event.data()).code())
                .isEqualTo("BUSINESS_PERMISSION_DENIED"))
            .verifyComplete();

        var plannerFailedWeb = new MdsWeb(sessions,
                new MdsBusinessQuery(mock(MdsQueries.class), (catalog, message, turns) -> {
                    throw new AgentExecutionException("planner-execution", List.of(),
                            new IllegalStateException("bad json"));
                }), java.net.URI.create("http://localhost:3000"), java.net.URI.create("http://localhost:8096/logout"));
        StepVerifier
            .create(plannerFailedWeb.chat(mock(OidcUser.class), new MockHttpSession(), new MdsWeb.Chat("查询最新版流程")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> assertThat(((AgentSsePayload) event.data()).code()).isEqualTo("QUERY_PLANNER_FAILED"))
            .verifyComplete();

        var unexpectedWeb = new MdsWeb(sessions,
                new MdsBusinessQuery(mock(MdsQueries.class), (catalog, message, turns) -> {
                    throw new IllegalStateException("downstream offline");
                }), java.net.URI.create("http://localhost:3000"), java.net.URI.create("http://localhost:8096/logout"));
        StepVerifier.create(unexpectedWeb.chat(mock(OidcUser.class), new MockHttpSession(), new MdsWeb.Chat("查询最新版流程")))
            .assertNext(event -> assertThat(event.event()).isEqualTo("start"))
            .assertNext(event -> assertThat(((AgentSsePayload) event.data()).code()).isEqualTo("MDS_QUERY_FAILED"))
            .verifyComplete();
    }

    private static MdsWeb web(MdsSessions sessions, MdsQueries queries) {
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            if (message.contains("步骤") && message.contains("B08DDFOXDWOXB.0")) {
                return ProposalFixtures.targeted("flow.step.overview", Map.of("ident", "B08DDFOXDWOXB.0"));
            }
            if (message.contains("最新版")) {
                return ProposalFixtures.global("flow.latest", new MdsBusinessQuery.Page(0, 20));
            }
            if (message.contains("详情")) {
                var ident = message.contains("B08DDFOXDWOXB.0") ? "B08DDFOXDWOXB.0"
                        : message.contains("P1.0") ? "P1.0" : "";
                return ProposalFixtures.targeted(message.contains("步骤") ? "flow.step.overview" : "flow.detail",
                        ident.isBlank() ? Map.of() : Map.of("ident", ident));
            }
            return ProposalFixtures.unsupported();
        });
        return new MdsWeb(sessions, business, java.net.URI.create("http://localhost:3000"),
                java.net.URI.create("http://localhost:8096/logout"));
    }

    private static OAuth2AuthenticationToken authentication(OidcUser user, String registration) {
        return new OAuth2AuthenticationToken(user, AuthorityUtils.createAuthorityList("ROLE_USER"), registration);
    }

}
