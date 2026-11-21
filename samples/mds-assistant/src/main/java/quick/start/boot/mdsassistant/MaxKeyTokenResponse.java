package quick.start.boot.mdsassistant;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.core.endpoint.DefaultMapOAuth2AccessTokenResponseConverter;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;

final class MaxKeyTokenResponse {

    private static final DefaultMapOAuth2AccessTokenResponseConverter STANDARD = new DefaultMapOAuth2AccessTokenResponseConverter();

    private MaxKeyTokenResponse() {
    }

    static RestClientAuthorizationCodeTokenResponseClient client() {
        var responseConverter = new OAuth2AccessTokenResponseHttpMessageConverter();
        responseConverter.setAccessTokenResponseConverter(MaxKeyTokenResponse::convert);
        var rest = RestClient.builder()
            .configureMessageConverters(converters -> converters.addCustomConverter(new FormHttpMessageConverter())
                .addCustomConverter(responseConverter))
            .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
            .build();
        var client = new RestClientAuthorizationCodeTokenResponseClient();
        client.setRestClient(rest);
        return client;
    }

    // MaxKey 4.2 can serialize its Java token object instead of the OAuth token wire
    // format.
    static OAuth2AccessTokenResponse convert(Map<String, Object> response) {
        if (response.containsKey("access_token")) {
            return STANDARD.convert(response);
        }
        if (!(response.get("value") instanceof String access) || access.isBlank()
                || !(response.get("additionalInformation") instanceof Map<?, ?> details)
                || !(details.get("id_token") instanceof String idToken) || idToken.isBlank()) {
            throw new IllegalArgumentException("Invalid MaxKey token response");
        }
        var token = new HashMap<String, Object>();
        token.put("access_token", access);
        token.put("token_type", response.get("tokenType"));
        token.put("expires_in", response.get("expiresIn"));
        token.put("id_token", idToken);
        if (response.get("scope") instanceof List<?> scope) {
            token.put("scope", scope.stream().map(String.class::cast).collect(Collectors.joining(" ")));
        }
        return STANDARD.convert(token);
    }

}
