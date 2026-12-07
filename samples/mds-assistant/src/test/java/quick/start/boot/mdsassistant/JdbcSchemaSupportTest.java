package quick.start.boot.mdsassistant;

import java.util.UUID;
import java.sql.SQLException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.UncategorizedSQLException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class JdbcSchemaSupportTest {

    @Test
    void columnInAnotherSchemaDoesNotHideMissingColumnInCurrentSchema() {
        var jdbc = database();
        jdbc.execute("CREATE TABLE DECOY.EXAMPLE (id INTEGER, generation VARCHAR(36))");
        jdbc.execute("CREATE TABLE ACTIVE.EXAMPLE (id INTEGER)");
        JdbcSchemaSupport.ensureColumn(jdbc, "EXAMPLE", "generation", "VARCHAR(36)");
        jdbc.update("INSERT INTO EXAMPLE (id, generation) VALUES (1, 'current')");
        assertThat(jdbc.queryForObject("SELECT generation FROM EXAMPLE", String.class)).isEqualTo("current");
        JdbcSchemaSupport.ensureColumn(jdbc, "EXAMPLE", "generation", "VARCHAR(36)");
    }

    @Test
    void indexInAnotherSchemaDoesNotHideMissingIndexInCurrentSchema() {
        var jdbc = database();
        jdbc.execute("CREATE TABLE DECOY.EXAMPLE (id INTEGER)");
        jdbc.execute("CREATE TABLE ACTIVE.EXAMPLE (id INTEGER)");
        jdbc.execute("CREATE INDEX DECOY.IDX_EXAMPLE ON DECOY.EXAMPLE (id)");
        JdbcSchemaSupport.ensureIndex(jdbc, "EXAMPLE", "IDX_EXAMPLE", "id");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_SCHEMA = 'ACTIVE' AND INDEX_NAME = 'IDX_EXAMPLE'",
                Integer.class))
            .isEqualTo(1);
        JdbcSchemaSupport.ensureIndex(jdbc, "EXAMPLE", "IDX_EXAMPLE", "id");
    }

    @ParameterizedTest
    @CsvSource({ "column,42701,0", "index,42P07,0", "column,42S21,1060", "index,42S11,1061", "column,42S21,42121",
            "index,42S11,42111" })
    void concurrentDuplicateDdlIsHarmless(String kind, String state, int code) {
        var jdbc = failingDdl(state, code);
        ensure(jdbc, kind);
    }

    @ParameterizedTest
    @ValueSource(strings = { "column", "index" })
    void unrelatedDdlFailureIsNotSwallowed(String kind) {
        var jdbc = failingDdl("08006", 0);
        assertThatThrownBy(() -> ensure(jdbc, kind)).isInstanceOf(UncategorizedSQLException.class);
    }

    private JdbcTemplate failingDdl(String state, int code) {
        var jdbc = mock(JdbcTemplate.class);
        // 模拟元数据检查结束后，另一个初始化进程先完成 DDL 的竞争窗口。
        when(jdbc.execute(ArgumentMatchers.<ConnectionCallback<Boolean>>any())).thenReturn(false);
        doThrow(new UncategorizedSQLException("DDL", "DDL", new SQLException("DDL failure", state, code))).when(jdbc)
            .execute(anyString());
        return jdbc;
    }

    private void ensure(JdbcTemplate jdbc, String kind) {
        if (kind.equals("column")) {
            JdbcSchemaSupport.ensureColumn(jdbc, "EXAMPLE", "generation", "VARCHAR(36)");
        }
        else {
            JdbcSchemaSupport.ensureIndex(jdbc, "EXAMPLE", "IDX_EXAMPLE", "id");
        }
    }

    private JdbcTemplate database() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS DECOY\\;CREATE SCHEMA IF NOT EXISTS ACTIVE\\;SET SCHEMA ACTIVE",
                "sa", "");
        return new JdbcTemplate(source);
    }

}
