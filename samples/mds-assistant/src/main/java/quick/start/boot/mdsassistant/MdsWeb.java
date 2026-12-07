package quick.start.boot.mdsassistant;

import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HttpSessionMutexListener;
import org.springframework.web.util.WebUtils;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSseEventNames;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

@RestController
final class MdsWeb {

    private static final Logger log = LoggerFactory.getLogger(MdsWeb.class);

    private final MdsSessions sessions;

    private final MdsBusinessQuery business;

    private final URI mdsUi;

    private final URI maxKeyLogout;

    private final MdsQueryAuditStore audit;

    private final MdsQueryMetrics metrics;

    private final JdbcMdsConversationStore conversations;

    @Autowired
    MdsWeb(MdsSessions sessions, MdsBusinessQuery business, @Value("${mds.ui-origin}") URI mdsUi,
            @Value("${MAXKEY_LOGOUT_URL:http://127.0.0.1:8096/sign/force/logout}") URI maxKeyLogout,
            MdsQueryAuditStore audit, MdsQueryMetrics metrics, JdbcMdsConversationStore conversations) {
        this.sessions = sessions;
        this.business = business;
        this.mdsUi = mdsUi;
        this.maxKeyLogout = maxKeyLogout;
        this.audit = audit;
        this.metrics = metrics;
        this.conversations = conversations;
    }

    MdsWeb(MdsSessions sessions, MdsBusinessQuery business, URI mdsUi, URI maxKeyLogout) {
        this(sessions, business, mdsUi, maxKeyLogout, MdsQueryAuditStore.NOOP, MdsQueryMetrics.NOOP, null);
    }

    MdsWeb(MdsSessions sessions, MdsBusinessQuery business, URI mdsUi, URI maxKeyLogout, MdsQueryAuditStore audit) {
        this(sessions, business, mdsUi, maxKeyLogout, audit, MdsQueryMetrics.NOOP, null);
    }

    MdsWeb(MdsSessions sessions, MdsBusinessQuery business, URI mdsUi, URI maxKeyLogout, MdsQueryAuditStore audit,
            MdsQueryMetrics metrics) {
        this(sessions, business, mdsUi, maxKeyLogout, audit, metrics, null);
    }

    @GetMapping("/launch/mds")
    ResponseEntity<Void> launchMds() {
        return redirect(URI.create("/oauth2/authorization/mds"));
    }

    @GetMapping("/launch/assistant")
    ResponseEntity<Void> launchAssistant() {
        return redirect(URI.create("/oauth2/authorization/assistant"));
    }

    @GetMapping("/mds/complete")
    ResponseEntity<Void> openMds(@AuthenticationPrincipal OidcUser user) {
        sessions.username(user);
        return redirect(mdsUi.resolve("/?maxkey=1#/login"));
    }

    @PostMapping("/mds/session")
    ResponseEntity<MdsSessions.Ticket> mdsSession(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("Origin") String origin, HttpSession session) {
        if (!mdsUi.toString().equals(origin)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.issue(user, session));
    }

    @PostMapping("/mds/logout")
    ResponseEntity<Map<String, String>> logoutMds(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("Origin") String origin) {
        if (!mdsUi.toString().equals(origin)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        revokeAndInvalidate(sessions, session);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(Map.of("logoutUrl", maxKeyLogout.toString()));
    }

    @GetMapping("/api/session")
    Map<String, String> session(@AuthenticationPrincipal OidcUser user, CsrfToken csrf) {
        return Map.of("username", sessions.username(user), "csrf", csrf.getToken(), "csrfHeader", csrf.getHeaderName(),
                "csrfParameter", csrf.getParameterName());
    }

    @GetMapping("/api/conversations")
    ResponseEntity<List<ConversationSummary>> conversations(@AuthenticationPrincipal OidcUser user) {
        var summaries = conversations == null ? List.<JdbcMdsConversationStore.Conversation>of()
                : conversations.list(owner(user));
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(summaries.stream()
                .map(item -> new ConversationSummary(item.id(), item.title(), item.updatedAt()))
                .toList());
    }

    @PostMapping("/api/conversations")
    ResponseEntity<ConversationCreated> createConversation(@AuthenticationPrincipal OidcUser user) {
        if (conversations == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Conversation persistence is unavailable");
        }
        var id = conversations.create(owner(user));
        return ResponseEntity.status(HttpStatus.CREATED)
            .cacheControl(CacheControl.noStore())
            .body(new ConversationCreated(id));
    }

    @GetMapping("/api/conversations/{conversationId}")
    ResponseEntity<ConversationHistory> conversation(@AuthenticationPrincipal OidcUser user,
            @org.springframework.web.bind.annotation.PathVariable String conversationId) {
        JdbcMdsConversationStore.validateId(conversationId);
        var turns = conversations == null ? List.<JdbcMdsConversationStore.Turn>of()
                : conversations.history(owner(user), conversationId);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(new ConversationHistory(conversationId, turns));
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations/{conversationId}")
    ResponseEntity<Void> deleteConversation(@AuthenticationPrincipal OidcUser user,
            @org.springframework.web.bind.annotation.PathVariable String conversationId) {
        if (conversations != null) {
            conversations.delete(owner(user), conversationId);
        }
        return ResponseEntity.noContent().build();
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations")
    ResponseEntity<Void> deleteConversations(@AuthenticationPrincipal OidcUser user) {
        if (conversations != null) {
            conversations.deleteAll(owner(user));
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/api/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<?>> chat(@AuthenticationPrincipal OidcUser user, HttpSession http, @RequestBody Chat body) {
        if (body.message() == null || body.message().isBlank() || body.message().length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Message must contain 1–500 characters");
        }
        var executionId = UUID.randomUUID().toString();
        var start = event(AgentSseEventNames.START, payload(executionId, null, null, "正在识别查询条件。"));
        return Flux.<ServerSentEvent<?>>just(start)
            .concatWith(
                    Flux.defer(() -> runQuery(executionId, body, user, http)).subscribeOn(Schedulers.boundedElastic()));
    }

    private Flux<ServerSentEvent<?>> runQuery(String id, Chat body, OidcUser user, HttpSession session) {
        long started = System.nanoTime();
        String actor = auditActor(user);
        try {
            return executeQuery(id, body, user, session, actor, started);
        }
        catch (RuntimeException error) {
            return handleQueryFailure(id, actor, started, error);
        }
    }

    private Flux<ServerSentEvent<?>> executeQuery(String id, Chat body, OidcUser user, HttpSession session,
            String actor, long started) {
        var snapshot = conversations == null ? JdbcMdsConversationStore.Snapshot.empty()
                : conversations.open(owner(user), body.conversationId());
        var reply = business.run(body.message(), () -> sessions.issue(user, session).access_token(), snapshot.turns(),
                user == null || user.getIssuer() == null || user.getSubject() == null ? null : knowledgeReader(user),
                capability -> sessions.authorizeQuery(user, capability), sessions.queryCapabilities(user));
        if (conversations != null) {
            conversations.append(owner(user), body.conversationId(), snapshot.generation(), snapshot.revision(),
                    body.message(), reply.answer());
        }
        recordAudit(id, actor, started, reply.intent(), reply.data().capability(), MdsQueryAudit.Outcome.SUCCEEDED,
                reply.data().source(), reply.data().total(), null);
        return Flux.just(
                ServerSentEvent.builder(QueryResult.from(reply.data(), reply.criterion())).event("mds-result").build(),
                event(AgentSseEventNames.COMPLETE,
                        payload(id, new AgentSsePayload.Result(reply.answer(), id), null, null)));
    }

    private Flux<ServerSentEvent<?>> handleQueryFailure(String id, String actor, long started, RuntimeException error) {
        if (error instanceof MdsBusinessQuery.Notice notice) {
            recordAudit(id, actor, started, notice.intent(), notice.capability(), MdsQueryAudit.Outcome.REJECTED, null,
                    null, notice.code());
            return Flux.just(event("mds-notice", payload(id, null, notice.code(), notice.getMessage())));
        }
        if (error instanceof MdsKnowledgeQa.InvalidCitationException) {
            recordAudit(id, actor, started, MdsBusinessQuery.Intent.KNOWLEDGE_QA,
                    MdsBusinessQuery.KNOWLEDGE_QA_CAPABILITY, MdsQueryAudit.Outcome.FAILED, MdsKnowledgeQa.SOURCE_NAME,
                    null, "KNOWLEDGE_CITATION_INVALID");
            return Flux.just(event(AgentSseEventNames.ERROR,
                    payload(id, null, "KNOWLEDGE_CITATION_INVALID", "回答未通过引用来源核验，已拦截输出，请重试或缩小问题范围。")));
        }
        if (error instanceof ConcurrentModificationException) {
            recordAudit(id, actor, started, null, null, MdsQueryAudit.Outcome.FAILED, null, null,
                    "CONVERSATION_CONFLICT");
            return Flux.just(
                    event(AgentSseEventNames.ERROR, payload(id, null, "CONVERSATION_CONFLICT", "会话已被另一条请求更新，请刷新后重试。")));
        }
        if (error instanceof MdsBusinessQuery.PermissionDenied denied) {
            recordAudit(id, actor, started, MdsBusinessQuery.Intent.BUSINESS_QUERY, denied.capability(),
                    MdsQueryAudit.Outcome.DENIED, null, null, "BUSINESS_PERMISSION_DENIED");
            return denied(id);
        }
        if (error instanceof MdsQueries.QueryDenied
                || (error instanceof ResponseStatusException status && status.getStatusCode().value() == 403)) {
            recordAudit(id, actor, started, null, null, MdsQueryAudit.Outcome.DENIED, null, null,
                    "BUSINESS_PERMISSION_DENIED");
            return denied(id);
        }
        if (error instanceof AgentExecutionException executionError) {
            return handlePlannerFailure(id, actor, started, executionError);
        }
        recordAudit(id, actor, started, null, null, MdsQueryAudit.Outcome.FAILED, null, null, "MDS_QUERY_FAILED");
        return failed(id, error);
    }

    private Flux<ServerSentEvent<?>> handlePlannerFailure(String id, String actor, long started,
            AgentExecutionException error) {
        boolean timedOut = error.getCause() instanceof TimeoutException;
        String errorCode = timedOut ? "QUERY_PLANNER_TIMEOUT" : "QUERY_PLANNER_FAILED";
        recordAudit(id, actor, started, null, null,
                timedOut ? MdsQueryAudit.Outcome.TIMED_OUT : MdsQueryAudit.Outcome.FAILED, null, null, errorCode);
        return Flux.just(event(AgentSseEventNames.ERROR, payload(id, null, errorCode,
                timedOut ? "查询计划生成响应超时，请稍后重试。" : "暂时无法识别这句话。可试试“查询流程详情：完整流程标识”或“查询流程 P1 的最新版”。")));
    }

    private String auditActor(OidcUser user) {
        try {
            return sessions.username(user);
        }
        catch (RuntimeException error) {
            return null;
        }
    }

    private void recordAudit(String requestId, String actor, long started, MdsBusinessQuery.Intent intent,
            String capability, MdsQueryAudit.Outcome outcome, String source, Integer resultCount, String errorCode) {
        try {
            long durationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            audit.append(new MdsQueryAudit(requestId, actor, Instant.now(), intent == null ? null : intent.name(),
                    capability, outcome, source, resultCount, durationMs, errorCode));
        }
        catch (RuntimeException error) {
            log.warn("MDS query audit persistence failed: requestId={}, type={}", requestId,
                    error.getClass().getSimpleName());
        }
        try {
            long durationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            metrics.record(capability, intent, source, outcome, durationMs, resultCount);
        }
        catch (RuntimeException error) {
            log.warn("MDS query metric recording failed: requestId={}, type={}", requestId,
                    error.getClass().getSimpleName());
        }
    }

    private static Flux<ServerSentEvent<?>> denied(String id) {
        return Flux.just(event(AgentSseEventNames.ERROR,
                payload(id, null, "BUSINESS_PERMISSION_DENIED", "当前账号没有访问该 MDS 数据的权限，请联系管理员申请对应业务权限。")));
    }

    private static Flux<ServerSentEvent<?>> failed(String id, RuntimeException error) {
        log.warn("MDS business query failed: executionId={}, type={}", id, error.getClass().getSimpleName());
        return Flux.just(event(AgentSseEventNames.ERROR, payload(id, null, "MDS_QUERY_FAILED", "MDS 查询暂时不可用，请稍后重试。")));
    }

    private static AgentSsePayload payload(String id, AgentSsePayload.Result result, String code, String notice) {
        return new AgentSsePayload(id, null, result, notice, AgentContentFormat.PLAIN_TEXT, null, code);
    }

    record QueryResult(int total, List<?> rows, String source, String capability, String displayMode,
            String criterion) {
        static QueryResult from(AgentQueryResult<?> result, String criterion) {
            return new QueryResult(result.total(), result.rows(), result.source(), result.capability(),
                    result.displayMode(), criterion);
        }
    }

    private static MdsKnowledgeRetriever.Reader knowledgeReader(OidcUser user) {
        var resolved = owner(user);
        return new MdsKnowledgeRetriever.Reader(resolved.issuer(), resolved.subject());
    }

    private static JdbcMdsConversationStore.Owner owner(OidcUser user) {
        if (user == null || user.getIssuer() == null || user.getSubject() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Untrusted or incomplete identity");
        }
        return new JdbcMdsConversationStore.Owner(user.getIssuer().toString(), user.getSubject());
    }

    record ConversationSummary(String id, String title, Instant updatedAt) {
    }

    record ConversationCreated(String id) {
    }

    record ConversationHistory(String id, List<JdbcMdsConversationStore.Turn> turns) {
        ConversationHistory {
            turns = List.copyOf(turns);
        }
    }

    private static ServerSentEvent<AgentSsePayload> event(String name, AgentSsePayload payload) {
        return ServerSentEvent.builder(payload).event(name).build();
    }

    private static void revokeAndInvalidate(MdsSessions sessions, HttpSession session) {
        synchronized (WebUtils.getSessionMutex(session)) {
            try {
                sessions.revoke(session);
            }
            catch (RuntimeException error) {
                log.warn("MDS business-session revocation failed during logout; continuing sign-out ({})",
                        error.getClass().getSimpleName());
            }
            finally {
                session.invalidate();
            }
        }
    }

    private static ResponseEntity<Void> redirect(URI destination) {
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(destination).build();
    }

    record Chat(String message, String conversationId) {
        Chat {
            JdbcMdsConversationStore.validateId(conversationId);
        }

        Chat(String message) {
            this(message, UUID.randomUUID().toString());
        }
    }

    static record LaunchAccess(String issuer, String subject, Set<String> applications) {

        private static final String KEY = LaunchAccess.class.getName();

        private boolean matches(OidcUser user) {
            return issuer.equals(user.getIssuer().toString()) && subject.equals(user.getSubject());
        }

        static void remember(HttpSession session, OAuth2AuthenticationToken authentication) {
            var user = (OidcUser) authentication.getPrincipal();
            var applications = new HashSet<String>();
            if (session.getAttribute(KEY) instanceof LaunchAccess previous && previous.matches(user)) {
                applications.addAll(previous.applications());
            }
            applications.add(authentication.getAuthorizedClientRegistrationId());
            session.setAttribute(KEY,
                    new LaunchAccess(user.getIssuer().toString(), user.getSubject(), Set.copyOf(applications)));
        }

        static AuthorizationDecision decide(HttpSession session, Object principal, String application) {
            return new AuthorizationDecision(session != null && principal instanceof OidcUser user
                    && session.getAttribute(KEY) instanceof LaunchAccess access && access.matches(user)
                    && access.applications().contains(application));
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class Security {

        @Bean
        ServletListenerRegistrationBean<HttpSessionMutexListener> sessionMutex() {
            return new ServletListenerRegistrationBean<>(new HttpSessionMutexListener());
        }

        @Bean
        SecurityFilterChain security(HttpSecurity http, @Value("${mds.ui-origin}") String mdsUi,
                ClientRegistrationRepository registrations, MdsSessions sessions) {
            var cors = new CorsConfiguration();
            cors.setAllowedOrigins(List.of(mdsUi));
            cors.setAllowedMethods(List.of("POST"));
            cors.setAllowCredentials(true);
            var source = new UrlBasedCorsConfigurationSource();
            source.registerCorsConfiguration("/mds/session", cors);
            source.registerCorsConfiguration("/mds/logout", cors);
            http.cors(config -> config.configurationSource(source));
            http.csrf(csrf -> csrf.ignoringRequestMatchers("/mds/session", "/mds/logout"));
            http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/launch/mds", "/launch/assistant", "/error", "/actuator/health",
                        "/actuator/prometheus")
                .permitAll()
                .requestMatchers("/mds/logout")
                .authenticated()
                .requestMatchers("/mds/**")
                .access((authentication, context) -> LaunchAccess.decide(context.getRequest().getSession(false),
                        authentication.get().getPrincipal(), "mds"))
                .requestMatchers("/", "/index.html", "/api/**", "/app.js", "/app.css")
                .access((authentication, context) -> LaunchAccess.decide(context.getRequest().getSession(false),
                        authentication.get().getPrincipal(), "assistant"))
                .anyRequest()
                .denyAll());
            http.oauth2Login(login -> login.loginPage("/launch/assistant")
                .tokenEndpoint(endpoint -> endpoint.accessTokenResponseClient(MaxKeyTokenResponse.client()))
                .failureHandler((request, response, error) -> {
                    var code = error instanceof OAuth2AuthenticationException oauth ? oauth.getError().getErrorCode()
                            : error.getClass().getSimpleName();
                    org.slf4j.LoggerFactory.getLogger(MdsWeb.class).warn("MaxKey sign-in failed: {}", code);
                    response.sendError(HttpStatus.UNAUTHORIZED.value(), "MaxKey sign-in failed");
                })
                .successHandler((request, response, auth) -> {
                    var client = (OAuth2AuthenticationToken) auth;
                    LaunchAccess.remember(request.getSession(), client);
                    response
                        .sendRedirect("mds".equals(client.getAuthorizedClientRegistrationId()) ? "/mds/complete" : "/");
                }));
            var endSession = requireEndSessionEndpoint(registrations);
            http.logout(logout -> logout.addLogoutHandler((request, response, authentication) -> {
                var session = request.getSession(false);
                if (session != null) {
                    revokeAndInvalidate(sessions, session);
                }
            }).logoutSuccessUrl(endSession.toString()));
            return http.build();
        }

        static URI requireEndSessionEndpoint(ClientRegistrationRepository registrations) {
            var registration = registrations.findByRegistrationId("assistant");
            if (registration == null) {
                throw new IllegalStateException("OIDC client registration 'assistant' is missing");
            }
            var endpoint = registration.getProviderDetails().getConfigurationMetadata().get("end_session_endpoint");
            if (!(endpoint instanceof String value) || value.isBlank()) {
                throw new IllegalStateException("OIDC provider 'assistant' must declare end_session_endpoint");
            }
            return URI.create(value);
        }

    }

}
