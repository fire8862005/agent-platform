package quick.start.boot.agentplatform.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Computes unambiguous length-prefixed SHA-256 digests for structured identifiers and
 * idempotency keys.
 */
public final class StructuredDigests {

    private StructuredDigests() {
    }

    public static byte[] sha256Bytes(String... values) {
        Objects.requireNonNull(values, "values");
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = Objects.requireNonNull(value, "digest component").getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return digest.digest();
        }
        catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    public static String sha256Hex(String... values) {
        return HexFormat.of().formatHex(sha256Bytes(values));
    }

}
