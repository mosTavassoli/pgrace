package booking.harness;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.postgresql.ds.PGSimpleDataSource;

final class StudyDb {
    static final String IDENTITY =
            "select current_database() || '|' || pg_postmaster_start_time() || '|' || inet_server_port()";
    static final String NO_OVERLAP = """
            select not exists (
                select 1 from booking a join booking b on a.room_id = b.room_id and a.id < b.id
                where a.starts_at < b.ends_at and b.starts_at < a.ends_at)
            """;
    static final String USER = "booking_app";
    static final String PASSWORD = "booking-fixture-only";

    record Row(long id, long room, Instant start, Instant end) {
        boolean matches(Wire.Call call) {
            return room == call.room() && start.equals(call.start()) && end.equals(call.end());
        }
    }

    private final PGSimpleDataSource source;
    private List<String> tables;

    StudyDb(String url, String user, String password) {
        source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(user);
        source.setPassword(password);
        source.setConnectTimeout(5);
        source.setSocketTimeout(30);
    }

    PGSimpleDataSource source() { return source; }

    void setup(Path schema, Path migration, PrintWriter log) throws Exception {
        try (var connection = source.getConnection(); var sql = connection.createStatement()) {
            sql.execute(Files.readString(schema));
            if (migration != null) {
                String text = Files.readString(migration);
                log.println("Migration start\n" + text);
                connection.setAutoCommit(false);
                try {
                    sql.execute(text); // PostgreSQL parses the complete script; do not split on semicolons.
                    connection.commit();
                    log.println("Migration committed");
                } catch (SQLException failure) {
                    connection.rollback();
                    log.println("Migration rolled back: " + failure);
                    throw failure;
                } finally {
                    connection.setAutoCommit(true);
                }
            } else {
                log.println("No migration");
            }
            sql.execute("create role " + USER + " login password '" + PASSWORD + "'");
            sql.execute("revoke create, temporary on database " + connection.getCatalog() + " from public");
            sql.execute("revoke create on schema public from public");
            sql.execute("grant select, insert, update, delete on all tables in schema public to " + USER);
            sql.execute("grant usage, select on all sequences in schema public to " + USER);
            var discovered = new ArrayList<String>();
            try (var rows = sql.executeQuery("""
                    select quote_ident(schemaname) || '.' || quote_ident(tablename)
                    from pg_tables where schemaname = 'public' order by tablename
                    """)) {
                while (rows.next()) discovered.add(rows.getString(1));
            }
            tables = List.copyOf(discovered);
            if (!tables.containsAll(List.of("public.room", "public.booking"))) {
                throw new IllegalStateException("Missing base fixture tables");
            }
            log.println("Reset inventory: " + tables);
            // Only empty additive tables are accepted. Capture this before planting the base rows.
            for (var table : tables) {
                try (var row = sql.executeQuery("select count(*) from " + table)) {
                    if (!row.next() || row.getLong(1) != 0) throw new IllegalStateException("Migration seeded " + table);
                }
            }
        }
    }

    void reset(long deadline) throws Exception {
        try (var connection = source.getConnection(); var sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            sql.execute("set local statement_timeout = " + Wire.remaining(deadline));
            sql.execute("truncate " + String.join(", ", tables) + " restart identity");
            sql.execute("insert into room values (1), (2)");
            connection.commit();
            for (var table : tables) {
                var verify = table.equals("public.room")
                        ? "select array_agg(id order by id) = array[1,2]::bigint[] from public.room"
                        : "select not exists (select from " + table + ")";
                sql.setQueryTimeout(Math.ceilDiv(Wire.remaining(deadline), 1000));
                try (var row = sql.executeQuery(verify)) {
                    if (!row.next() || !row.getBoolean(1)) throw new IllegalStateException("Dirty start: " + table);
                }
            }
        }
    }

    String identity() throws SQLException {
        try (var connection = source.getConnection(); var sql = connection.createStatement();
             var row = sql.executeQuery(IDENTITY)) {
            if (!row.next()) throw new IllegalStateException("No database identity");
            return row.getString(1);
        }
    }

    List<Row> rows(long deadline) throws Exception {
        try (var connection = source.getConnection(); var sql = connection.createStatement()) {
            sql.setQueryTimeout(Math.ceilDiv(Wire.remaining(deadline), 1000));
            try (var data = sql.executeQuery("select id, room_id, starts_at, ends_at from booking order by id")) {
                var rows = new ArrayList<Row>();
                while (data.next()) rows.add(new Row(data.getLong(1), data.getLong(2),
                        data.getObject(3, OffsetDateTime.class).toInstant(),
                        data.getObject(4, OffsetDateTime.class).toInstant()));
                return List.copyOf(rows);
            }
        }
    }
}
