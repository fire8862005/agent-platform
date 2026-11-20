package quick.start.boot.agentplatform.sample.remote;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("sample")
public record RemoteToolProperties(@DefaultValue("http://127.0.0.1:19090") URI remoteBaseUrl,
        @DefaultValue("3s") Duration connectTimeout, @DefaultValue("10s") Duration readTimeout) {
    public RemoteToolProperties {
        if (remoteBaseUrl == null || remoteBaseUrl.getHost() == null
                || !("http".equals(remoteBaseUrl.getScheme()) || "https".equals(remoteBaseUrl.getScheme()))) {
            throw new IllegalArgumentException("sample.remote-base-url 必须是有效的 HTTP(S) 地址");
        }
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative() || readTimeout == null
                || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("sample 的连接和读取超时必须大于零");
        }
    }
}
