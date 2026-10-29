package com.example.agentplatform.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class EvidenceTrace {

    private final List<EvidenceRecord> evidences = new ArrayList<>();

    public synchronized void add(EvidenceRecord evidence) {
        evidences.add(Objects.requireNonNull(evidence, "evidence"));
    }

    public synchronized List<EvidenceRecord> snapshot() {
        return List.copyOf(evidences);
    }

    public synchronized List<ToolEvidence> toolEvidence() {
        return evidences.stream().filter(ToolEvidence.class::isInstance).map(ToolEvidence.class::cast).toList();
    }

    public synchronized List<RetrievalSource> retrievalSources() {
        return evidences.stream().filter(RetrievalSource.class::isInstance).map(RetrievalSource.class::cast).toList();
    }

    public synchronized boolean hasSuccessfulToolEvidence() {
        return evidences.stream()
            .anyMatch(e -> e.getKind() == EvidenceRecord.Kind.TOOL_RESULT
                    && e.status() == EvidenceRecord.Status.SUCCEEDED);
    }

    public synchronized boolean hasRetrievalSources() {
        return evidences.stream()
            .anyMatch(e -> e.getKind() == EvidenceRecord.Kind.RETRIEVAL_SOURCE
                    && e.status() == EvidenceRecord.Status.SUCCEEDED);
    }

    public synchronized boolean hasAnySuccessfulEvidence() {
        return evidences.stream().anyMatch(e -> e.status() == EvidenceRecord.Status.SUCCEEDED);
    }

}
