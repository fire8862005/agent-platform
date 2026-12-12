package com.example.onboarding;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.PackageTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import io.micrometer.observation.ObservationRegistry;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.JdbcConversationHistoryStore;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** G4 外部业务包接入成本验收：离线验证最小问答与持久 RAG 客服的阻塞/SSE 结果及禁入符号零命中。 */
class ExternalBusinessOnboardingTest {

    private static AgentClientFactory factory() {
        var props = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), props,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, props);
    }

    private static ChatModel model(String reply, List<String> prompts) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                if (prompts != null) {
                    prompts.add(prompt.getContents());
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
    }

    @Test
    void minimalQaServiceWorksForBlockingAndSseWithBothOverloads() {
        var prompts = new CopyOnWriteArrayList<String>();
        var m = model("请在订单页提交退款申请。", prompts);
        var viaModel = new MinimalQaService(factory(), m);
        var viaBuilder = new MinimalQaService(factory(), ChatClient.builder(m));

        var sync = viaModel.ask("怎么申请退款？");
        assertThat(sync.answer()).isEqualTo("请在订单页提交退款申请。");
        assertThat(sync.executionId()).isNotBlank();

        var events = viaBuilder.askStream("怎么申请退款？").collectList().block(Duration.ofSeconds(5));
        assertThat(events).extracting(ServerSentEvent::event).contains("start", "delta", "complete");
        assertThat(prompts).hasSize(2).allSatisfy(p -> assertThat(p).contains("你是帮助助手"));
    }

    @Test
    void persistentRagSupportServiceWorksAcrossBlockingSseFollowUpAndRejectsInvalidCitation() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa",
                "");
        new ResourceDatabasePopulator(new ClassPathResource("agent-conversation-schema.sql")).execute(dataSource);
        var store = new JdbcConversationHistoryStore(dataSource);
        var alice = new Key(PersistentRagSupportService.NAMESPACE, "shop", "alice", "conv-1");
        store.create(alice);

        var prompts = new CopyOnWriteArrayList<String>();
        var service = new PersistentRagSupportService(factory(), model("14天内可退货 [1]。", prompts), store,
                (caller, q) -> "shop".equals(caller.tenantId()) ? List
                    .of(Document.builder().id("policy-14d").text("14天内无理由退货").metadata(Map.of("title", "退货政策")).build())
                        : List.of());

        // Turn 1: blocking
        var turn1 = service.answer(alice, UUID.randomUUID(), "退货期限是多久？");
        assertThat(turn1.answer()).isEqualTo("14天内可退货 [1]。");
        assertThat(turn1.sources()).containsExactly(new PersistentRagSupportService.Source("policy-14d", "退货政策"));

        // Turn 2: SSE streaming with persisted history
        var sseEvents = service.answerStream(alice, UUID.randomUUID(), "周末算在内吗？")
            .collectList()
            .block(Duration.ofSeconds(5));
        assertThat(sseEvents).extracting(ServerSentEvent::event).contains("start", "delta", "complete");
        var complete = sseEvents.stream().filter(e -> "complete".equals(e.event())).findFirst().orElseThrow();
        assertThat(complete.data()).isEqualTo(new PersistentRagSupportService.Reply("14天内可退货 [1]。",
                List.of(new PersistentRagSupportService.Source("policy-14d", "退货政策"))));
        assertThat(prompts.get(1)).contains("退货期限是多久？", "14天内可退货 [1]。");
        assertThat(store.recent(alice, 5).version().revision()).isEqualTo(2);

        // Invalid citation rejected without committing turn or emitting complete
        var badService = new PersistentRagSupportService(factory(), model("编造来源 [99]", null), store, (caller, q) -> List
            .of(Document.builder().id("policy-14d").text("14天内无理由退货").metadata(Map.of("title", "退货政策")).build()));
        var errorEvents = badService.answerStream(alice, UUID.randomUUID(), "再问一次")
            .collectList()
            .block(Duration.ofSeconds(5));
        assertThat(errorEvents).extracting(ServerSentEvent::event).contains("error").doesNotContain("complete");
        assertThat(store.recent(alice, 5).version().revision()).isEqualTo(2);
    }

    private static final Set<String> SPEC_FORBIDDEN_FQNS = Set.of(
            "quick.start.boot.agentplatform.springai.AgentRequestContext",
            "org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor",
            "quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator",
            "org.springframework.ai.tokenizer.JTokkitTokenCountEstimator", "reactor.core.scheduler.Schedulers",
            "quick.start.boot.agentplatform.springai.EvidencePolicy");

    private static final Set<String> SPEC_FORBIDDEN_INTERNAL_TYPES = SPEC_FORBIDDEN_FQNS.stream()
        .map(fqn -> fqn.replace('.', '/'))
        .collect(java.util.stream.Collectors.toUnmodifiableSet());

    @Test
    void externalBusinessSamplesHaveZeroForbiddenImportsAndSymbols() throws Exception {
        Path sourceDir = Path.of("src/test/java/com/example/onboarding");
        List<Path> allSources;
        try (Stream<Path> walk = Files.walk(sourceDir)) {
            allSources = walk.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".java"))
                .sorted()
                .toList();
        }
        Set<String> testClassNames = allSources.stream()
            .map(p -> p.getFileName().toString())
            .filter(name -> name.endsWith("Test.java"))
            .map(name -> name.substring(0, name.length() - ".java".length()))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<Path> businessSources = allSources.stream()
            .filter(p -> !p.getFileName().toString().endsWith("Test.java"))
            .toList();
        assertThat(businessSources).extracting(p -> p.getFileName().toString())
            .contains("MinimalQaService.java", "PersistentRagSupportService.java");

        List<String> sourceViolations = new ArrayList<>();
        for (Path source : businessSources) {
            sourceViolations.addAll(auditSource(source));
        }
        assertThat(sourceViolations).as("source import/wildcard/fqn violations across %s", businessSources).isEmpty();

        Path classesDir = Path.of("target/test-classes/com/example/onboarding");
        List<Path> businessClasses;
        try (Stream<Path> walk = Files.walk(classesDir)) {
            businessClasses = walk.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".class"))
                .filter(p -> !isExcludedTestClassFile(p.getFileName().toString(), testClassNames))
                .sorted()
                .toList();
        }
        assertThat(businessClasses).extracting(p -> p.getFileName().toString())
            .contains("MinimalQaService.class", "PersistentRagSupportService.class",
                    "PersistentRagSupportService$Reply.class")
            .doesNotContain("PersistentRagSupportService$PublicEvents.class");

        List<String> bytecodeViolations = new ArrayList<>();
        for (Path classFile : businessClasses) {
            bytecodeViolations.addAll(auditClassFile(classFile));
        }
        assertThat(bytecodeViolations).as("Spec 7.3 bytecode symbol violations across %s", businessClasses).isEmpty();

        // 自证审计器对真实违规有效（ChatClient.Builder.clone() 与匿名 EvidencePolicy 子类 .class）
        List<String> probeViolations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            for (Path probeClass : walk.filter(Files::isRegularFile)
                .filter(p -> p.getFileName()
                    .toString()
                    .startsWith("ExternalBusinessOnboardingTest$ForbiddenAuditProbe"))
                .sorted()
                .toList()) {
                probeViolations.addAll(auditClassFile(probeClass));
            }
        }
        assertThat(probeViolations).anySatisfy(v -> assertThat(v).contains("ChatClient$Builder.clone"))
            .anySatisfy(v -> assertThat(v).contains("EvidencePolicy"));
    }

    /** Round 3 P2: 正反向验证 G4 审计器覆盖未使用普通/静态导入、通配符、泛型 Signature、全限定引用与含 Test 字样的业务辅助类。 */
    @Test
    void auditDetectsUnusedImportsStaticImportsGenericSignaturesAndDoesNotSkipHelperNamedWithTest(@TempDir Path tempDir)
            throws Exception {
        // 1) 未使用普通导入 + 未使用静态导入 + 泛型字段 Signature<全限定 AgentRequestContext>
        Path reviewSrc = tempDir.resolve("AuditCase.java");
        Files.writeString(reviewSrc, """
                package com.example.onboarding.synthetic;
                import java.util.List;
                import quick.start.boot.agentplatform.springai.AgentRequestContext;
                import static reactor.core.scheduler.Schedulers.immediate;
                class AuditCase {
                    List<quick.start.boot.agentplatform.springai.AgentRequestContext> contexts;
                    List<quick.start.boot.agentplatform.springai.EvidencePolicy> methodSig() { return List.of(); }
                }
                """, StandardCharsets.UTF_8);
        Path outDir = tempDir.resolve("classes");
        Files.createDirectories(outDir);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler.run(null, null, null, "-cp", System.getProperty("java.class.path"), "-d", outDir.toString(),
                reviewSrc.toString()))
            .isZero();

        List<String> srcViolations = auditSource(reviewSrc);
        assertThat(srcViolations).anySatisfy(v -> assertThat(v).contains("AgentRequestContext"))
            .anySatisfy(v -> assertThat(v).contains("Schedulers.immediate"))
            .anySatisfy(v -> assertThat(v).contains("EvidencePolicy"));

        Path compiledClass = outDir.resolve("com/example/onboarding/synthetic/AuditCase.class");
        List<String> clsViolations = auditClassFile(compiledClass);
        assertThat(clsViolations).anySatisfy(v -> assertThat(v).contains("AgentRequestContext"))
            .anySatisfy(v -> assertThat(v).contains("EvidencePolicy"));

        // 2) 合法业务类（含名称带 Test 的辅助类，如 AbTestHelper）不被误排且合法使用 ChatClient.Builder 零违规
        Path helperSrc = tempDir.resolve("AbTestHelper.java");
        Files.writeString(helperSrc, """
                package com.example.onboarding.synthetic;
                import org.springframework.ai.chat.client.ChatClient;
                class AbTestHelper {
                    ChatClient.Builder accept(ChatClient.Builder builder) { return builder; }
                }
                """, StandardCharsets.UTF_8);
        assertThat(compiler.run(null, null, null, "-cp", System.getProperty("java.class.path"), "-d", outDir.toString(),
                helperSrc.toString()))
            .isZero();
        assertThat(auditSource(helperSrc)).isEmpty();
        assertThat(auditClassFile(outDir.resolve("com/example/onboarding/synthetic/AbTestHelper.class"))).isEmpty();
        assertThat(isExcludedTestClassFile("AbTestHelper.class", Set.of("ExternalBusinessOnboardingTest"))).isFalse();
        assertThat(isExcludedTestClassFile("ExternalBusinessOnboardingTest.class",
                Set.of("ExternalBusinessOnboardingTest")))
            .isTrue();
        assertThat(isExcludedTestClassFile("ExternalBusinessOnboardingTest$ForbiddenAuditProbe$1.class",
                Set.of("ExternalBusinessOnboardingTest")))
            .isTrue();
        // 3) Round 4 R4: 跨行普通导入、跨行静态导入（含注释）与跨行全限定泛型引用均由 Java Compiler Tree API 检出
        Path multilineImportSrc = tempDir.resolve("MultilineImportCase.java");
        Files.writeString(multilineImportSrc, """
                package com.example.onboarding.synthetic;
                import java.util.List;
                import quick.start.boot.agentplatform.springai
                    .AgentRequestContext;
                import static reactor.core.scheduler
                    ./* inline comment */Schedulers.immediate;
                class MultilineImportCase {
                    List<quick.start.boot.agentplatform.springai
                        .EvidencePolicy> policies;
                }
                """, StandardCharsets.UTF_8);
        assertThat(auditSource(multilineImportSrc)).anySatisfy(v -> assertThat(v).contains("AgentRequestContext"))
            .anySatisfy(v -> assertThat(v).contains("Schedulers.immediate"))
            .anySatisfy(v -> assertThat(v).contains("EvidencePolicy"));
    }

    private static boolean isExcludedTestClassFile(String fileName, Set<String> testClassNames) {
        for (String testClass : testClassNames) {
            if (fileName.equals(testClass + ".class") || fileName.startsWith(testClass + "$")) {
                return true;
            }
        }
        return false;
    }

    private static List<String> auditSource(Path source) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        String file = source.getFileName().toString();
        List<String> violations = new ArrayList<>();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null,
                StandardCharsets.UTF_8)) {
            var units = fileManager.getJavaFileObjects(source);
            var task = (JavacTask) compiler.getTask(null, fileManager, diagnostics, null, null, units);
            for (CompilationUnitTree unit : task.parse()) {
                for (ImportTree importTree : unit.getImports()) {
                    String target = importTree.getQualifiedIdentifier().toString();
                    if (target.endsWith(".*")) {
                        violations.add(file + ": wildcard import " + target);
                        continue;
                    }
                    for (String forbidden : SPEC_FORBIDDEN_FQNS) {
                        if (target.equals(forbidden) || target.startsWith(forbidden + ".")) {
                            violations.add(file + ": forbidden import " + target);
                        }
                    }
                }
                new TreeScanner<Void, Void>() {
                    @Override
                    public Void visitPackage(PackageTree node, Void unused) {
                        return null;
                    }

                    @Override
                    public Void visitImport(ImportTree node, Void unused) {
                        return null;
                    }

                    @Override
                    public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                        String qualified = node.toString();
                        if (SPEC_FORBIDDEN_FQNS.contains(qualified)) {
                            violations.add(file + ": forbidden qualified reference " + qualified);
                        }
                        return super.visitMemberSelect(node, unused);
                    }
                }.scan(unit, null);
            }
        }
        List<Diagnostic<? extends JavaFileObject>> errors = diagnostics.getDiagnostics()
            .stream()
            .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
            .toList();
        if (!errors.isEmpty()) {
            throw new IllegalStateException("failed to parse " + file + ": " + errors);
        }
        return violations;
    }

    private static List<String> auditClassFile(Path classFile) throws Exception {
        ClassModel model = ClassFile.of().parse(Files.readAllBytes(classFile));
        String file = classFile.getFileName().toString();
        List<String> violations = new ArrayList<>();
        model.superclass().ifPresent(sc -> checkForbiddenType(file, "extends", sc.asInternalName(), violations));
        for (ClassEntry iface : model.interfaces()) {
            checkForbiddenType(file, "implements", iface.asInternalName(), violations);
        }
        model.findAttribute(Attributes.signature())
            .ifPresent(
                    sig -> checkForbiddenDescriptor(file, "classSignature", sig.signature().stringValue(), violations));
        for (var field : model.fields()) {
            String name = field.fieldName().stringValue();
            checkForbiddenDescriptor(file, "field:" + name, field.fieldType().stringValue(), violations);
            field.findAttribute(Attributes.signature())
                .ifPresent(sig -> checkForbiddenDescriptor(file, "fieldSignature:" + name,
                        sig.signature().stringValue(), violations));
        }
        for (var method : model.methods()) {
            String name = method.methodName().stringValue();
            checkForbiddenDescriptor(file, "method:" + name, method.methodType().stringValue(), violations);
            method.findAttribute(Attributes.signature())
                .ifPresent(sig -> checkForbiddenDescriptor(file, "methodSignature:" + name,
                        sig.signature().stringValue(), violations));
            method.findAttribute(Attributes.code()).ifPresent(code -> {
                code.findAttribute(Attributes.localVariableTable())
                    .ifPresent(lvt -> lvt.localVariables()
                        .forEach(lv -> checkForbiddenDescriptor(file, "local:" + lv.name().stringValue(),
                                lv.type().stringValue(), violations)));
                code.findAttribute(Attributes.localVariableTypeTable())
                    .ifPresent(lvtt -> lvtt.localVariableTypes()
                        .forEach(lv -> checkForbiddenDescriptor(file, "localSignature:" + lv.name().stringValue(),
                                lv.signature().stringValue(), violations)));
            });
        }
        for (PoolEntry entry : model.constantPool()) {
            if (entry instanceof ClassEntry cls) {
                checkForbiddenType(file, "typeRef", cls.asInternalName(), violations);
            }
            else if (entry instanceof MemberRefEntry ref) {
                String owner = ref.owner().asInternalName();
                String member = ref.name().stringValue();
                checkForbiddenType(file, "memberOwner", owner, violations);
                checkForbiddenDescriptor(file, "memberType:" + member, ref.type().stringValue(), violations);
                if ("org/springframework/ai/chat/client/ChatClient$Builder".equals(owner) && "clone".equals(member)) {
                    violations.add(file + ": forbidden call ChatClient$Builder.clone()");
                }
            }
            else if (entry instanceof MethodTypeEntry methodType) {
                checkForbiddenDescriptor(file, "methodType", methodType.descriptor().stringValue(), violations);
            }
        }
        return violations;
    }

    private static void checkForbiddenType(String file, String kind, String internalName, List<String> violations) {
        if (SPEC_FORBIDDEN_INTERNAL_TYPES.contains(internalName)) {
            violations.add(file + ": forbidden " + kind + " " + internalName);
        }
    }

    private static void checkForbiddenDescriptor(String file, String kind, String descriptor, List<String> violations) {
        for (String forbidden : SPEC_FORBIDDEN_INTERNAL_TYPES) {
            String prefix = "L" + forbidden;
            int idx = descriptor.indexOf(prefix);
            while (idx >= 0) {
                int end = idx + prefix.length();
                if (end < descriptor.length()) {
                    char next = descriptor.charAt(end);
                    if (next == ';' || next == '<' || next == '.' || next == '$') {
                        violations.add(file + ": forbidden " + kind + " " + forbidden);
                        break;
                    }
                }
                idx = descriptor.indexOf(prefix, end);
            }
        }
    }

    /** 仅用于验证字节码审计器能够准确捕获 Spec 7.3 禁止的 ChatClient.Builder.clone() 与 EvidencePolicy。 */
    @SuppressWarnings("unused")
    private static final class ForbiddenAuditProbe {

        static Object trigger(ChatClient.Builder builder) {
            var cloned = builder.clone();
            var policy = new quick.start.boot.agentplatform.springai.EvidencePolicy() {
            };
            return List.of(cloned, policy);
        }

    }

}
