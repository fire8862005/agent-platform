package quick.start.boot.agentplatform.sample.customersupport;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.ai.document.Document;
import quick.start.boot.agentplatform.core.ExecutionMetadata;

/**
 * Small, immutable fixture index. In production the same scope belongs in the data query.
 */
public final class SupportKnowledge {

    private final List<Entry> entries;

    public SupportKnowledge(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    public static SupportKnowledge demo() {
        return new SupportKnowledge(List.of(
                new Entry("shop", null, Topic.REFUND, "refund-shop", "Shop refund policy",
                        "Eligible purchases can be returned within 14 days of delivery."),
                new Entry("other", null, Topic.REFUND, "other-policy", "Other shop refund policy",
                        "Returns are permitted for 90 days."),
                new Entry("shop", null, Topic.MANUAL, "router-shop", "Router user manual",
                        "If the power light is off, check the power cable and outlet."),
                new Entry("shop", "alice", Topic.MANUAL, "private-diagnostics", "Router case notes",
                        "The router in Alice's case has a replacement power supply."),
                new Entry("other", null, Topic.MANUAL, "other-router", "Other shop router manual",
                        "The router must be serviced by the other shop.")));
    }

    List<Document> refundPolicies(ExecutionMetadata caller) {
        return search(caller, Topic.REFUND, "");
    }

    List<Document> searchManual(ExecutionMetadata caller, String query) {
        if (query == null || query.isBlank() || query.length() > 120) {
            return List.of();
        }
        return search(caller, Topic.MANUAL, query.strip().toLowerCase(Locale.ROOT));
    }

    private List<Document> search(ExecutionMetadata caller, Topic topic, String query) {
        return entries.stream()
            .filter(entry -> entry.topic() == topic && entry.visibleTo(caller) && entry.matches(query))
            .limit(3)
            .map(Entry::document)
            .toList();
    }

    public enum Topic {

        REFUND, MANUAL

    }

    public record Entry(String tenant, String subject, Topic topic, String sourceId, String title, String text) {

        private boolean visibleTo(ExecutionMetadata caller) {
            return tenant.equals(caller.tenantId()) && (subject == null || subject.equals(caller.subjectId()));
        }

        private boolean matches(String query) {
            return title.toLowerCase(Locale.ROOT).contains(query) || text.toLowerCase(Locale.ROOT).contains(query);
        }

        private Document document() {
            return Document.builder().id(sourceId).text(text).metadata(Map.of("title", title)).build();
        }

    }

}
