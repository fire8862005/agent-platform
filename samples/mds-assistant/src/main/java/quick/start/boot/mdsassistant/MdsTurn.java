package quick.start.boot.mdsassistant;

import java.time.Instant;

record MdsTurn(String question, String answer, Instant occurredAt) {
}
