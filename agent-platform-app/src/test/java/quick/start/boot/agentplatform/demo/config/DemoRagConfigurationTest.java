package quick.start.boot.agentplatform.demo.config;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DemoRagConfigurationTest {

    @Test
    void retrievesByEmbeddingWithoutUsingQuestionKeywords() {
        var model = mock(EmbeddingModel.class);
        when(model.embed(any(Document.class))).thenReturn(new float[] { 1, 0 });
        when(model.embed("钱会回到哪里")).thenReturn(new float[] { 1, 0 });
        when(model.embed("退款这个词有几个汉字")).thenReturn(new float[] { 0, 1 });
        context(model).run(app -> {
            assertThat(app).hasNotFailed();
            app.getBean(RetrievalAugmentationAdvisor.class);
            verifyNoInteractions(model);
            var retriever = app.getBean(DocumentRetriever.class);
            assertThat(retriever.retrieve(new Query("钱会回到哪里"))).extracting(Document::getId)
                .containsExactly("support-manual#refund");
            assertThat(retriever.retrieve(new Query("退款这个词有几个汉字"))).isEmpty();
        });
    }

    @Test
    void embeddingFailureIsPropagatedInsteadOfFallingBackToKeywords() {
        var model = mock(EmbeddingModel.class);
        when(model.embed(any(Document.class))).thenReturn(new float[] { 1, 0 });
        when(model.embed("退款")).thenThrow(new IllegalStateException("embedding unavailable"));
        context(model).run(app -> {
            var retriever = app.getBean(DocumentRetriever.class);
            assertThatThrownBy(() -> retriever.retrieve(new Query("退款"))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("embedding unavailable");
        });
    }

    private ApplicationContextRunner context(EmbeddingModel model) {
        return new ApplicationContextRunner().withUserConfiguration(DemoRagConfiguration.class)
            .withBean(EmbeddingModel.class, () -> model);
    }

}
