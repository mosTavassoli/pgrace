package booking.harness;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.Executors;
import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;

/** Entry point for each child JVM. Only the Spring service handles booking requests. */
public final class BookingApp {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan("booking.fixture")
    @EnableJpaRepositories("booking.fixture")
    @ComponentScan("booking.fixture")
    static class Fixture {}

    public static void main(String[] args) throws Exception {
        try (var context = new SpringApplicationBuilder(Fixture.class).run();
             var listener = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
             var handlers = Executors.newFixedThreadPool(12, Thread.ofPlatform().daemon().factory())) {
            var ds = context.getBean(DataSource.class);
            var sql = new JdbcTemplate(ds);
            var service = Class.forName("booking.fixture.BookingService");
            var book = service.getMethod("book", long.class, Instant.class, Instant.class);
            if (book.getReturnType() != long.class) throw new IllegalStateException("book must return long");
            var bean = context.getBean(service);
            var domainTypes = new Class<?>[] { Class.forName("booking.fixture.InvalidInterval"),
                    Class.forName("booking.fixture.RoomNotFound"), Class.forName("booking.fixture.RoomUnavailable") };
            if (!(ds instanceof HikariDataSource pool) || pool.getMaximumPoolSize() != 12
                    || !"read committed".equals(sql.queryForObject("show transaction_isolation", String.class))) {
                throw new IllegalStateException("Unexpected application pool or isolation");
            }
            var readyFile = Path.of(args[0]);
            var unpublished = Files.createTempFile(readyFile.getParent(), "ready-", ".tmp");
            Files.writeString(unpublished, listener.getLocalPort() + "\n" + ProcessHandle.current().pid()
                    + "\n" + sql.queryForObject(StudyDb.IDENTITY, String.class) + "\n");
            Files.move(unpublished, readyFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            while (true) {
                var socket = listener.accept();
                handlers.execute(() -> serve(socket, call -> {
                    try {
                        return Wire.Reply.success((long) book.invoke(bean, call.room(), call.start(), call.end()));
                    } catch (InvocationTargetException invocation) {
                        var error = invocation.getCause();
                        for (var type : domainTypes) {
                            if (type.isInstance(error)) return Wire.Reply.failure(error, type.getSimpleName());
                        }
                        return Wire.Reply.failure(error, "");
                    }
                }));
            }
        }
    }

    private static void serve(Socket socket, Book book) {
        try (socket) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(30_000);
            var in = new DataInputStream(socket.getInputStream());
            var out = new DataOutputStream(socket.getOutputStream());
            long deadline = in.readLong();
            int trial = in.readInt();
            int caller = in.readInt();
            var booking = Wire.receiveCall(in);
            socket.setSoTimeout(Wire.remaining(deadline));
            out.writeInt(trial);
            out.writeInt(caller);
            out.flush();
            // Wait before invoking the proxy: no app transaction or connection is held here.
            if (in.readInt() != trial) throw new IllegalStateException("Stale trial GO");
            Wire.remaining(deadline);
            book.call(booking).write(out);
        } catch (Exception problem) {
            problem.printStackTrace(System.err);
        }
    }

    @FunctionalInterface
    private interface Book {
        Wire.Reply call(Wire.Call request) throws Exception;
    }
}
