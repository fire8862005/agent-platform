import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
public final class SemanticMutationRunner {
    public static void main(String[] args) {
        var builder = LauncherDiscoveryRequestBuilder.request();
        for (String name : args) builder.selectors(DiscoverySelectors.selectClass(name));
        var listener = new SummaryGeneratingListener();
        LauncherFactory.create().execute(builder.build(), listener);
        var summary = listener.getSummary();
        summary.printTo(new PrintWriter(System.out, true, StandardCharsets.UTF_8));
        summary.printFailuresTo(new PrintWriter(System.out, true, StandardCharsets.UTF_8));
        if (summary.getTestsStartedCount() == 0 || summary.getTestsSkippedCount() > 0)
            throw new IllegalStateException("No complete behavior suite executed");
        System.exit(summary.getTotalFailureCount() == 0 ? 0 : 1);
    }
}
