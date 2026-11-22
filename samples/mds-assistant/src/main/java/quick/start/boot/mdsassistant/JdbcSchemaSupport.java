package quick.start.boot.mdsassistant;

import java.util.Objects;
import java.sql.SQLException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

final class JdbcSchemaSupport {

    private JdbcSchemaSupport() {
    }

    static void ensureIndex(JdbcTemplate jdbc, String table, String index, String columns) {
        requireIdentifier(table);
        requireIdentifier(index);
        for (String column : columns.split(",")) {
            requireIdentifier(column.strip());
        }
        boolean present = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            try (var indexes = connection.getMetaData()
                .getIndexInfo(connection.getCatalog(), null, table, false, false)) {
                while (indexes.next()) {
                    if (index.equalsIgnoreCase(indexes.getString("INDEX_NAME"))) {
                        return true;
                    }
                }
                return false;
            }
        });
        if (!present) {
            try {
                jdbc.execute("CREATE INDEX " + index + " ON " + table + " (" + columns + ")");
            }
            catch (DataAccessException error) {
                if (!alreadyExists(error, 1061, 42111, "42S11")) {
                    throw error;
                }
            }
        }
    }

    static void ensureColumn(JdbcTemplate jdbc, String table, String column, String declaration) {
        requireIdentifier(table);
        requireIdentifier(column);
        boolean present = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            try (var columns = connection.getMetaData().getColumns(connection.getCatalog(), null, table, column)) {
                while (columns.next()) {
                    if (table.equalsIgnoreCase(columns.getString("TABLE_NAME"))
                            && column.equalsIgnoreCase(columns.getString("COLUMN_NAME"))) {
                        return true;
                    }
                }
                return false;
            }
        });
        if (!present) {
            try {
                jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + declaration);
            }
            catch (DataAccessException error) {
                if (!alreadyExists(error, 1060, 42121, "42S21")) {
                    throw error;
                }
            }
        }
    }

    private static boolean alreadyExists(Throwable error, int mysqlCode, int h2Code, String sqlState) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && (mysqlCode == sql.getErrorCode() || h2Code == sql.getErrorCode()
                    || sqlState.equals(sql.getSQLState()))) {
                return true;
            }
        }
        return false;
    }

    private static void requireIdentifier(String value) {
        Objects.requireNonNull(value, "identifier");
        if (!value.matches("[A-Za-z][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("invalid schema identifier");
        }
    }

}
