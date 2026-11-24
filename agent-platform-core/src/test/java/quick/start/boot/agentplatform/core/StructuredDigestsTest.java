package quick.start.boot.agentplatform.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructuredDigestsTest {

    @Test
    void lengthPrefixingPreventsBoundaryCollisions() {
        assertThat(StructuredDigests.sha256Hex("ab", "c")).isNotEqualTo(StructuredDigests.sha256Hex("a", "bc"));
        assertThat(StructuredDigests.sha256Hex("issuer", "alice")).hasSize(64);
        assertThat(StructuredDigests.sha256Bytes("issuer", "alice")).hasSize(32);
    }

    @Test
    void rejectsNullComponents() {
        assertThatThrownBy(() -> StructuredDigests.sha256Hex("a", null)).isInstanceOf(NullPointerException.class);
    }

}
