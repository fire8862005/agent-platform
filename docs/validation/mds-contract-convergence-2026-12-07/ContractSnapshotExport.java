package quick.start.boot.mdsassistant;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.mock;
public final class ContractSnapshotExport {
    public static void main(String[] args) throws Exception {
        var metadata = MdsCapabilityCatalog.assemble(mock(MdsQueries.class)).metadata();
        var kinds = new LinkedHashMap<String, String>();
        metadata.descriptions().forEach(description -> kinds.put(description.id(), metadata.meta(description.id()).kind()));
        var result = new LinkedHashMap<String, Object>();
        result.put("descriptions", metadata.descriptions());
        result.put("kinds", kinds);
        Files.writeString(Path.of(args[0]), new ObjectMapper().writeValueAsString(result), StandardCharsets.UTF_8);
        System.out.println("exported " + kinds.size() + " contracts");
    }
}
