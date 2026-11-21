package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MaxKeyTokenResponseTest {

    @Test
    void adaptsTheObservedMaxKeyResponseWithoutDroppingTheIdToken() {
        var response = MaxKeyTokenResponse.convert(Map.of("value", "access", "tokenType", "bearer", "expiresIn", 839,
                "scope", List.of("openid", "profile"), "additionalInformation", Map.of("id_token", "signed-id")));
        assertThat(response.getAccessToken().getTokenValue()).isEqualTo("access");
        assertThat(response.getAccessToken().getScopes()).containsExactlyInAnyOrder("openid", "profile");
        assertThat(response.getAdditionalParameters()).containsEntry("id_token", "signed-id");
    }

}
