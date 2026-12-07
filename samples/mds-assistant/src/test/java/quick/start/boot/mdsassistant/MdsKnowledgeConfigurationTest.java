package quick.start.boot.mdsassistant;

import org.junit.jupiter.api.Test;
import org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class MdsKnowledgeConfigurationTest {

    @Test
    void bindsApplicationYamlEmbeddingModelToOllamaPropertiesAsSingleSourceOfTruth() throws Exception {
        var env = new StandardEnvironment();
        var loader = new YamlPropertySourceLoader();
        for (var source : loader.load("application", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }
        var props = Binder.get(env)
            .bind(OllamaEmbeddingProperties.CONFIG_PREFIX, Bindable.of(OllamaEmbeddingProperties.class))
            .orElse(new OllamaEmbeddingProperties());

        assertThat(env.getProperty("mds.knowledge.embedding-model")).isNull();
        assertThat(props.getModel()).isEqualTo("bge-m3");
        assertThat(props.toOptions().getModel()).isEqualTo("bge-m3");
        assertThat(MdsKnowledgeConfiguration.resolveEmbeddingModelName(props)).isEqualTo("bge-m3");
    }

    @Test
    void profileModelNameTracksExternalOllamaEmbeddingOverride() throws Exception {
        var env = new StandardEnvironment();
        env.getPropertySources()
            .addFirst(new MapPropertySource("override",
                    java.util.Map.of("spring.ai.ollama.embedding.model", "nomic-embed-text")));
        var loader = new YamlPropertySourceLoader();
        for (var source : loader.load("application", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }
        var props = Binder.get(env)
            .bind(OllamaEmbeddingProperties.CONFIG_PREFIX, Bindable.of(OllamaEmbeddingProperties.class))
            .orElse(new OllamaEmbeddingProperties());

        assertThat(props.toOptions().getModel()).isEqualTo("nomic-embed-text");
        assertThat(MdsKnowledgeConfiguration.resolveEmbeddingModelName(props)).isEqualTo("nomic-embed-text");
    }

    @Test
    void bootstrapPublishesWithExplicitVersionAndAudience() throws Exception {
        var store = mock(PgMdsKnowledgeStore.class);
        MdsKnowledgeConfiguration.bootstrap(store, "issuer", "v2", "manual.docx", "manual", "alice", "Equipment", "v1");
        var release = new PgMdsKnowledgeStore.Release("issuer", "v2");
        var source = new PgMdsKnowledgeStore.DocxSource("manual", java.nio.file.Path.of("manual.docx"), "alice",
                "Equipment");
        verify(store).stageDocx(release, java.util.List.of(source));
        verify(store).publish(release, "v1");
    }

    @Test
    void initialBootstrapUsesTenantPublicSourceAndInitialPublish() throws Exception {
        var store = mock(PgMdsKnowledgeStore.class);
        MdsKnowledgeConfiguration.bootstrap(store, "issuer", "v1", "manual.docx", "manual", "", "Equipment", "");
        var release = new PgMdsKnowledgeStore.Release("issuer", "v1");
        var source = new PgMdsKnowledgeStore.DocxSource("manual", java.nio.file.Path.of("manual.docx"), null,
                "Equipment");
        verify(store).stageDocx(release, java.util.List.of(source));
        verify(store).publish(release, null);
    }

    @Test
    void persistentReaderStartsWithoutOriginalDocument() throws Exception {
        var store = mock(PgMdsKnowledgeStore.class);
        MdsKnowledgeConfiguration.bootstrap(store, "", "v1", "", "manual", "", "Equipment", "");
        verifyNoInteractions(store);
    }

    @Test
    void configuredDocumentWithoutTenantFailsInsteadOfSilentlySkippingImport() {
        var store = mock(PgMdsKnowledgeStore.class);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> MdsKnowledgeConfiguration.bootstrap(store, "", "v1", "manual.docx", "manual", "",
                    "Equipment", ""))
            .withMessageContaining("tenant");
        verifyNoInteractions(store);
    }

    @Test
    void stagingFailureNeverPublishesPartialKnowledge() throws Exception {
        var store = mock(PgMdsKnowledgeStore.class);
        org.mockito.Mockito.when(store.stageDocx(any(), any())).thenThrow(new java.io.IOException("unreadable"));
        org.assertj.core.api.Assertions.assertThatIOException()
            .isThrownBy(() -> MdsKnowledgeConfiguration.bootstrap(store, "issuer", "v1", "manual.docx", "manual", "",
                    "Equipment", ""));
        org.mockito.Mockito.verify(store, org.mockito.Mockito.never()).publish(any(), any());
    }

    @Test
    void rejectsBlankEmbeddingModel() {
        var properties = new OllamaEmbeddingProperties();
        properties.setModel("  ");
        org.assertj.core.api.Assertions.assertThatIllegalStateException()
            .isThrownBy(() -> MdsKnowledgeConfiguration.resolveEmbeddingModelName(properties));
    }

}
