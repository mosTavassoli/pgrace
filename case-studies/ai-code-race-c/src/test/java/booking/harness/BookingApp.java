package booking.harness;

import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ConfigurableApplicationContext;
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
        try (var listener = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            var readyFile = Path.of(args[0]);
            String name = args[1];
            var log = new PrintWriter(System.out, true);
            if (args.length == 3 && args[2].equals("noop")) {
                announce(listener, readyFile, "noop");
                BarrierTransport.serve(listener, name, call -> Wire.Reply.success(call.room()), log);
                return;
            }
            try (var context = new SpringApplicationBuilder(Fixture.class).run()) {
                serveBooking(context, listener, readyFile, name, log);
            }
        }
    }

    private static void serveBooking(ConfigurableApplicationContext context,
                                     ServerSocket listener, Path readyFile, String name, PrintWriter log)
            throws Exception {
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
        announce(listener, readyFile, sql.queryForObject(StudyDb.IDENTITY, String.class));
        BarrierTransport.serve(listener, name, call -> {
            try {
                return Wire.Reply.success((long) book.invoke(bean, call.room(), call.start(), call.end()));
            } catch (InvocationTargetException invocation) {
                var error = invocation.getCause();
                for (var type : domainTypes) {
                    if (type.isInstance(error)) return Wire.Reply.failure(error, type.getSimpleName());
                }
                return Wire.Reply.failure(error, "");
            }
        }, log);
    }

    private static void announce(ServerSocket listener, Path readyFile, String identity) throws Exception {
        var unpublished = Files.createTempFile(readyFile.getParent(), "ready-", ".tmp");
        Files.writeString(unpublished, listener.getLocalPort() + "\n" + ProcessHandle.current().pid()
                + "\n" + identity + "\n");
        Files.move(unpublished, readyFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
}
