package com.example.agentplatform.sample.ruoyi;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuoyiAdapterConfigurationTest {

    @Test
    void emptyBusinessCredentialFailsBeforeAnyToolCanBeUsed() {
        assertThatThrownBy(() -> new RuoyiMcpAdapterConfiguration().ruoyiDepartmentTools(RestClient.builder(),
                URI.create("http://localhost:8080"), " ", ""))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("authorization is required");
    }

    @ParameterizedTest
    @ValueSource(strings = { "ftp://localhost", "http:/broken", "https://user@localhost", "https://localhost?q=x",
            "https://localhost#fragment" })
    void invalidServiceBaseUrlsAreRejected(String baseUrl) {
        assertThatThrownBy(() -> new RuoyiMcpAdapterConfiguration().ruoyiDepartmentTools(RestClient.builder(),
                URI.create(baseUrl), "sample-token", ""))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("service base URL");
    }

}
