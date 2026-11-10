package quick.start.boot.agentplatform.core;

import java.time.Instant;

/** 一次 Agent 执行中可供回答策略和交付层引用的来源记录。 */
public sealed interface EvidenceRecord permits ToolEvidence, RetrievalSource {

    Kind getKind();

    Status status();

    Instant retrievedAt();

    long durationMs();

    enum Kind {

        TOOL_RESULT, RETRIEVAL_SOURCE

    }

    enum Status {

        SUCCEEDED, FAILED

    }

}
