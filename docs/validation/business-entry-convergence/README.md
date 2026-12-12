# 业务接入面收敛（Phase 2）验收记录

规范依据：[2026-12-12-business-entry-convergence-spec.md](../../session/2026-12-12-business-entry-convergence-spec.md)

## 1. 代码标识与环境基线（G0）

- 基线 `80b2087`；分支 `codex/upgrade-spring-boot-4-spring-ai-2`。
- 提交顺序：`44579cb` 文本预算、`69fedbd` 检索与会话、`04a0a02` 样例迁移、`4f638a5` 外部业务包验收、`d132dec` 站点与验收归档。
- 工具版本：
  - JDK：Eclipse Adoptium Temurin `25.0.4.1`（`C:\Users\roggie\.jdks\temurin-25.0.4.1`）
  - Maven：`3.8.9`
  - Python：`3.13.13`
  - Hugo：`v0.171.1-006b48155af45ba70892ba22d798eb547f18e113`
  - 质量工具：`crapper.cmd`、`dryer.cmd`、`mutator.cmd`（`C:\Users\roggie\.local\bin\`）
- 全仓基线命令：`. .\scripts\use-jdk25.ps1; mvn -B -ntp verify`
  - 退出码：`0`（总耗时 `05:28 min`，19 模块全部 `SUCCESS`）
  - 测试汇总：`2670` tests run，`0` failures，`0` errors，`21` conditional skips（18 个含测试模块，另加父 POM）
  - 基线条件跳过明细（共 21 项，均依赖真实 PostgreSQL/MySQL/外部服务或样例夹具开关）：
    - `quick-start-boot-agent-knowledge-pgvector`：`PgVectorKnowledgeRepositoryPgTest`（2）
    - `quick-start-boot-demo-app`：`BookingAssistantConfigurationTest`（2）
    - `mds-assistant`：`DocxBlockParserTest`（1）、`JdbcMdsConversationStoreMySqlTest`（1）、`MdsPlannerFixtureExportTest`（1）、`MdsPostgresStorageTest`（4）、`PgMdsKnowledgeStoreTest`（5）
    - `quick-start-boot-agent-ruoyi-mcp-adapter-sample`：`RuoyiLiveIntegrationTest`（3）
    - `quick-start-boot-agent-context-rag-sample`：`ContextRagApplicationPgTest`（1）、`PgKnowledgeLibraryTest`（1）

### G0 基线 `AgentClientFactory.Builder` 公开 API（`javap -public`）

```text
public final class quick.start.boot.agentplatform.springai.AgentClientFactory {
  public AgentClientFactory(AgentRequestExecutor, AgentProperties);
  public AgentClientFactory$Builder builder(String, ChatClient$Builder);
}
public final class quick.start.boot.agentplatform.springai.AgentClientFactory$Builder {
  public Builder tools(ToolCallbackProvider...);
  public Builder toolResolver(AgentToolResolver);
  public Builder evidencePolicy(EvidencePolicy);
  public Builder executionPolicy(AgentExecutionPolicy);
  public Builder context(ContextBudgetAdvisor, ContextSectionSource...);
  public Builder advisors(Advisor...);
  public Builder answerHistory(AgentAnswerHistory);
  public Builder apply(Consumer<Builder>);
  public AgentClient build();
}
```

### G0 计划变更与删除项清单

- **D1**：`AgentClientFactory` 新增 `builder(String, ChatModel)`；`AgentClientFactory.Builder` 新增且仅新增公开方法 `system(String)`、`options(ChatOptions.Builder<?>)`、`nativeBuilder(Consumer<ChatClient.Builder>)`；禁止 `evidencePolicy` 重复声明；单次构建守卫（首次 `build()` 前置 `built = true`，之后所有配置方法与 `build()` 抛 `IllegalStateException("builder already built")`）。
- **D2**：`ContextBudgetAdvisor` 新增 `textTokens(int, int, int)`、`textTokens(ContextBudget)` 与实例方法 `withOverflowReducer(ContextOverflowReducer)`；删除静态三参 `withOverflowReducer(ContextBudget, ToLongFunction<Prompt>, ContextOverflowReducer)`（原 5 处调用均在 `ContextBudgetAdvisorTest`）。迁移 `samples/` 中 9 处文本预算构造（7 处 main、2 处 test），保留分块与能力渲染的 tokenizer。
- **D3**：新增 `springai.rag.AgentRag`（`AuthorizedDocumentRetriever`、`cited`、`grounded`、`augmented`、不可变 `Cited`）、`CitationVerifier.groundedEvidencePolicy()`、包内 `CitedRagAdvisor` 及 `CitedQueryAugmenter` 同包复制方法；升级 `AdvisorCompositionValidator` 强制 `Memory < RAG` 及编号适配器唯一性与顺序约束。迁移 `PersistentSupportConversation`、`CustomerSupportAgent`、`MdsKnowledgeQa`；删除 `PersistentSupportConversation.verifiedCitationPolicy()`。
- **D4**：`AgentConversations` 新增 `memory()` 与 `requestBuilder(Key, String)`，构建期绑定唯一 `MessageChatMemoryAdvisor`（不再在请求 `configure` 中动态挂入）；`ConversationSupport` 新增 `scoped(store, namespace, recentTurns)` 及 `Scoped`（`history()`、`history(projection)`、`request`、`requestBuilder`），删除两个静态 `ConversationSupport.history(...)`（原 14 处调用在 `ConversationSupportTest`、1 处在 `PersistentSupportConversation`）。

## 2. 门禁状态总览

| 门禁 | 说明 | 状态 | 证据摘要 |
| --- | --- | --- | --- |
| G0 | 基线与调用点固定 | PASS | `80b2087`，19 模块共 2670 项，0 失败、0 错误、21 项条件跳过；已固定 `javap -public` 基线与删除/迁移清单 |
| G1 | D1 构建与 D2 预算 | PASS | `AgentCompositionBuilderTest`、`ContextBudgetAdvisorTest` 及 D1/D2 迁移样例全绿；`Builder` 仅增 `system` / `options` / `nativeBuilder` |
| G2 | D3 RAG 与引用 | PASS（第五轮） | `AgentRagTest` 24/24，覆盖 SSE 首轮后阻塞、流式追问，原始记忆、模型输入和检索身份均保留。此前四轮的顺序、工具及上下文复验见第 3 节。 |
| G3 | D4 会话与路由 | PASS | `AgentConversationsTest`（5/5）、`ConversationSupportTest`（含 2 项非缓存动态路由与跨模型窗口测试）、`PersistentSupportConversationTest`、`CustomerSupportAgentTest`、`SupportConversationHttpExampleTest` 全绿 |
| G4 | 业务接入成本验收 | PASS（四轮修正复验通过） | 独立外部包 `com.example.onboarding` 全量源码改用 JDK Java Compiler Tree API（`JavacTask.parse()` + `TreeScanner`，覆盖跨行普通/静态/通配符导入与跨行全限定引用）+ JDK 25 `ClassFile` 字节码审计（含类/字段/方法/局部变量泛型 `SignatureAttribute`，按 `*Test.java` 精确排除测试类）：0 通配符导入、Spec 7.3 全部禁入符号 0 命中；`ExternalBusinessOnboardingTest` 4/4 通过（含 `AuditReview` 与 `ImportBoundary` 同款正反向验证）；`javap -public` 确认 `Builder` 仅增 `system`/`options`/`nativeBuilder` |
| G5 | 完整回归与实库 / 无 RAG JVM | PASS（含真实 PG/MySQL 补验） | 全仓 19 模块在隔离 Docker PostgreSQL 17（pgvector 0.8.1）与 MySQL 8.4.3 环境下 `mvn -B -ntp verify` 退出码 `0`（`2718` tests run，0 失败/错误，`5` 项非数据库外部依赖跳过，16 项真实数据库集成测试全部实跑通过）；另补验 Phase 2 持久多轮会话与任务状态在真实 PG 17 全绿；`verify-scenarios.py` 9/9 通过（`unique_tests=792`）；独立无 RAG JVM 实测 `PASS` |
| G6 | 结构复杂度、重复与变异 | PASS | 前四轮新增或修改方法 `CRAP < 10.0`，变异结果见第 3 节。第五轮 `AgentRag` 和 `QueryTransformerInput` 的 CRAP 最高 6.0，`dryer --threshold 0.80` 无命中，独立重放 33/33 个变异均触发测试失败。 |
| G7 | 文档构建与交付检查 | PASS | `render_architecture.py --check`（24 SVG + 11 图示页一致）、`check_docs.py`（0 错链/缺锚点/问题）、`hugo --source site --gc --minify`（146 页）、`check_site.py`（71 HTML / 285 图片引用 / 0 错链）、`encoding_guard.py`、`git diff --check` 全过；旧 API 残留 `git grep` 为 0 |

### 第五轮复核（2026-12-12）

下列结果补充 G2、G5、G6、G7。此前的数字保留为各轮记录。

- 先复跑既有边界探针：导入和泛型签名禁入检查通过；阻塞与流式场景下，11 个共享数组节点只产生 11 个副本。业务枚举、记录、身份映射和排序映射仍被拒绝。
- 使用本机 Spring AI 2.0.2 的 `MessageWindowChatMemory`、模拟 `ChatModel` 和 OpenAI SDK 的真实 `FinishReason.Value`，先执行 SSE 再分别阻塞、流式追问。修复前两例都在检索前报错。现在仅从改写器看到的助手历史中省略不支持的元数据字段，原记忆和模型输入保留原值。业务参数中嵌套的助手消息仍严格校验。未调用外部模型服务。
- 复制和循环检查移至包内 `QueryTransformerInput`，每步独享。授权检索只接收改写文字和原执行身份；从改写结束到后处理开始，供应商对象的哈希调用为 0。知识库以信用卡退款追问示例说明可见范围。
- 全仓 `mvn -B -ntp -o verify`：19 模块成功，2,718 项，0 失败，0 错误，21 跳过。随后集中配置列表复制、精简媒体分支并加强断言，最终 `-pl agent-platform-spring-ai -am` 带 JaCoCo 再跑 `verify`，347 项全部通过（含 `AgentRagTest` 24 项）。
- `AgentRag` 和 `QueryTransformerInput`：CRAP 最高 6.0，`dryer --threshold 0.80` 无命中。对变异工具结果按 UTF-8 字节位置逐一重编译、独立运行 `AgentRagTest`，初次重放识别出工具误报的两个存活项；补齐数组空元素断言并删除冗余空媒体分支后，最终 33/33 均触发测试失败。
- 站点重建 146 页，检查 71 个 HTML，无缺失链接或锚点；24 张 SVG 和 11 个图示页一致。

## 3. 分步实施与验证日志

### G0（基线固定）

- 已完成基线 `mvn -B -ntp verify`、`javap -public` 捕获及 `git grep` 调用点盘点。

### G1（D1 构建收敛 + D2 文本预算收敛）

- **代码变更**：
  - `AgentClientFactory` 新增 `builder(String, ChatModel)`；`Builder` 新增 `system(String)`、`options(ChatOptions.Builder<?>)`（调用 `options.clone()` 隔离外部可变 Builder，校验返回非空且与源不是同一引用）、`nativeBuilder(Consumer<ChatClient.Builder>)`；禁止 `evidencePolicy(...)` 重复声明（`IllegalStateException("evidence policy already configured")`）；在所有配置方法及 `build()` 入口执行单次使用守卫（`IllegalStateException("builder already built")`，并在任何回调与副作用前锁定 `built = true`）。
  - `ContextBudgetAdvisor` 新增 `textTokens(int, int, int)`、`textTokens(ContextBudget)` 与实例方法 `withOverflowReducer(ContextOverflowReducer)`；删除静态三参 `withOverflowReducer(ContextBudget, ToLongFunction<Prompt>, ContextOverflowReducer)`。
  - 迁移调用方：`BookingAgent`、`LegalCaseAgent`、`MdsAssistant`、`ContextRagApplication`、`CustomerSupportDemo`、`PersistentSupportDemo`、`DemoMcpConfiguration`、`DemoRuntimeConfiguration`、`ContextBudgetAdvisorTest`、`AgentCompositionBuilderTest`、`PersistentConversation` Javadoc（保留原生对比示例）。
- **验证结果**：`AgentCompositionBuilderTest`、`ContextBudgetAdvisorTest` 及对应样例测试全部通过（0 失败，0 跳过）。

### G2（D3 受管授权引用 RAG）

- **代码变更**：
  - 新增公开入口 `AgentRag`（`AuthorizedDocumentRetriever`、`cited`、`grounded`、`augmented`、不可变 `Cited`，含 `withQueryTransformers`、`withPostProcessors`、`withAugmenter`、`requireGrounded`）及包内 `CitedRagAdvisor`（委托单一 `RetrievalAugmentationAdvisor`，order 为 `ToolCallingAdvisor.DEFAULT_ORDER - 1`）。
  - `AgentRag` 对 `QueryTransformer` 链增加守卫包装，防御性拷贝 `history` 与 `context`，拒绝丢失或篡改 `ADVISOR_CONTEXT_KEY`；同步固定 `Runnable::run` 与 `Schedulers.immediate()` 以在当前 Advisor 线程内联执行、避免额外线程切换（注意：不保证跨线程 `ThreadLocal` 传播，执行器本身运行在 `boundedElastic`，检索身份统一通过回调参数 `caller` 显式读取）。
  - `CitedQueryAugmenter` 新增包内 `hasSourceMapper()` 与 `withSourceMapper(...)`（禁止双 mapper 覆盖）；`CitationVerifier` 新增 `groundedEvidencePolicy()`（命名私有静态类 `GroundedEvidencePolicy`：基于真实 `trace` 与 `executionId` 重建 override，拒绝 `BLOCKED`，将重复 `citationIndex` 引起的 `IllegalArgumentException` 转为 `IllegalStateException("answer has missing or invalid citations", cause)`，保持既有 `verify(Answer)` 契约不变）。
  - `AdvisorCompositionValidator`、`AgentClientConfig`、`PreparedRequestAssembly`、`ManagedToolsAdvisor` 按可选类加载识别 `CitedRagAdvisor`，在构建期、请求准备期与最终 Advisor 链首共同强制 `MemoryAdvisor < 已知 RAG`、`CitedRagAdvisor < ToolAdvisor`、`CitedRagAdvisor < ManagedToolLoopAdvisor`，以及 `CitedRagAdvisor` 唯一、不可被移除/替换或动态注入。
  - **Codex 终审 G2 回归修复**：原生 `ChatClient.Builder` 配置了自定义自动 `ToolCallingAdvisor` 顺序且未调用 `.context(...)` 时，Spring AI 2.0.2 仅在 `call()`/`stream()` 内部才经 `autoRegisterToolCallingAdvisor()` 插入该 `ToolAdvisor`。当自动 `ToolAdvisor` 顺序早于或等于 `CitedRagAdvisor`（包括极端值 `Integer.MIN_VALUE + 1`、`DEFAULT_ORDER - 2`、`DEFAULT_ORDER - 1`），旧实现会在真实两轮工具问答中检索两次并触发 `duplicate citationIndex: 1`（阻塞与流式红灯测试已先复现）。修复方式：不反射 Spring AI 私有字段、不新增任何公开 API 或注册钩子，将 `ManagedToolsAdvisor` 顺序设为 `Integer.MIN_VALUE` 并在 `PreparedRequestAssembly` 置于 `DefaultChatClientRequestSpec` 链首，在 `adviseCall` / `adviseStream` 入口对 `chain.getCallAdvisors()` / `chain.getStreamAdvisors()` 执行统一的 `AdvisorCompositionValidator.validateRequest(...)`；不支持的自动工具顺序在任何检索、工具调用和模型调用前即明确抛 `IllegalArgumentException("CitedRagAdvisor must precede ToolAdvisor")` 拒绝，而合法顺序（默认顺序、`DEFAULT_ORDER + 50`、显式 `ToolAdvisor`、`.context(...)`）在真实阻塞与流式工具回合中均只检索一次。
  - **Codex 二轮终审 R1–R4 根因修复**（全部先编写正式红灯测试复现 13/13 失败，再根因修复并复验 Codex 独立复现程序 `target/phase2-codex-review/{OrderReview,BudgetReview,HistoryReview}.java`）：
    - **R1（P0）`PriorityOrdered` 绕过工具授权 & R2（P1）同序 Advisor 副作用（统一顺序治理）**：
      - 根因：Spring AI 2.0.2 `DefaultAroundAdvisorChain.Builder.pushAll` 先将输入列表通过 `Deque::push` **反序入栈**再执行 Spring `OrderComparator.sort`（`PriorityOrdered` 永远早于普通 `Ordered`，无视数值 `getOrder()`）。原实现仅以普通 `Ordered(Integer.MIN_VALUE)` + `addFirst` 挂载 `ManagedToolsAdvisor`，且 `AdvisorCompositionValidator` 仅比较数值 `getOrder()`，导致：① 实现 `PriorityOrdered` 的 `ToolCallingAdvisor` 子类先于 `ManagedToolsAdvisor` 运行，直接执行未授权 `defaultTools`（`OrderReview` 修复前 `priorityDeniedPlain`/`priorityPlain` 均 `native=1, tool=0`；带 RAG 时重复检索两次报 `duplicate citationIndex: 1`）；② 普通 `MessageChatMemoryAdvisor(Integer.MIN_VALUE)` 反序入栈后排在 `ManagedToolsAdvisor` 之前，在非法自动 `ToolAdvisor` 被拒前已向 `ChatMemory` 写入一条用户消息（`OrderReview` 修复前 `memoryMin` 出现 `memory=1`）。
      - 修复：`ManagedToolsAdvisor` 实现 `PriorityOrdered` 并固定 `Ordered.HIGHEST_PRECEDENCE`（`Integer.MIN_VALUE`），在 `adviseCall` / `adviseStream` 入口首先校验 `advisors.getFirst() == this` 后调用 `validateChain(...)`；`AdvisorCompositionValidator` 统一改为 `OrderComparator.INSTANCE.compare(...)`，并禁止任何外部 Advisor 抢占 `PriorityOrdered + Ordered.HIGHEST_PRECEDENCE`（`ToolCallingAdvisor` 构造器本身禁止 `<= HIGHEST_PRECEDENCE`）。
      - 复验：`AdvisorPriorityAndChainGovernanceTest`（8/8，覆盖普通/PriorityOrdered/同序/极端顺序、自动与显式 `ToolAdvisor`、Call-only `ToolAdvisor`、有无 `.context(...)`、有无编号 RAG、resolver 允许/空列表/同名替换、阻塞与流式）全绿；`OrderReview` 复跑 `priorityDeniedPlain` 为 `native=0, tool=0, No ToolCallback found`、`priorityPlain` 为 `native=0, tool=1`、`memoryMin` 为 `memory=0, retrieved=0, model=0, tool=0`、`priorityDenied`/`priorityTool`/`priorityNoTools` 在构建期即拒绝。
    - **R3（P1）受管上下文与构建期预算实例防替换**：
      - 根因：`AgentClientConfig` 仅存 `boolean managedContext`，`AdvisorCompositionValidator` 只校验存在性与顺序，导致请求期 `configure` 可替换严格 `ContextBudgetAdvisor` 或整条 `managedPipeline`（`BudgetReview` 修复前 `swapBudget`/`swapPipeline` 均 `model=1, result=ok`）。
      - 修复：`AgentClientConfig` 引入包内 `ManagedContextAdvisors(tool, loop, assembly, budget)` 记录 `.context(...)` 实际安装的 4 个实例，以及 `buildBudgetAdvisor` 记录非 `.context(...)` 场景下构建期独立安装的 `ContextBudgetAdvisor`；`AdvisorCompositionValidator` 在构建探针、请求终检与链首同步校验精确实例一致性（`==`），禁止移除或同类型替换，保留普通原生 Advisor 扩展能力且不引入跨模块持久历史绑定。
      - 复验：`AdvisorOrderingGovernanceTest`（71/71，新增 2 项参数化阻塞/流式防替换测试，覆盖单换 Budget/Assembly/Tool/Loop、整换 pipeline、移除/替换独立构建期 Budget 及合法原生 Advisor 共存）全绿；`BudgetReview` 复跑 `swapBudget`/`swapPipeline` 阻塞与流式均 `model=0` 并抛 `IllegalArgumentException: managed context advisors must not be replaced`。
    - **R4（P1）`AgentRag.guardedTransformers` 历史消息深隔离**：
      - 根因：原实现仅浅复制 `List<Message>` 容器，未隔离每个 `Message` 实例的可变 `metadata`、`media`（含 `byte[]`）、`toolCalls`/`responses` 列表及嵌套集合，导致 `QueryTransformer` 原地修改 `query.history().getFirst().getMetadata()` 污染后续变换器、后处理器、模型 Prompt、`ChatMemory` 与后续轮次（`HistoryReview` 修复前 `mutate=true` 第二/三轮均为 `{next=true, post=true, model=true} memory=true`）。
      - 修复：`AgentRag.guardedTransformers` 为每步变换创建按消息具体类型重建的隔离副本（`UserMessage` 含 `Media` 及 `byte[]` 克隆、`AssistantMessage` 含 `ToolCall` 与 `Media`、`SystemMessage`、`ToolResponseMessage` 含 `ToolResponse`，自定义 `Message` 走隔离包装），对 `metadata` 及非保留 `context` 条目做带循环引用保护的嵌套 `Map`/`List`/`Set`/`byte[]` 深拷贝，仅将变换后的 `text` 传递下去。
      - 复验：`AgentRagTest`（17/17，新增 3 项连续三轮阻塞/流式隔离测试与全消息类型/媒体/工具消息/嵌套可变内容隔离测试）全绿；`HistoryReview` 复跑 `mutate=true/false` × `stream=true/false` 全部 12 轮输出均为 `{next=false, post=false, model=false} memory=false`。
  - **Codex 三轮终审隔离契约修复（P1 #1 & #2）**：
    - 根因：① `AgentRag.copyValue` 原仅处理 `Map`/`List`/`Set`/`byte[]`，未隔离基本类型数组、对象数组、嵌套数组（`IsolationReview` 中 `String[]`/`int[]` 及调用方传入的 `labels` 参数在阻塞与流式下均发生原地污染）；② `copyMap` 使用 `String.valueOf(entry.getKey())`，导致嵌套 `Map` 中整数 `1` 与字符串 `"1"` 键被合并丢数据（`next=ok:1:1:null:str`）；③ 递归容器若含循环引用会进入 Spring AI `RetrievalAugmentationAdvisor` 的 `Collectors.toMap(Query::hashCode)` 触发 `StackOverflowError`。
    - 修复与明确数据类型契约（`metadata` 与非保留 `context` 统一复用同一隔离规则，不引入通用序列化框架）：
      - **保留执行身份**：顶层 `Query.context` 的 `AgentRequestContext.ADVISOR_CONTEXT_KEY` 保持精确引用不变（`== expected`），并校验变换器未丢弃或篡改。
      - **安全不可变标量直接共享**：`null`、`String`、基本类型装箱与 `BigDecimal`/`BigInteger`、`Enum`、`UUID`/`URI`/`URL`/`Locale`/`Currency`/`Pattern`/`Class`、`java.time`、`MimeType`、`ExecutionMetadata`/`ToolCall`/`ToolResponse`，以及所有组件均深不可变的 `public record`（如 `TaskKey`）。
      - **深拷贝数组与递归容器**：全部基本类型数组（`Array.newInstance` + `System.arraycopy`）、对象数组与嵌套多维数组（保留运行时数组类型）、`Map`（保留精确键类型/数量/插入顺序，顶层 `metadata` 保留 `String` 键，嵌套 `Map` 递归拷贝键和值）、`List`、`Set`、`Optional`、`Message`、`Media`（克隆 `byte[]`）；非循环共享 DAG 引用分别深拷贝隔离。
      - **显式 fail-fast 边界**：循环引用抛 `IllegalStateException("cyclic reference is not supported in query transformer isolation")`；不支持的任意可变对象或含可变成员的记录（如 `StringBuilder`、`AtomicInteger`、自定义可变 POJO、`record Holder(String[])`）在进入变换器前抛 `IllegalStateException("unsupported mutable value in query transformer isolation: ...")`，不静默共享引用（需透传任意可变对象的高级场景直接使用原生 `RetrievalAugmentationAdvisor`）。
    - 复验：`AgentRagTest`（20/20，新增 3 项阻塞/流式数组与键类型保留及循环引用/DAG/不可变记录/可变对象 fail-fast 用例）全绿；Codex 独立 `IsolationReview.java` 复跑全部 12 轮输出均为 `{next=ok:1:2:int:str, post=ok:1:2:int:str, model=ok:1:2:int:str} memory=ok:1:2:int:str labels=ok`。
  - **Codex 四轮终审设计前提收敛（R1/R2/R3 根因重构：停止通用深拷贝，改为封闭数据模型 + 单步 DAG 线性复用）**：
    - 根因：① 三轮实现仍沿用“开放深拷贝任意 Java 值”的错误前提，通过 `instanceof Enum<?>`、`isDeeplyImmutablePublicRecord` 反射及 `instanceof Map/List/Set` 宽泛放行/强转，导致可变枚举与包裹该枚举的 `public record` 污染调用方状态（R1）、`IdentityHashMap`/`TreeMap(CASE_INSENSITIVE_ORDER)` 丢失语义以及 `LinkedList[]` 触发 `ArrayStoreException`（R2）；② 递归拷贝仅以 `active` 拦截环而不记忆已完成复制的节点，导致 11 个数组构成的深度 10 二叉 DAG 指数级展开为 `2047` 份副本（R3）。
    - 根因收敛（`Subtract Before You Add`）：彻底移除 `isDeeplyImmutablePublicRecord` 反射、宽泛 `Enum<?>`/`MimeType`/`java.time` 包名匹配、`IsolatedMessage` 死代码（Spring AI `Prompt.copy()` 本身仅支持 4 种标准 `Message`）与 `instanceof Map/List/Set` 强转；将 `AgentRag.withQueryTransformers(...)` 隔离边界收敛为**精确类白名单的封闭数据模型 + 单步 `CopyState(active, copied)` 线性图复制**：
      - **保留执行身份**：顶层 `Query.context` 的 `AgentRequestContext.ADVISOR_CONTEXT_KEY` 保持精确引用不变（`== expected`）。
      - **精确不可变标量白名单（`IMMUTABLE_VALUE_TYPES`）**：`null`、`String`、8 种基本类型装箱、`BigDecimal`/`BigInteger`、`UUID`/`URI`/`Locale`/`Currency`/`Pattern`/`Class`、13 个精确 `final java.time` 值类型（`Instant`/`LocalDate`/`LocalTime`/`LocalDateTime`/`ZonedDateTime`/`OffsetDateTime`/`OffsetTime`/`Duration`/`Period`/`ZoneOffset`/`Year`/`YearMonth`/`MonthDay`）、精确 `MimeType`/`MessageType`/`EvidenceRecord.Status`/`ExecutionMetadata`/`AssistantMessage.ToolCall`/`ToolResponseMessage.ToolResponse`。
      - **精确标准容器与数组白名单**：仅接受标准等价语义实现——`STANDARD_MAP_TYPES`（`HashMap`、`LinkedHashMap`、`Collections.emptyMap/singletonMap`、`Map.of` 系列）、`STANDARD_LIST_TYPES`（`ArrayList`、`Arrays.asList`、`Collections.emptyList/singletonList`、`List.of` 系列）、`STANDARD_SET_TYPES`（`HashSet`、`LinkedHashSet`、`Collections.emptySet/singleton`、`Set.of` 系列）、`Optional`、基本类型数组与元素类型兼容的对象数组（赋值前校验 `componentType.isInstance`，杜绝 `ArrayStoreException`），以及精确 4 种 Spring AI 标准 `Message`（`UserMessage`/`AssistantMessage`/`SystemMessage`/`ToolResponseMessage`）与精确 `Media.class`（克隆 `byte[]` 并校验 `MimeType` 精确类型）。
      - **单步 DAG 线性复用与跨步隔离**：每个变换器步骤使用独立的 `CopyState(active, copied)`；遍历回溯时以 `active` 检出循环引用并 fail-fast，已完成复制的共享对象记入 `copied` 复用（`O(V + E)`，深度 10 二叉 DAG `11 -> 11`），彻底消除指数级资源放大，同时保证原对象与不同变换器之间完全隔离。
      - **显式 fail-fast 与原生逃生门**：循环引用抛 `IllegalStateException("cyclic reference is not supported in query transformer isolation")`；任何非白名单类型（自定义 `Enum`、任意 `record`、`IdentityHashMap`、`TreeMap`/`TreeSet`、`LinkedList`、`Collections.unmodifiable*` 包装、自定义 `Message`/`Media`/`MimeType` 子类或其他可变对象）在变换器、检索与模型执行前统一抛 `IllegalStateException("unsupported value type in query transformer isolation: ...")`。未配置 `withQueryTransformers(...)` 时无此限制；需透传自定义对象的高级改写场景直接使用原生 `RetrievalAugmentationAdvisor`。
    - 复验：`AgentRagTest`（22/22，新增参数化阻塞/流式 R1/R2/R3 回归、unmodifiable/TreeSet/自定义消息与媒体子类边界、线性 DAG 与标准 `List[]` 对照）全绿；Codex 独立 `BoundaryReview.java` 复跑阻塞与流式全部 14 项：`dag` 均 `arrays=11->11, next=ok, original=ok`，`enum`/`record`/`identity`/`caseMap`/`array`（`LinkedList[]`）均以 `IllegalStateException` 明确拒绝且零副作用、`original` 未变，`control`（`List[]`）均 `{next=ok, called=yes, model=yes} original=ok`；`IsolationReview.java` 复跑全部 12 轮继续全净。
  - 迁移 `MdsKnowledgeQa` 至 `AgentRag.cited(...)` + `ContextBudgetAdvisor.textTokens(...)`。
- **验证结果（四轮修复后复验）**：`AgentRagTest`（22/22，0 失败/0 跳过）、`AdvisorPriorityAndChainGovernanceTest`（8/8）、`AdvisorOrderingGovernanceTest`（71/71）、`PreparedAssemblyBoundaryTest`（7/7）、`CitationVerifierTest`（10/10）及 `mds-assistant` 回归全绿。

### G3（D4 内存记忆与持久化历史收敛）

- **代码变更**：
  - `AgentConversations` 新增 `memory()` 与 `requestBuilder(Key, String)`，删除原请求期 `configure(spec -> spec.advisors(advisor))` 动态挂载；新增包内 `deriveStorageId(String, ExecutionMetadata)`。
  - `AgentClientFactory.Builder`、`AgentRequest`、`AgentClientConfig`、`AgentClient`、`AdvisorCompositionValidator`、`PreparedRequestAssembly` 协同强制：
    - `AgentConversations.memory()` 在构建期绑定唯一受管 `MessageChatMemoryAdvisor`，并与 `AgentAnswerHistory` 互斥；
    - `AgentRequest` 携带包内 `requiredMemoryAdvisor`（跨 `copy` / `inScope` / `materializeContext` / `bind` / `routeTo` / `withImage` 透传；子调用 `childMetadata` 在父身份替换前显式拒绝，避免泄漏父记忆绑定）；
    - `AgentClient.validate(...)` 执行入口期成对校验与派生 `storageId` 一致性校验，并拒绝预置或请求期 `configure` 手写 `ChatMemory.CONVERSATION_ID`（即使值相同）；动态篡改触发失败时仍完整回收准备资源。
  - `ConversationSupport` 新增 `scoped(store, namespace, recentTurns)` 及不可变 `Scoped`（`history()`、`history(projection)`、`request(...)`、`requestBuilder(...)`），删除两个旧静态 `ConversationSupport.history(...)`；`PersistentSupportConversation` 同步删除 `verifiedCitationPolicy()` 并改为组合 `AgentRag.grounded(...)` + `ConversationSupport.scoped(...)`。
  - 迁移 `ConversationSupportTest`、`SupportConversationHttpExampleTest`、`CustomerSupportAgent`、`PersistentSupportConversation`、`CustomerSupportAgentTest`、`PersistentSupportConversationTest`、`PreparedAssemblyBoundaryTest`、`AgentConversationsTest`。
- **验证结果**：
  - 显式回归命令：
    `mvn -B -ntp -pl agent-platform-spring-ai,agent-platform-conversation,samples/customer-support-agent test '-Dtest=AgentRagTest,AgentConversationsTest,ConversationSupportTest#scopedRejectsWrongNamespaceAndSupportsUncachedDynamicRegistryRebuildAcrossBlockingAndStreaming+routesSameLogicalConversationAcrossDistinctModelsAndWindowsAndRejectsUntrustedTargets,ExternalBusinessOnboardingTest' '-Dsurefire.failIfNoSpecifiedTests=false'`
  - 实测结果：`AgentConversationsTest` 5/5、`AgentRagTest` 6/6、`ConversationSupportTest`（2 项非缓存动态路由与跨模型窗口专项测试）2/2、`ExternalBusinessOnboardingTest` 3/3，全部 0 失败、0 跳过。

### G4（业务接入成本与公开 API 边界验收）

- **外部业务包验证**：在 `samples/customer-support-agent/src/test/java/com/example/onboarding/` 下新建：
  - `MinimalQaService.java`（最小单轮问答）
  - `PersistentRagSupportService.java`（持久多轮 + 授权强引用 RAG + 文本预算）
  - `ExternalBusinessOnboardingTest.java`（4/4 通过：覆盖最小同步/流式问答、持久多轮引用成功与无/伪造引用拦截阻断提交、全目录源码与字节码禁入审计、以及正反向合成编译自证测试）
- **静态导入与字节码符号审计（四轮改用 Java Compiler Tree API，与 Spec 7.3 完全对齐）**：
  - `ExternalBusinessOnboardingTest.externalBusinessSamplesHaveZeroForbiddenImportsAndSymbols()` 动态遍历 `src/test/java/com/example/onboarding` 下全部非测试 `.java` 文件（发现 `MinimalQaService.java`、`PersistentRagSupportService.java` 及未来任意辅助类）以及 `target/test-classes/com/example/onboarding` 下全部非测试 `.class` 文件（按发现的 `*Test.java` 类名前缀精确排除测试类及其嵌套类，不再使用 `contains("Test")`，避免误排如 `AbTestHelper` 等含 `Test` 字样的业务辅助类）。
  - **源码审计（JDK `com.sun.source.util.JavacTask` + `TreeScanner`）**：移除全部正则解析，直接用 JDK 内置 Java Compiler Tree API 解析 AST：逐条检查 `CompilationUnitTree.getImports()`（天然支持跨行普通导入、跨行静态导入、行内注释与通配符 `.*` 导入），并用 `TreeScanner.visitMemberSelect` 遍历语法树检查正文/泛型中的跨行全限定引用，同时收集 `DiagnosticCollector` 防止语法错误漏检。
  - **字节码审计（JDK 25 `java.lang.classfile.ClassFile`）**：检查 `superclass`、`interfaces`、类级/字段级/方法级 `SignatureAttribute`（泛型签名）、字段与方法描述符、方法体 `LocalVariableTableAttribute` / `LocalVariableTypeTableAttribute` 及常量池 `ClassEntry` / `MemberRefEntry` / `MethodTypeEntry`，核验 Spec 7.3 真实禁入清单全部 0 命中：
    - `quick.start.boot.agentplatform.springai.AgentRequestContext`
    - `org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor`
    - `quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator`
    - `org.springframework.ai.tokenizer.JTokkitTokenCountEstimator`
    - `reactor.core.scheduler.Schedulers`
    - `quick.start.boot.agentplatform.springai.EvidencePolicy`（含手写/匿名子类）
    - 手工调用 `org.springframework.ai.chat.client.ChatClient$Builder.clone()`
  - 说明：`MinimalQaService` 合法接收注入的 `org.springframework.ai.chat.client.ChatClient.Builder`（符合 Spec 4.1）。测试内含 `ForbiddenAuditProbe` 与 `auditDetectsUnusedImportsStaticImportsGenericSignaturesAndDoesNotSkipHelperNamedWithTest` 正反向测试；复跑 Codex `ImportBoundary.java` 与 `AuditReview` 确认：`ImportBoundary.java` 检出两处跨行导入（`AgentRequestContext` 与 `Schedulers.immediate`），`AuditReview.java` 检出未使用普通导入、未使用静态导入与全限定引用，`AuditReview.class` 检出泛型 `fieldSignature:contexts`，`AuditControl.class` 检出 `field:context`，`AuditNormal.class` 为 `[]`。
- **终版 `javap -public` 审计**：
  - `AgentClientFactory` 新增 `builder(String, ChatModel)`；
  - `AgentClientFactory$Builder` 相对 G0 基线新增且仅新增 3 个公开方法：`system(String)`、`options(ChatOptions.Builder<?>)`、`nativeBuilder(Consumer<ChatClient.Builder>)`，完全符合架构红线第 3 条。

### G5（最终完整回归、9 场景验收与无 RAG 独立 JVM）

- **全仓格式化校验与 19 模块验证**（四轮修复完成后重跑）：
  - 命令：`. .\scripts\use-jdk25.ps1; mvn -B -ntp spring-javaformat:apply verify`
  - 退出码：`0`（耗时 `05:17 min`，19 模块全部 `SUCCESS`）
  - 测试汇总：`2716` tests run（较 G0 基线净增 `+46` 项新测试），`0` failures，`0` errors，`21` conditional skips（与 G0 基线 21 项环境依赖跳过明细完全一致）
- **9 场景端到端脚本验证**：
  - 命令：`. .\scripts\use-jdk25.ps1; python -X utf8 scripts/verify-scenarios.py`
  - 退出码：`0`（01–09 全部 `passed`，`unique_tests=792`）
  - 机器可读报告：`target/scenario-validation/20261212-175346-d5fc2b82/result.json`
- **独立无 `spring-ai-rag` 类路径 JVM 验证**：
  - 过滤掉全部 `spring-ai-rag` JAR 后启动独立 JVM 运行 `NoRagJvmVerifier`（验证 `RetrievalAugmentationAdvisor` 确实不可加载，并用 `AgentClientFactory.builder(id, model).system(...).options(...).apply(conversations.memory()).context(ContextBudgetAdvisor.textTokens(...)).build()` 完成同步 `answer` 与流式 `answerStream`）：
  - 实测输出：`FILTERED_RAG_HITS=0`、`NO_RAG_CHECK=ABSENT_CONFIRMED`、`NO_RAG_JVM_VERIFICATION=PASS`（退出码 `0`）
- **真实数据库环境补验（隔离临时 Docker PostgreSQL 17 / pgvector 0.8.1 + MySQL 8.4.3，完成后已删除容器）**：
  - **隔离方式**：新建一次性临时容器 `agent-platform-pg-verify`（镜像 `pgvector/pgvector:0.8.1-pg17`，端口 `127.0.0.1:55439`，独立库 `agent_platform_test` 及专用 schema 前缀 `agent_test_a1b2c3d4` / `agent_test_b2c3d4e5`）与 `agent-platform-mysql-verify`（镜像 `mysql:8.4.3`，端口 `127.0.0.1:53309`，独立库 `mds_test`），不连接任何既有或公共数据库；验证完成后执行 `docker rm -f` 清理。
  - **全仓 19 模块真实数据库回归（含第五轮终版代码）**：
    - 命令：开启 `KNOWLEDGE_PG_TEST`、`MDS_STORAGE_PG_TEST`、`CONTEXT_RAG_PG_TEST`、`MDS_KNOWLEDGE_PG_TEST` 与 `MDS_TEST_MYSQL_URL` 后执行 `. .\scripts\use-jdk25.ps1; mvn -B -ntp verify`
    - 退出码：`0`（耗时 `04:30 min`，19 模块全部 `SUCCESS`）
    - 测试汇总：**`2718` tests run、`0` failures、`0` errors、`5` skipped**（较离线 21 项跳过减少 16 项，全部 16 项真实 PostgreSQL/pgvector 与 MySQL 条件测试均已真实执行通过）：
      - `PgVectorKnowledgeRepositoryPgTest`（2/2，真实 PG 17 + pgvector 0.8.1 HNSW/NONE 事务隔离与并发）
      - `BookingAssistantConfigurationTest`（3/3，其中 2 项真实 PG 17 任务状态与并发锁购票）
      - `ContextRagApplicationPgTest`（1/1，真实 PG 17 记忆重开）
      - `PgKnowledgeLibraryTest`（1/1，真实 PG 17 + pgvector 暂存/发布/租户隔离/旧指纹拒绝）
      - `MdsPostgresStorageTest`（4/4，真实 PG 17 会话/审计/大小写折叠/显式 schema 知识库）
      - `PgMdsKnowledgeStoreTest`（5/5，真实 PG 17 + pgvector DOCX 知识库发布与并发）
      - `JdbcMdsConversationStoreMySqlTest`（1/1，真实 MySQL 8.4.3 会话持久化与乐观锁冲突）
    - 剩余 5 项非数据库外部依赖跳过：`DocxBlockParserTest`（1，需本机私有 `MDS_LOCAL_DOCX_PATH`）、`MdsPlannerFixtureExportTest`（1，手工导出夹具开关）、`RuoyiLiveIntegrationTest`（3，需外部存活 RuoYi HTTP 服务 `RUOYI_BASE_URL`）。
  - **Phase 2 持久多轮会话与任务状态真实 PostgreSQL 17 端到端补验**：
    - 在独立 schema `agent_test_a1b2c3d4_conv` 加载 `agent-conversation-schema.sql` 与 `task-state-schema.sql`，运行 `RealPgPhase2Verifier` 实测 `JdbcConversationHistoryStore` + `ConversationSupport.scoped(...)` + `AgentRag.grounded(...)` + `PersistentSupportConversation`（阻塞第 1 轮持久化、SSE 第 2 轮读取 PG 历史并提交、重复 `turnId` 抛 `Conflict`、过期版本 CAS 抛 `Conflict`、非法引用 `[99]` 拦截不提交、重建 store 重读 2 轮）以及 `JdbcTaskStateStore` / `JdbcTaskRunStore`（版本推进、过期 CAS 抛 `OptimisticLockingFailureException`、租约认领/续期/流转与事件持久化）：
    - 实测输出：`PG_CONVERSATION_VERIFICATION=PASS turns=2 revision=2`、`PG_TASK_STATE_VERIFICATION=PASS version=2 events=3`（退出码 `0`）。

### G6（结构复杂度、重复率与变异测试）

- 基于 `agent-platform-spring-ai` 与 `agent-platform-conversation` 最新 JaCoCo 覆盖率执行：
  - **CRAP 复杂度（`crapper --use-existing-coverage --threshold 10`）**：
    - 四轮重构初扫发现 `copyMedia`（CRAP 10.4）；拆分 `validateMedia` 校验辅助函数并补充 `Media`/`MimeType` 子类边界用例后复测：`AgentRag.java` 全部 27 个方法 `CRAP <= 8.0 < 10.0`（`CRAP_EXIT=0`）。
  - **重复代码检查（`dryer --threshold 0.80`）**：退出码 `0`（`DRY_EXIT=0`），无非平凡业务逻辑重复。
  - **变异测试（`mutator --use-existing-coverage --max-workers 4`）**：
    - 一轮全量核心变更：`189 / 189 KILLED`（`100.0%`，`0 survived`）；
    - 二轮 R1–R4 改写与新增函数复测：`133 / 133 KILLED`（`100.0%`，`0 survived`）；
    - 三轮 `AgentRag.java` 复测：`41 / 41 KILLED`（`100.0%`，`0 survived`）；
    - 四轮 `AgentRag.java` 封闭数据模型与线性 DAG 复用复测：**`45 / 45 KILLED`（`100.0%`，`0 survived`，0 uncovered）**。

### G7（知识库、架构图、站点构建、编码与差异检查）

- 同步更新面向业务开发者的知识库页面、架构模块页及架构图数据源（`quickstart.md`、`01-basic-structured-multimodal.md`、`04-conversations-and-history.md`、`05-rag-knowledge-qa.md`、`07-task-state-approval-recovery.md`、`conversations.md`、`context-management.md`、`execution-hooks.md`、`context-configuration.md`、`execution-hook-api.md`、`context-rag.md`、`customer-support-agent.md`、`weather-agent.md`、`architecture/request-lifecycle.md`、`architecture/modules/{spring-ai,conversation,web}.md`、`site/data/architecture/{logic,modules}.json` 及自动重绘的 `conversation.svg` / `conversation-dark.svg`）。
- 实测命令与结果：
  - `python -X utf8 scripts/render_architecture.py --check` -> 退出码 `0`（`24 SVG + 11 diagram pages: consistent`）
  - `python -X utf8 scripts/check_docs.py` -> 退出码 `0`（`markdown_files=131`、`site_pages=60`、`missing_links=[]`、`missing_anchors=[]`、`problems=[]`）
  - `hugo --source site --gc --minify` -> 退出码 `0`（`146` Pages、`59` Static files）
  - `python -X utf8 scripts/check_site.py` -> 退出码 `0`（`html_files=71`、`content_pages=60`、`image_references=285`、`missing_links=[]`、`missing_anchors=[]`、`llms_index=true`、`full_text=true`、`navigation_json=true`）
  - 旧 API 残留扫描（`ConversationSupport.history`、`verifiedCitationPolicy`、`withOverflowReducer(new ContextBudget`、`builder.clone().default`）：`agent-platform-*`、`samples/`、`site/` 全量 0 命中。
  - 提交前 `encoding_guard.py --check-question-runs` 检查 64 个文件，跳过的 2 个 SVG 由 `render_architecture.py --check` 校验；`git diff --check` 通过。

## 4. 实施中观察到的上游行为边界

- **Spring AI 2.0.2 `DefaultChatClientRequestSpec.mutate()` 行为**：当外部传入的 `ChatClient.Builder` **没有任何已注册 Advisor** 且仅调用了 `.defaultAdvisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, ...))` 时，Spring AI 2.0.2 的 `clone()`（委托 `mutate()`）仅在 `this.advisors` 非空时才复制 `advisorParams`，因此该参数在 `clone()` 阶段已被 Spring AI 自身丢弃、不会进入后续 `ChatClient`；当 `ChatClient.Builder` 带有任意 Advisor 或通过 `.nativeBuilder(b -> b.defaultAdvisors(spec -> spec.param(...)))` 预置 `ChatMemory.CONVERSATION_ID` 时，`AgentClientFactory.Builder.build()` 会在构建期明确拒绝并抛出异常。该边界已在 `AgentConversationsTest` 中双向覆盖并记录。
- **Spring AI 2.0.2 `autoRegisterToolCallingAdvisor()` 延迟插入与 `DefaultAroundAdvisorChain` 入栈反序/优先级行为**：
  - 原生 `ChatClient.Builder` 传入自定义 `ToolCallingAdvisor.Builder` 且链中尚无显式 `ToolAdvisor` 时，Spring AI 2.0.2 仅在 `call()` / `stream()` 构造 `DefaultAroundAdvisorChain` 时才自动插入该 `ToolAdvisor`；且 `DefaultAroundAdvisorChain.Builder.pushAll` 先将输入列表经 `Deque::push` 反序入栈，再用 `OrderComparator` 排序（`PriorityOrdered` 始终先于普通 `Ordered`）。
  - 平台在不反射私有字段、不新增公开钩子的前提下，通过 `ManagedToolsAdvisor implements PriorityOrdered`（`Ordered.HIGHEST_PRECEDENCE`）并在构建/请求期禁止外部 Advisor 抢占该保留槽、统一使用 `OrderComparator.INSTANCE` 校验顺序，确保 `ManagedToolsAdvisor` 始终位于阻塞与流式实际链首，在任何记忆写入、检索、工具与模型调用前拦截非法组合并强制执行本轮 `toolResolver` 工具集合。
