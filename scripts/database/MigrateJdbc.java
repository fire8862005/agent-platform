import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Explicit one-time JDBC copy. Sources stay read-only; target commits only after full equality checks. */
public class MigrateJdbc {
    public static void main(String[] args) {
        try {
            run(args);
        }
        catch (Exception failure) {
            // Driver messages may contain row contents or credentials. Do not print them.
            System.err.println("Migration failed: " + failure.getClass().getSimpleName()
                    + (failure instanceof SQLException sql ? " SQLState=" + sql.getSQLState() : ""));
            System.exit(1);
        }
    }

    static void run(String[] args) throws Exception {
        if (args.length != 3 || !Set.of("--apply", "--verify").contains(args[2])) {
            throw new IllegalArgumentException("Usage: MigrateJdbc source.properties database.properties --apply|--verify");
        }
        var sources = properties(Path.of(args[0]));
        var database = properties(Path.of(args[1]));
        String url = required(database, "spring.datasource.url");
        if (!url.startsWith("jdbc:postgresql:")) throw new IllegalArgumentException("Target must be PostgreSQL");
        boolean apply = args[2].equals("--apply");
        try (var target = DriverManager.getConnection(url, required(database, "spring.datasource.username"),
                required(database, "spring.datasource.password"))) {
            target.setReadOnly(!apply);
            target.setAutoCommit(false);
            try {
                for (String name : required(sources, "stores").split(",")) {
                    migrate(sources, name.strip(), target, apply);
                }
                target.commit();
                System.out.println(apply ? "COMMITTED: all source/target fingerprints match" : "VERIFIED: all source/target fingerprints match");
            }
            catch (Exception failure) {
                target.rollback();
                throw failure;
            }
        }
    }

    private static void migrate(Properties options, String name, Connection target, boolean apply) throws Exception {
        String prefix = "source." + identifier(name) + ".";
        String url = required(options, prefix + "url");
        validateSource(url);
        String schema = identifier(required(options, prefix + "schema"));
        String targetSchema = identifier(required(options, prefix + "target-schema"));
        target.setSchema(targetSchema);
        try (var source = DriverManager.getConnection(url, options.getProperty(prefix + "username", "sa"),
                options.getProperty(prefix + "password", ""))) {
            source.setReadOnly(true);
            source.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            source.setAutoCommit(false);
            for (String rawTable : required(options, prefix + "tables").split(",")) {
                String table = identifier(rawTable.strip());
                var columns = columns(source, schema, table);
                if (!columns.equals(columns(target, targetSchema, table))) {
                    throw new IllegalStateException("Column mismatch: " + table);
                }
                String order = order(source, schema, table);
                if (apply) copy(source, schema, target, targetSchema, table, columns);
                var before = fingerprint(source, schema, table, order);
                var after = fingerprint(target, targetSchema, table, order);
                if (!before.equals(after)) throw new IllegalStateException("Fingerprint mismatch: " + table);
                System.out.println(targetSchema + "." + table + " " + before);
            }
            source.rollback();
        }
    }

    private static void copy(Connection source, String sourceSchema, Connection target, String targetSchema,
            String table, List<String> columns) throws SQLException {
        String placeholders = String.join(",", Collections.nCopies(columns.size(), "?"));
        String insert = "INSERT INTO " + targetSchema + "." + table + " (" + String.join(",", columns)
                + ") VALUES (" + placeholders + ") ON CONFLICT DO NOTHING";
        try (var read = source.createStatement(); var rows = read.executeQuery("SELECT " + String.join(",", columns) + " FROM " + sourceSchema + "." + table);
                var write = target.prepareStatement(insert)) {
            while (rows.next()) {
                for (int column = 1; column <= columns.size(); column++) {
                    Object value = rows.getObject(column);
                    if (value instanceof Clob) write.setString(column, rows.getString(column));
                    else write.setObject(column, value);
                }
                write.addBatch();
            }
            write.executeBatch();
        }
    }

    private static List<String> columns(Connection connection, String schema, String table) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT * FROM " + schema + "." + table + " WHERE 1=0")) {
            var metadata = rows.getMetaData();
            var names = new ArrayList<String>();
            for (int i = 1; i <= metadata.getColumnCount(); i++) names.add(identifier(metadata.getColumnName(i).toLowerCase(Locale.ROOT)));
            names.sort(String::compareTo);
            return names;
        }
    }

    private static String order(Connection connection, String schema, String table) throws SQLException {
        var metadata = connection.getMetaData();
        boolean upper = metadata.storesUpperCaseIdentifiers();
        var keys = new TreeMap<Short, String>();
        try (var rows = metadata.getPrimaryKeys(connection.getCatalog(), upper ? schema.toUpperCase(Locale.ROOT) : schema,
                upper ? table.toUpperCase(Locale.ROOT) : table)) {
            while (rows.next()) keys.put(rows.getShort("KEY_SEQ"), identifier(rows.getString("COLUMN_NAME")));
        }
        if (keys.isEmpty()) throw new IllegalStateException("A primary key is required: " + table);
        return String.join(",", keys.values());
    }

    private static String fingerprint(Connection connection, String schema, String table, String order) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT " + String.join(",", columns(connection, schema, table)) + " FROM " + schema + "." + table + " ORDER BY " + order)) {
            var metadata = rows.getMetaData();
            while (rows.next()) {
                count++;
                for (int column = 1; column <= metadata.getColumnCount(); column++) {
                    String value = canonical(rows, metadata.getColumnType(column), column);
                    byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
                    digest.update(ByteBuffer.allocate(4).putInt(value == null ? -1 : bytes.length).array());
                    digest.update(bytes);
                }
            }
        }
        return "rows=" + count + " sha256=" + HexFormat.of().formatHex(digest.digest());
    }

    private static String canonical(ResultSet rows, int type, int column) throws SQLException {
        if (rows.getObject(column) == null) return null;
        return switch (type) {
            case Types.TIMESTAMP -> rows.getTimestamp(column).toLocalDateTime().toString();
            case Types.BOOLEAN, Types.BIT -> Boolean.toString(rows.getBoolean(column));
            case Types.NUMERIC, Types.DECIMAL -> rows.getBigDecimal(column).stripTrailingZeros().toPlainString();
            default -> rows.getString(column);
        };
    }

    private static void validateSource(String url) throws Exception {
        if (url.startsWith("jdbc:postgresql:")) return;
        if (!url.startsWith("jdbc:h2:file:") || !url.contains(";ACCESS_MODE_DATA=r")
                || !url.contains(";IFEXISTS=TRUE") || !url.contains(";FILE_LOCK=NO")) {
            throw new IllegalArgumentException("H2 source must be an existing read-only snapshot without lock writes");
        }
        String file = url.substring("jdbc:h2:file:".length()).split(";", 2)[0];
        String resolved = Path.of(file + ".mv.db").toRealPath().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        for (String protectedRoot : List.of("d:/code/ai/lianghua/runtime_data/warehouse", "d:/code/ai/lianghua/runtime_data/warehouse_reconstructed")) {
            if (resolved.equals(protectedRoot) || resolved.startsWith(protectedRoot + "/")) {
                throw new IllegalArgumentException("Protected warehouse cannot be a migration workspace");
            }
        }
    }

    private static String identifier(String value) {
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("Invalid SQL identifier");
        return value;
    }

    private static Properties properties(Path path) throws Exception {
        var properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
    }

    private static String required(Properties properties, String key) {
        return Objects.requireNonNull(properties.getProperty(key), "Missing property: " + key);
    }
}
