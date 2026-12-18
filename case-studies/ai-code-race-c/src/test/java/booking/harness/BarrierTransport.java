package booking.harness;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Persistent per-caller lanes and an independent GO channel per child JVM. */
final class BarrierTransport implements AutoCloseable {
    static final int LANES = 10;

    @FunctionalInterface
    interface Book { Wire.Reply call(Wire.Call request) throws Exception; }

    final String name;
    private final Channel control;
    private final List<Channel> lanes;

    private BarrierTransport(String name, Channel control, List<Channel> lanes) {
        this.name = name;
        this.control = control;
        this.lanes = lanes;
    }

    static BarrierTransport connect(String name, int port, long deadline) throws IOException {
        var channels = new ArrayList<Channel>();
        try {
            for (int lane = -1; lane < LANES; lane++) {
                var socket = new Socket();
                try {
                    socket.connect(new InetSocketAddress("127.0.0.1", port), Wire.remaining(deadline));
                    var channel = new Channel(socket);
                    channels.add(channel);
                    channel.timeout(deadline);
                    channel.out.writeInt(lane);
                    channel.out.flush();
                    if (channel.in.readInt() != lane) throw new IOException("Wrong startup lane");
                } catch (IOException failure) {
                    socket.close();
                    throw failure;
                }
            }
            return new BarrierTransport(name, channels.getFirst(), List.copyOf(channels.subList(1, channels.size())));
        } catch (IOException failure) {
            for (var channel : channels) channel.close();
            throw failure;
        }
    }

    Wire.Reply call(int trial, int caller, long deadline, Wire.Call request, Runnable ready, PrintWriter log)
            throws IOException {
        var lane = lanes.get(caller / 2);
        String stage = "dispatch";
        try {
            lane.timeout(deadline);
            event(log, name, trial, caller, "dispatch", "");
            lane.out.writeLong(deadline);
            lane.out.writeInt(trial);
            lane.out.writeInt(caller);
            Wire.sendCall(lane.out, request);
            lane.out.flush();
            stage = "READY-receive";
            lane.timeout(deadline);
            identify(lane.in, trial, caller);
            event(log, name, trial, caller, "READY-received", "");
            ready.run();
            stage = "reply-receive";
            lane.timeout(deadline);
            identify(lane.in, trial, caller);
            var reply = Wire.Reply.read(lane.in);
            event(log, name, trial, caller, "reply-received", "request=" + request + " response=" + reply);
            return reply;
        } catch (IOException | RuntimeException failure) {
            event(log, name, trial, caller, "failure", stage + ": " + failure);
            throw failure;
        }
    }

    void go(int trial, long deadline, PrintWriter log) throws IOException {
        try {
            control.timeout(deadline);
            control.out.writeLong(deadline);
            control.out.writeInt(trial);
            control.out.flush();
            event(log, name, trial, -1, "GO-sent", "");
        } catch (IOException failure) {
            event(log, name, trial, -1, "failure", "GO-send: " + failure);
            throw failure;
        }
    }

    @Override public void close() {
        control.close();
        lanes.forEach(Channel::close);
    }

    static void serve(ServerSocket listener, String name, Book book, PrintWriter log) throws Exception {
        var child = new Child(name, book, log);
        var channels = new ArrayList<Channel>();
        var reserved = ConcurrentHashMap.<Integer>newKeySet();
        try {
            for (int n = 0; n <= LANES; n++) {
                var channel = new Channel(listener.accept());
                channels.add(channel);
                channel.socket.setSoTimeout(30_000);
                int lane = channel.in.readInt();
                if (lane < -1 || lane >= LANES || !reserved.add(lane)) throw new IOException("Invalid lane " + lane);
                channel.out.writeInt(lane);
                channel.out.flush();
                Thread.ofPlatform().daemon().name("arm-c-lane-" + lane).start(() -> {
                    try {
                        if (lane == -1) child.control(channel);
                        else child.requests(channel, lane);
                    } catch (Exception failure) {
                        event(log, name, -1, lane, "channel-closed", failure.toString());
                        channel.close();
                    }
                });
            }
            // A closed channel must not be reconnected or silently retried.
            new CountDownLatch(1).await();
        } finally {
            channels.forEach(Channel::close);
        }
    }

    private static final class Child {
        private final ConcurrentHashMap<Integer, Wave> waves = new ConcurrentHashMap<>();
        private final String name;
        private final Book book;
        private final PrintWriter log;

        Child(String name, Book book, PrintWriter log) {
            this.name = name;
            this.book = book;
            this.log = log;
        }

        void control(Channel channel) throws IOException {
            while (true) {
                channel.socket.setSoTimeout(0); // Idle between trials. Frames carry the shared deadline.
                long deadline = channel.in.readLong();
                channel.timeout(deadline);
                int trial = channel.in.readInt();
                var wave = waves.get(trial);
                if (wave == null || wave.deadline != deadline || wave.callers.size() != wave.expected
                        || wave.go.getCount() == 0) throw new IOException("Early, duplicate or stale GO: " + trial);
                event(log, name, trial, -1, "GO-received", "");
                wave.go.countDown();
            }
        }

        void requests(Channel channel, int lane) throws Exception {
            while (true) {
                channel.socket.setSoTimeout(0);
                long deadline = channel.in.readLong();
                channel.timeout(deadline);
                int trial = channel.in.readInt();
                int caller = channel.in.readInt();
                String stage = "request-receive";
                try {
                    int parity = name.equals("A") ? 0 : 1;
                    if (caller != lane * 2 + parity) throw new IOException("Caller does not match lane");
                    var request = Wire.receiveCall(channel.in);
                    event(log, name, trial, caller, "received", "");
                    var wave = waves.computeIfAbsent(trial, ignored -> new Wave(deadline, trial < 0 ? 1 : LANES));
                    if (wave.deadline != deadline || !wave.callers.add(caller)) {
                        throw new IOException("Duplicate caller or inconsistent deadline");
                    }
                    stage = "READY-send";
                    identify(channel.out, trial, caller);
                    channel.out.flush();
                    event(log, name, trial, caller, "READY-sent", "");
                    stage = "GO-wait";
                    if (!wave.go.await(Wire.remaining(deadline), TimeUnit.MILLISECONDS)) {
                        throw new IOException("GO deadline exceeded");
                    }
                    Wire.remaining(deadline);
                    event(log, name, trial, caller, "GO-received", "handler");
                    stage = "reply-send";
                    Wire.Reply reply;
                    AttemptTrace.enter(name, trial, caller);
                    try {
                        reply = book.call(request);
                    } finally {
                        AttemptTrace.leave();
                    }
                    Wire.remaining(deadline);
                    if (wave.finished.incrementAndGet() == wave.expected) waves.remove(trial, wave);
                    identify(channel.out, trial, caller);
                    reply.write(channel.out);
                    event(log, name, trial, caller, "reply-sent", "");
                } catch (Exception failure) {
                    event(log, name, trial, caller, "failure", stage + ": " + failure);
                    throw failure;
                }
            }
        }
    }

    private static final class Wave {
        final long deadline;
        final int expected;
        final Set<Integer> callers = ConcurrentHashMap.newKeySet();
        final CountDownLatch go = new CountDownLatch(1);
        final AtomicInteger finished = new AtomicInteger();

        Wave(long deadline, int expected) {
            this.deadline = deadline;
            this.expected = expected;
        }
    }

    static void event(PrintWriter log, String name, int trial, int caller, String stage, String detail) {
        log.printf("utc=%s trial=%d caller=%d jvm=%s stage=%s %s%n", Instant.now(), trial, caller, name, stage, detail);
    }

    private static void identify(DataInputStream in, int trial, int caller) throws IOException {
        if (in.readInt() != trial || in.readInt() != caller) throw new IOException("Stale trial or mismatched caller");
    }

    private static void identify(DataOutputStream out, int trial, int caller) throws IOException {
        out.writeInt(trial);
        out.writeInt(caller);
    }

    private static final class Channel {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;

        Channel(Socket socket) throws IOException {
            this.socket = socket;
            socket.setTcpNoDelay(true);
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        }

        void timeout(long deadline) throws IOException { socket.setSoTimeout(Wire.remaining(deadline)); }

        void close() {
            try { socket.close(); } catch (IOException ignored) { /* Best effort during teardown. */ }
        }
    }
}
