package quick.start.boot.agentplatform.sample.context;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;

final class KnowledgeCommands {

    private final Environment options;

    private final ObjectMapper json;

    private final PgKnowledgeLibrary library;

    KnowledgeCommands(Environment options, EmbeddingModel embeddings, ObjectMapper json) {
        this.options = options;
        this.json = json;
        var database = new DriverManagerDataSource(options.getRequiredProperty("sample.knowledge.jdbc-url"),
                options.getRequiredProperty("sample.knowledge.username"),
                options.getRequiredProperty("sample.knowledge.password"));
        this.library = PgKnowledgeLibrary.open(database, embeddings,
                options.getRequiredProperty("sample.knowledge.dimensions", Integer.class),
                options.getRequiredProperty("spring.ai.ollama.embedding.options.model"));
    }

    void stage() throws IOException {
        Path manifest = Path.of(options.getRequiredProperty("sample.knowledge.manifest")).toAbsolutePath();
        Manifest spec = json.readValue(manifest.toFile(), Manifest.class);
        var sources = spec.sources().stream().map(source -> source.resolve(manifest.getParent())).toList();
        System.out.println("staged chunks=" + library.stage(release(), sources));
    }

    void publish() {
        var release = release();
        library.publish(release, options.getProperty("sample.knowledge.expected-version"));
        System.out.println("published version=" + release.version());
    }

    PgKnowledgeLibrary library() {
        return library;
    }

    PgKnowledgeLibrary.Reader reader() {
        // Local CLI identity; a server must supply authenticated identity instead.
        return new PgKnowledgeLibrary.Reader(tenant(), options.getProperty("sample.knowledge.subject", "sample-user"));
    }

    private PgKnowledgeLibrary.Release release() {
        return new PgKnowledgeLibrary.Release(tenant(), options.getRequiredProperty("sample.knowledge.version"));
    }

    private String tenant() {
        return options.getProperty("sample.knowledge.tenant", "sample-tenant");
    }

    record Manifest(List<SourceSpec> sources) {
    }

    record SourceSpec(String id, String file, KnowledgeFiles.Kind kind, String subject, String probe) {
        PgKnowledgeLibrary.Source resolve(Path directory) {
            return new PgKnowledgeLibrary.Source(id, directory.resolve(file), kind, subject, probe);
        }
    }

}
