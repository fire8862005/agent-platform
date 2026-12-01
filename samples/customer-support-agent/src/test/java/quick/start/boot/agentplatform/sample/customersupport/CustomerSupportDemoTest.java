package quick.start.boot.agentplatform.sample.customersupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class CustomerSupportDemoTest {

    @Test
    void retainsTheExistingMemoryAndToolDemo(CapturedOutput output) {
        CustomerSupportDemo.main(new String[0]);

        assertThat(output.getOut())
            .contains("\"route\":\"refund\"", "\"route\":\"troubleshoot\"", "refund-shop", "router-shop")
            .doesNotContain("private-diagnostics", "other-policy", "other-router");
    }

    @Test
    void printsPersistentCitedSseAndReopensHistory(CapturedOutput output) throws Exception {
        PersistentSupportDemo.main(new String[0]);

        assertThat(output.getOut())
            .contains("event:start", "event:delta", "event:complete", "refund-shop", "\"persistedTurns\":2")
            .doesNotContain("event:error", "citationIndex");
    }

}
