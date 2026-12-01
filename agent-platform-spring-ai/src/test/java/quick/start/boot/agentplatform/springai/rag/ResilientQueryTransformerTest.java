package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.rag.Query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResilientQueryTransformerTest {

    @Test
    void returnsTransformedQueryWhenDelegateSucceeds() {
        var original = new Query("它怎么报销", List.of(new UserMessage("差旅住宿费")), Map.of("tenantId", "t1"));
        var transformer = ResilientQueryTransformer.builder(q -> q.mutate().text("差旅住宿费如何报销").build())
            .name("compression")
            .timeout(Duration.ofMillis(500))
            .build();

        Query result = transformer.transform(original);

        assertThat(result.text()).isEqualTo("差旅住宿费如何报销");
        assertThat(result.history()).hasSize(1);
        assertThat(result.context()).containsEntry("tenantId", "t1");
    }

    @Test
    void fallsBackToOriginalQueryOnTimeout() {
        var original = new Query("原始问题");
        var transformer = ResilientQueryTransformer.builder(q -> {
            try {
                Thread.sleep(5_000);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return q.mutate().text("不会返回").build();
        }).timeout(Duration.ofMillis(60)).build();

        Query result = transformer.transform(original);

        assertThat(result).isSameAs(original);
    }

    @Test
    void usesCustomFallbackOnErrorOrBlankResultAndSurvivesFallbackFailure() {
        var original = new Query("SSO 报错");
        var synonymFallback = SynonymQueryTransformer.builder().synonym("SSO", "单点登录").build();

        var onError = ResilientQueryTransformer.builder(q -> {
            throw new RuntimeException("llm timeout");
        }).fallback(synonymFallback).build();
        assertThat(onError.transform(original).text()).isEqualTo("SSO 报错 单点登录");

        var onBlank = ResilientQueryTransformer.builder(q -> null).fallback(synonymFallback).build();
        assertThat(onBlank.transform(original).text()).isEqualTo("SSO 报错 单点登录");

        var brokenFallback = ResilientQueryTransformer.builder(q -> {
            throw new RuntimeException("primary failed");
        }).fallback(q -> {
            throw new RuntimeException("fallback failed");
        }).build();
        assertThat(brokenFallback.transform(original)).isSameAs(original);
    }

    @Test
    void fallsBackWhenExecutorRejectsSubmission() {
        var original = new Query("SSO 报错");
        var synonymFallback = SynonymQueryTransformer.builder().synonym("SSO", "单点登录").build();
        var transformer = ResilientQueryTransformer.builder(q -> q.mutate().text("never").build()).executor(task -> {
            throw new RejectedExecutionException("pool saturated");
        }).fallback(synonymFallback).build();

        assertThat(transformer.transform(original).text()).isEqualTo("SSO 报错 单点登录");
    }

    @Test
    void rejectsInvalidBuilderArguments() {
        assertThatThrownBy(() -> ResilientQueryTransformer.builder(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ResilientQueryTransformer.builder(q -> q).name(""))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ResilientQueryTransformer.builder(q -> q).timeout(Duration.ofMillis(-1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
