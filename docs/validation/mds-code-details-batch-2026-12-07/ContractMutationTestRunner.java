import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
public final class ContractMutationTestRunner {
    public static void main(String[] args) {
        var request = LauncherDiscoveryRequestBuilder.request().selectors(
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsCodeDetailsBatchTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsQueryContractTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsQueryContractCompatibilityTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsMasterDataBatchTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsFabDetailTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsBusinessQueryTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsQueryMetricsTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsRelatedSummaryTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsRouteHistoryTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsQueriesTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsObjectDetailsTest"),
            DiscoverySelectors.selectClass("quick.start.boot.mdsassistant.MdsObjectTypeRecipeTest")).build();
        var listener = new SummaryGeneratingListener();
        LauncherFactory.create().execute(request, listener);
        var summary = listener.getSummary();
        summary.printTo(new PrintWriter(System.out, true, StandardCharsets.UTF_8));
        summary.printFailuresTo(new PrintWriter(System.out, true, StandardCharsets.UTF_8));
        if (summary.getTestsStartedCount() != 1241) throw new IllegalStateException("Expected 1241 behavior tests");
        System.exit(summary.getTotalFailureCount() == 0 ? 0 : 1);
    }
}
