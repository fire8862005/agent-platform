package quick.start.boot.agentplatform.demo.config;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingAssistantConfigurationTest {

    @Test
    void localDatabasePathStaysInTheDemoWorkspaceAndFailsClosedForProtectedWarehouses() throws Exception {
        var local = BookingAssistantConfiguration.safeDatabaseFile(Path.of("target", "booking-assistant"), "tasks");
        assertThat(local.toString()).endsWith(Path.of("target", "booking-assistant", "tasks").toString());

        assertThatThrownBy(() -> BookingAssistantConfiguration
            .safeDatabaseFile(Path.of("D:/code/ai/lianghua/runtime_data/warehouse_reconstructed"), "tasks"))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> BookingAssistantConfiguration
            .safeDatabaseFile(Path.of("D:/code/ai/lianghua/runtime_data/warehouse"), "tasks"))
            .isInstanceOf(IllegalStateException.class);
    }

}
