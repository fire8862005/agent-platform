package quick.start.boot.agentplatform.springai.rag;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.rag.Query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SynonymQueryTransformerTest {

    @Test
    void expandsMixedChineseAndEnglishTermsPreservingHistoryAndContext() {
        var transformer = SynonymQueryTransformer.builder()
            .group("SSO", "单点登录", "统一认证")
            .synonym("报销", "费用报销", "差旅报销")
            .build();

        var query = new Query("sso无法登录且差旅报销失败", List.of(new UserMessage("上一轮")), Map.of("tenant", "acme"));
        Query expanded = transformer.transform(query);

        assertThat(expanded.text()).isEqualTo("sso无法登录且差旅报销失败 单点登录 统一认证 费用报销");
        assertThat(expanded.history()).hasSize(1);
        assertThat(expanded.context()).containsEntry("tenant", "acme");
    }

    @Test
    void avoidsFalseAsciiSubstringMatchesAndSkipsAlreadyPresentTerms() {
        var transformer = SynonymQueryTransformer.builder().synonym("AI", "人工智能").synonym("k8s", "Kubernetes").build();

        var emailQuery = new Query("How to configure email detail");
        assertThat(transformer.transform(emailQuery)).isSameAs(emailQuery);

        var alreadyPresent = new Query("Kubernetes 与 k8s 对比");
        assertThat(transformer.transform(alreadyPresent)).isSameAs(alreadyPresent);

        var mixedCjkAscii = new Query("如何在k8s中部署AI服务");
        assertThat(transformer.transform(mixedCjkAscii).text()).isEqualTo("如何在k8s中部署AI服务 人工智能 Kubernetes");
    }

    @Test
    void enforcesMaxAddedTermsCapAndValidatesInputs() {
        var transformer = SynonymQueryTransformer.builder()
            .synonyms(Map.of("年假", List.of("带薪年休假", "休假制度", "司龄假", "法定年假")))
            .maxAddedTerms(2)
            .build();

        Query expanded = transformer.transform(new Query("年假怎么算"));

        assertThat(expanded.text()).isEqualTo("年假怎么算 带薪年休假 休假制度");

        assertThatThrownBy(() -> SynonymQueryTransformer.builder().synonym(" ", "a"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SynonymQueryTransformer.builder().maxAddedTerms(0))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
