package quick.start.boot.mdsassistant;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.*;

/** 固定 Recipe 三种身份形式、查询身份与返回身份，不从待测解析结果推算期望值。 */
class MdsObjectTypeRecipeTest {

    @ParameterizedTest
    @CsvSource({ "R_A, false, Default.R_A.0, R_A", "R_A, true, Default.R_A.0, Default.R_A.0",
            "Space.R_A, false, Space.R_A.0, R_A", "Space.R_A, true, Space.R_A.0, Space.R_A.0",
            "Space.R_A.0, false, Space.R_A.0, R_A", "Space.R_A.0, true, Space.R_A.0, Space.R_A.0",
            "Space.R_A.7, true, Space.R_A.7, Space.R_A.7", "123, false, Default.123.0, 123",
            "Space.123.0, false, Space.123.0, 123", "000, false, Default.000.0, 000",
            "000.R_A, true, 000.R_A.0, 000.R_A.0", "Space.R_A.000, true, Space.R_A.000, Space.R_A.000" })
    void resolvesRecipeFormsWithExplicitExpectedIdentities(String raw, boolean versioned, String query,
            String response) {
        var ref = MdsObjectType.RECIPE.resolve(" " + raw + " ", versioned);
        assertThat(ref.type()).isEqualTo(MdsObjectType.RECIPE);
        assertThat(ref.rawIdent()).isEqualTo(raw);
        assertThat(ref.queryIdent()).isEqualTo(query);
        assertThat(ref.objectInfoResponseIdent()).isEqualTo(response);
    }

    static Stream<String> invalidInputs() {
        return Stream.of("", " ", ".", ".R", "Space.", "A.B.C.D", "R.2", "Default.R.xyz", "Default.R.-1", "Default.R.",
                "Default..0", ".R.0", "Default.R.0.0", "Default/R", "Space.R@A", "Space.R@A.0", "A".repeat(129),
                "A".repeat(129) + ".R", "A".repeat(129) + ".R.0", "Space." + "R".repeat(129),
                "Space." + "R".repeat(129) + ".0", "Space.R.1234567890123", "Space.R.+1");
    }

    @ParameterizedTest
    @MethodSource("invalidInputs")
    void rejectsInvalidIdentifiersInBothVersionModes(String ident) {
        for (boolean versioned : new boolean[] { false, true }) {
            assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve(ident, versioned))
                .isInstanceOf(MdsObjectType.InvalidIdentException.class);
        }
    }

    @Test
    void versionControlOffRequiresExactlyZeroRatherThanOtherNumericVersions() {
        for (var version : new String[] { "1", "000", "123456789012" }) {
            assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve("Space.R." + version, false))
                .isInstanceOf(MdsObjectType.InvalidIdentException.class)
                .hasMessageContaining("未开启 Recipe 版本管控");
        }
    }

    @Test
    void acceptsMaximumNamespaceNameAndVersionLengths() {
        String id = "A".repeat(128) + "." + "R".repeat(128) + ".123456789012";
        assertThat(MdsObjectType.RECIPE.resolve(id, true).queryIdent()).isEqualTo(id);
    }

}
