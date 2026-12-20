package booking.harness;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

final class Wire {
    record Call(long room, Instant start, Instant end) {}
    record Cause(String type, String state) {}
    record Reply(Long id, String domain, List<Cause> causes) {
        static Reply success(long id) { return new Reply(id, "", List.of()); }

        static Reply failure(Throwable error, String domain) {
            var causes = new ArrayList<Cause>();
            var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
            for (var c = error; c != null && seen.add(c); c = c.getCause()) {
                var state = c instanceof SQLException sql ? sql.getSQLState() : null;
                causes.add(new Cause(c.getClass().getName(), state == null ? "" : state));
            }
            return new Reply(null, domain, List.copyOf(causes));
        }

        void write(DataOutputStream out) throws IOException {
            out.writeBoolean(id != null);
            if (id != null) out.writeLong(id);
            out.writeUTF(domain);
            out.writeInt(causes.size());
            for (var cause : causes) {
                out.writeUTF(cause.type());
                out.writeUTF(cause.state());
            }
            out.flush();
        }

        static Reply read(DataInputStream in) throws IOException {
            Long id = in.readBoolean() ? in.readLong() : null;
            String domain = in.readUTF();
            int size = in.readInt();
            if (size < 0 || size > 1024) throw new IOException("Invalid cause chain length");
            var causes = new ArrayList<Cause>();
            for (int i = 0; i < size; i++) causes.add(new Cause(in.readUTF(), in.readUTF()));
            return new Reply(id, domain, List.copyOf(causes));
        }

        void signalToPgrace() throws Exception {
            if (id != null) return;
            Exception chain = null;
            for (var cause : causes.reversed()) {
                chain = cause.state().isEmpty() ? new Exception(cause.type(), chain)
                        : new SQLException(cause.type(), cause.state(), chain);
            }
            if ("RoomUnavailable".equals(domain) && causes.stream().noneMatch(c -> conflict(c.state()))) {
                // A correctly translated constraint rejection can retain its original cause for evidence.
                throw new Rejected(chain);
            }
            throw new Exception("Remote failure: " + domain, chain);
        }
    }

    static final class Rejected extends Exception {
        Rejected(Exception chain) { super(chain); }
    }

    static boolean conflict(String state) { return "40001".equals(state) || "40P01".equals(state); }

    static int remaining(long deadline) throws SocketTimeoutException {
        long millis = deadline - System.currentTimeMillis();
        if (millis <= 0) throw new SocketTimeoutException("Shared trial deadline exceeded");
        return Math.toIntExact(millis);
    }

    static void sendCall(DataOutputStream out, Call call) throws IOException {
        out.writeLong(call.room());
        out.writeUTF(call.start() == null ? "" : call.start().toString());
        out.writeUTF(call.end() == null ? "" : call.end().toString());
    }

    static Call receiveCall(DataInputStream in) throws IOException {
        return new Call(in.readLong(), instant(in.readUTF()), instant(in.readUTF()));
    }

    private static Instant instant(String value) { return value.isEmpty() ? null : Instant.parse(value); }

    private Wire() {}
}
