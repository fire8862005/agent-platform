package quick.start.boot.agentplatform.sample.ruoyi;

import java.net.URI;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuoyiAdapterConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = { "ftp://localhost", "http:/broken", "https://user@localhost", "https://localhost?q=x",
            "https://localhost#fragment" })
    void invalidServiceBaseUrlsAreRejected(String baseUrl) {
        assertThatThrownBy(
                () -> new RuoyiMcpAdapterConfiguration().ruoyiApiClient(RestClient.builder(), URI.create(baseUrl)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("service base URL");
    }

}
