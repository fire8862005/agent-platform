# 工作区改动审查与独立核实清单（2026-11-29）

## 1. 审查基线与结论范围

- 项目：`D:\code\ai\agent-platform`。
- 审查日期：2026-11-29，时区 Asia/Shanghai。
- Git HEAD：`39f02d39c9181d333b7bd0c98d521b6e833e791e`；审查对象还包括该提交之上的未提交修改和未跟踪新增文件。
- 主要改动：新增 `agent-platform-conversation` 模块、`agent-platform-spring-ai` 下的 `rag` 组件和配套文档。
- 审查原则：按 `ub-mode` 优先检查真实行为、边界、共享可变状态和最小修复；本次未修复生产源码、未提交或推送。
- 总体判断：会话历史独立成模块、使用 generation 与 revision CAS、防止旧请求写入，以及持久化后再交付流式 Complete，这些方向合理。本轮在会话模块未发现明确缺陷；这不构成对全部并发场景或数据库兼容性的保证。

以下 5 项为供 Gemini 独立核实的审查发现，暂定优先级均为 **P2**。每项区分了已复现现象、触发条件、影响推断和待确认的设计约定。行号对应本次审查时的工作区；后续代码变化时以类名、方法名和源码内容重新定位。

## 2. 已执行的验证

环境：Windows、Eclipse Temurin JDK 25.0.4.1、Maven 3.8.9。

```powershell
Set-Location 'D:\code\ai\agent-platform'
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl 'agent-platform-conversation,agent-platform-spring-ai' -am test
mvn -B -ntp -pl 'agent-platform-conversation,agent-platform-spring-ai' -am '-DskipTests' verify
```

结果：相关模块及其上游依赖共 **148 个测试，0 失败、0 错误、0 跳过**；随后跳过重复测试的 verify 通过，包括 Spring Java Format 校验。此结果不代表整个仓库或真实外部服务集成测试全部通过。

另外执行过 `crapper --changed --use-existing-coverage`、`dryer --changed --threshold 0.8` 和 `mutator --changed --scan`。未执行完整变异测试；CRAP 输出没有可靠的 JaCoCo 覆盖数据，不能将其中显示的 0% 当作真实覆盖率。重复检测中包含很多相似 Builder setter，不应只为消除评分而增加抽象。现有材料也不能证明原作者是否按 TDD 顺序开发。

## 3. 待核实发现

### RAG-01：任务提交被拒绝时，异常降级路径没有执行（P2）

**位置：** [RagDiagnostics.java:25–43](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/RagDiagnostics.java#L25)，方法 `executeWithTimeout`，重点为第 28 行的 `executor.execute(future)`。

**已复现：** 为 `ResilientQueryTransformer` 配置抛出 `RejectedExecutionException` 的 executor，调用 `transform` 后该异常直接逃逸，未返回原始 Query，也未进入 fallback。

**原因：** 任务提交发生在 `try` 之前。当前处理的是等待 future 时的异常，未处理提交本身的失败。

**触发条件与影响：** 使用有界线程池且线程池饱和、关闭等导致拒绝提交时，会发生这条路径。默认虚拟线程执行器在正常运行下未必触发；不能把此问题描述为每次调用都失败。若该包装器承诺在组件异常时降级，过载时反而会中断整条调用。

**静态同类风险：** [HybridDocumentRetriever.java:80–89](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/HybridDocumentRetriever.java#L80) 也直接提交任务，后一路提交失败可能使前面已提交的任务缺少清理；这一混合检索路径尚未单独动态复现。重排包装器也复用上述 `RagDiagnostics`，需一起核对影响范围。

**请 Gemini 核实：** executor 过载是否被明确设计为 fail-fast。若没有此约定，最小修复应把提交失败纳入既有降级机制，并为混合检索已启动任务补上必要清理，而非重写整个执行框架。补测应覆盖拒绝提交及部分分支已启动的情况。

### RAG-02：超时 delegate 与已返回的降级结果共享可变 Document（P2）

**位置：** [ResilientDocumentPostProcessor.java:60–94](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/ResilientDocumentPostProcessor.java#L60)，重点为第 68 行的 `List.copyOf(documents)` 和 `runDelegate`。

**已复现：** delegate 等待超过 150 ms，忽略中断，等待调用方收到 fallback 后，再对输入文档的 metadata 写入 `lateWrite=true`。调用方已经拿到的同一结果随后出现该字段：`before=false, after=true`。

**原因：** `List.copyOf` 只隔离列表结构，delegate 与 fallback 仍持有相同的 Document/metadata。取消 future 的中断是协作信号，无法保证第三方工作立即停止。

**触发条件与影响：** 需要 delegate 原地修改文档，且超时后仍继续工作。若实际 delegate 始终构造新文档，则该路径不触发。满足条件时，已返回结果会在调用结束后变化，后续过滤、引用组装或其它读取将依赖时序。本次只验证了一层 metadata 写入，没有验证所有嵌套值或实际远程重排服务。

**请 Gemini 核实：** 项目或 Spring AI 相关接口是否存在明确、可引用的约定，禁止 delegate 修改传入 Document。若有，应指出约定并重新评价优先级；若没有，应为后台 delegate 提供与 fallback 隔离的可变数据快照，明确嵌套 metadata 的边界。补测需让任务忽略中断并在返回后写入，不能只测试可中断的 sleep。

### RAG-03：默认分块器会将部分补充平面字符拆成孤立代理项（P2）

**位置：** [StructuredChunker.java:296–327](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/StructuredChunker.java#L296)，重点为 `findMaxFittingEnd`。

**已复现：** 使用默认 JTokkit tokenizer、`maxTokens(16)`、`overlapTokens(0)`，无标题，输入为 `"a" + new String(Character.toChars(0x20BB7)).repeat(25)`，即重复的“𠮷”字。本机返回 7 个切片，其中 2 个无法被 UTF-8 encoder 编码。

**原因：** 按 Java String 的 UTF-16 索引二分计算终点并直接 substring，终点可能位于高、低代理项之间。

**影响：** 正常、合法的输入文本变成包含孤立代理项的切片，后续序列化或 UTF-8 编码可能报错或用替代字符写入，丢失原字符。不是所有补充平面字符都必现；最初的部分 emoji 用例没有复现，因此应使用上述已验证输入。

**请 Gemini 核实：** 在保持 token 预算和推进性的前提下，终点是否始终落在完整 code point 边界。最小修复应保护边界，不能通过删掉或替换坏字符掩盖问题。补测应覆盖 BMP、补充平面字符、标题前缀和紧预算，并分别检查编码合法性、内容保留与预算。

### RAG-04：五位及以上引用编号被忽略，可能被误判为有依据（P2）

**位置：** [CitationVerifier.java:17–44](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/rag/CitationVerifier.java#L17)，以及 `Result.isGrounded`。

**已复现：** `CitationVerifier.verify("Claim [1]. Fabrication [10000].", 1)` 返回 `isGrounded=true`，`invalidIndices=[]`。

**原因：** 正则 `\[(\d{1,4})]` 只识别 1～4 位数字，完整的 `[10000]` 没有被匹配，因此不会进入非法编号集合。

**触发条件与影响：** 回答同时包含合法引用和五位以上的伪造编号时，调用方即使检查 `isGrounded` 或 `hasInvalidCitations` 仍可能放行。这是编号范围核验问题，并不意味着编号合法就能证明回答语义正确。

**请 Gemini 核实：** 是否有明确的输入语法约定将长数字括号排除在引用之外；现有说明使用的是通用 `[n]`。若没有此约定，应完整识别数字引用，再判断合法范围。不能只改为无限位数后直接 `Integer.parseInt`，否则超长数字会引入溢出异常；应补充极大编号和混合合法/非法编号的测试。

### RAG-05：新增指南的“完整装配示例”使用了不存在的 Answer API（P2）

**位置：** [RAG 指南第 167–170 行](scenarios/05-rag-knowledge-qa.md#L167)，另见同文档第 209 行。

**已复现：** 将示例中的 `answer.trace().retrievalSources()` 和 `answer.content()` 放入以 `AgentClient.Answer` 为参数的方法，javac 分别报告找不到 `trace()` 和 `content()`。

**接口证据：** [AgentClient.java:270–272](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java#L270) 的 Answer record 为：

```java
public record Answer(String answer, AnswerEvidenceStatus evidenceStatus, String notice,
        List<EvidenceRecord> evidence, String executionId) {
}
```

**影响与最小修正方向：** 用户按指南接入时无法编译。文本应从 `answer()` 获取，来源应按当前 `evidence()` 模型提取 RetrievalSource，并明确来源顺序与 `citationIndex` 的对应关系；文档中同类表述也要一起核对。不要为了迁就示例再给生产 API 增加重复接口。

**请 Gemini 核实：** 示例里的 `agent` 是否确实为本项目的 AgentClient/AgentRuntime；若认为属于其它包装类型，应指出该类型及其定义，而非假设存在未展示的适配器。

## 4. 独立复现方法

先执行第 2 节的 test 命令，保证当前代码已重新编译。将附录 A、B 的 Java 源码分别保存为项目根目录下的 `target/ReviewRagProbe.java` 和 `target/ReviewDocProbe.java`，使用 UTF-8。脚本只调用本地组件，不需要真实模型、向量库或生产数据库。

以下 PowerShell 命令从本次测试的 Surefire 报告读取 classpath，避免写死本机 Maven 仓库路径：

```powershell
Set-Location 'D:\code\ai\agent-platform'
. .\scripts\use-jdk25.ps1
$suitePath = 'agent-platform-spring-ai/target/surefire-reports/TEST-quick.start.boot.agentplatform.springai.rag.CitationVerifierTest.xml'
$suite = [xml](Get-Content -LiteralPath $suitePath -Raw -Encoding utf8)
$probeClasspath = ($suite.testsuite.properties.property |
    Where-Object { $_.name -eq 'java.class.path' }).value

& java --class-path $probeClasspath target/ReviewRagProbe.java

& javac '-J-Duser.language=en' '-J-Duser.country=US' -encoding UTF-8 --class-path $probeClasspath target/ReviewDocProbe.java
```

### 已记录的行为复现结果

仅摘录独立脚本的 `RAG-*` 输出行；超时包装器另有正常的降级日志：

```text
RAG-01 escaped=RejectedExecutionException
RAG-02 before=false, after=true
RAG-03 chunks=7, invalidUtf16Chunks=2
RAG-04 grounded=true, invalid=[]
```

附录 A 的程序退出码为 0 只表示脚本运行完成，**不表示这些行为正确**。核实重点是上述输出是否确实违反对应组件约定。若结果不同，请先核对工作区代码、依赖版本和测试 classpath，记录差异。

RAG-02 为真实超时复现，机器严重负载时可能因工作尚未启动而不成立；脚本显式检查了 started。不要把调度失败当作否定共享状态问题的证据。

### 已记录的文档示例编译结果

附录 B 的 javac 应以非零退出并给出以下两个缺失方法诊断。若错误为无效参数、classpath 或依赖缺失，则不算复现成功。

```text
target\ReviewDocProbe.java:5: error: cannot find symbol
        var sources = answer.trace().retrievalSources();
                            ^
  symbol:   method trace()
  location: variable answer of type Answer
target\ReviewDocProbe.java:6: error: cannot find symbol
        var citation = CitationVerifier.verify(answer.content(), sources.size());
                                                     ^
  symbol:   method content()
  location: variable answer of type Answer
2 errors
```

## 5. 建议 Gemini 的核实输出

请按 RAG-01 至 RAG-05 逐项给出：

1. 判定：确认、部分确认或不成立。
2. 当前代码位置和适用的接口/设计约定。
3. 实际复现步骤、输出，以及与本文记录的差异。
4. 确认后的最小修复范围和应补的行为测试；若不成立，给出反证及本文需要改正的表述。

优先核实证据和合同边界，避免仅凭相似代码、复杂度评分或测试通过就下结论。后续是否实施修复、提交和推送，由用户另行决定。

## 6. 审查过程与产物

- 检查 Git 差异与新增文件，确定改动范围；通过 CodeGraph 读取相关实现、测试及调用关系，减少无关探索。
- 使用项目脚本切到 JDK 25，执行相关模块 test 与 verify；记录通过的范围。
- 运行复杂度、重复度和变异点扫描，保留工具能力与覆盖数据限制。
- 使用独立 Java 脚本复现异常降级、超时共享状态、Unicode 边界与引用范围；对文档接口另做 javac 核实。
- 本次新增这份核实文档，并将复现源代码一并嵌入，便于其它环境重新执行。

本机辅助证据位于 `target/review-tests.log`、`target/review-verify.log`、`target/review-rag-probe.log`、`target/review-doc-probe-en.log` 及相应 Java 源文件。target 与 .metrics 是忽略目录，这些本地产物不会自动随 Git 传递，因此完整复现代码保留在下方附录中。

## 附录 A：ReviewRagProbe.java

```java
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import quick.start.boot.agentplatform.springai.rag.CitationVerifier;
import quick.start.boot.agentplatform.springai.rag.ResilientDocumentPostProcessor;
import quick.start.boot.agentplatform.springai.rag.ResilientQueryTransformer;
import quick.start.boot.agentplatform.springai.rag.StructuredChunker;

class ReviewRagProbe {
    public static void main(String[] args) throws Exception {
        rejection();
        sharedDocumentAfterTimeout();
        unicodeBoundary();
        citationRange();
    }

    private static void rejection() {
        var transformer = ResilientQueryTransformer.builder(query -> query)
            .executor(task -> {
                throw new RejectedExecutionException("pool saturated");
            }).build();
        try {
            System.out.println("RAG-01 result=" + transformer.transform(new Query("original")).text());
        }
        catch (RejectedExecutionException error) {
            System.out.println("RAG-01 escaped=" + error.getClass().getSimpleName());
        }
    }

    private static void sharedDocumentAfterTimeout() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var original = Document.builder().id("doc").text("original").build();
        var processor = ResilientDocumentPostProcessor.builder()
            .timeout(Duration.ofMillis(150))
            .delegate((query, documents) -> {
                started.countDown();
                boolean released = false;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!released && System.nanoTime() < deadline) {
                    try {
                        released = release.await(100, TimeUnit.MILLISECONDS);
                    }
                    catch (InterruptedException ignored) {
                        // Simulate work that cannot be stopped by interruption.
                    }
                }
                if (released) {
                    documents.getFirst().getMetadata().put("lateWrite", true);
                }
                finished.countDown();
                return documents;
            }).build();
        var result = processor.process(new Query("q"), List.of(original));
        boolean before = result.getFirst().getMetadata().containsKey("lateWrite");
        release.countDown();
        if (!finished.await(6, TimeUnit.SECONDS)) {
            throw new AssertionError("delegate did not finish");
        }
        if (started.getCount() != 0) {
            throw new AssertionError("delegate did not start; rerun under less load");
        }
        System.out.println("RAG-02 before=" + before + ", after="
            + result.getFirst().getMetadata().get("lateWrite"));
    }

    private static void unicodeBoundary() {
        String glyph = new String(Character.toChars(0x20BB7));
        var chunker = StructuredChunker.builder().maxTokens(16).overlapTokens(0).build();
        var chunks = chunker.split("doc", List.of(
            StructuredChunker.Block.paragraph(List.of(), "a" + glyph.repeat(25))));
        long invalid = chunks.stream().filter(chunk ->
            !StandardCharsets.UTF_8.newEncoder().canEncode(chunk.content())).count();
        System.out.println("RAG-03 chunks=" + chunks.size() + ", invalidUtf16Chunks=" + invalid);
    }

    private static void citationRange() {
        var result = CitationVerifier.verify("Claim [1]. Fabrication [10000].", 1);
        System.out.println("RAG-04 grounded=" + result.isGrounded()
            + ", invalid=" + result.invalidIndices());
    }
}
```

## 附录 B：ReviewDocProbe.java

```java
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.rag.CitationVerifier;
class ReviewDocProbe {
    static void verify(AgentClient.Answer answer) {
        var sources = answer.trace().retrievalSources();
        var citation = CitationVerifier.verify(answer.content(), sources.size());
    }
}
```
