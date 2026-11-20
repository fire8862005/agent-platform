package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.sample.local.LocalCustomerTool;
import quick.start.boot.agentplatform.sample.remote.RemoteCustomerClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class SampleCustomerBoundaryTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { " " })
    void invalidIdentifiersFailBeforeAnHttpRequest(String id) {
        var builder = RestClient.builder().baseUrl("https://customer.example");
        var server = MockRestServiceServer.bindTo(builder).build();
        assertThatIllegalArgumentException().isThrownBy(() -> new RemoteCustomerClient(builder.build()).query(id));
        assertThatIllegalArgumentException().isThrownBy(() -> new LocalCustomerTool().queryCustomer(id));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "{}", "{\"customerId\":\"wrong\"}" })
    void emptyOrMismatchedResponsesAreRejected(String body) {
        var builder = RestClient.builder().baseUrl("https://customer.example");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://customer.example/customers/C1001"))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertThatIllegalStateException().isThrownBy(() -> new RemoteCustomerClient(builder.build()).query("C1001"))
            .withMessage("远程客户响应无效");
        server.verify();
    }

    @Test
    void remoteErrorsExposeOnlyTheStatusAndSuccessfulResponsesPreserveTheCustomer() {
        var builder = RestClient.builder().baseUrl("https://customer.example");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://customer.example/customers/C1001"))
            .andRespond(withServerError().body("private-upstream-detail"));
        server.expect(requestTo("https://customer.example/customers/C1001"))
            .andRespond(withSuccess("{\"customerId\":\"C1001\",\"name\":\"sample\"}", MediaType.APPLICATION_JSON));
        var client = new RemoteCustomerClient(builder.build());
        assertThatIllegalStateException().isThrownBy(() -> client.query("C1001")).withMessage("远程客户系统返回 HTTP 500");
        assertThat(client.query("C1001")).containsEntry("customerId", "C1001").containsEntry("name", "sample");
        assertThat(new LocalCustomerTool().queryCustomer("C1001").customerId()).isEqualTo("C1001");
        server.verify();
    }

}
