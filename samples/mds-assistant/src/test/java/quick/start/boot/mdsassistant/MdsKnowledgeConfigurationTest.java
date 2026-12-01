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

}
