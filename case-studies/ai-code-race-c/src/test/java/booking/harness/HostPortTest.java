package booking.harness;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Amendment C8: the C7 retry stopped because the ephemeral range was misread as "3". */
class HostPortTest {

    @Test
    void parsesTheKernelFormat() {
        assertEquals(32768, BookingGateTest.parseEphemeralLow("32768\t60999"));
        assertEquals(32768, BookingGateTest.parseEphemeralLow("32768 60999\n"));
    }

    @Test
    void rejectsValuesThatLeaveNoCandidates() {
        for (String bad : new String[] {"3", "", "1024\t65535", "20000\t60999", "40000\t30000", "32768\t70000", "a b"}) {
            assertThrows(IllegalStateException.class, () -> BookingGateTest.parseEphemeralLow(bad), bad);
        }
        assertThrows(IllegalStateException.class, () -> BookingGateTest.parseEphemeralLow(null));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void readsTheLiveRangeAndFindsAPort() throws Exception {
        var text = new StringWriter();
        try (var log = new PrintWriter(text)) {
            int low = BookingGateTest.ephemeralLow(log);
            assertTrue(low > 20000, "ephemeral range start " + low);
            int port = BookingGateTest.hostPort(log);
            assertTrue(port >= 20000 && port < low && port != 9092, "port " + port);
        }
    }
}
