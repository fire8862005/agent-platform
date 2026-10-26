package com.example.agentplatform.core;

import java.util.ArrayList;
import java.util.List;

public final class EvidenceTrace {

    private final List<ToolEvidence> evidences = new ArrayList<>();

    public synchronized void add(ToolEvidence evidence) {
        evidences.add(evidence);
    }

    public synchronized List<ToolEvidence> snapshot() {
        return List.copyOf(evidences);
    }

    public synchronized boolean hasSuccessfulEvidence() {
        return evidences.stream().anyMatch(e -> e.status() == ToolEvidence.Status.SUCCEEDED);
    }

}
