package com.streamfusion.platform.camera.status.probe;

import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.status.probe.CameraProbeResult.Outcome;
import com.streamfusion.platform.camera.transport.http.CameraRequestAuthentication;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Internal, explicitly owned RTSP control check; no media session or background camera polling. */
public final class RtspDescribeProbe implements AutoCloseable {
    public record Limits(
            int concurrency,
            int dnsThreads,
            int dnsQueueCapacity,
            int maxHeaderBytes,
            int maxBodyBytes,
            int maxLineBytes,
            int maxDnsAddresses) {
        public Limits {
            if (concurrency < 1
                    || concurrency > 32
                    || dnsThreads < 1
                    || dnsThreads > concurrency
                    || dnsQueueCapacity < 1
                    || dnsQueueCapacity > 128
                    || maxHeaderBytes < 1
                    || maxHeaderBytes > 65_536
                    || maxBodyBytes < 1
                    || maxBodyBytes > 1_048_576
                    || maxLineBytes < 1
                    || maxLineBytes > 16_384
                    || maxLineBytes > maxHeaderBytes
                    || maxDnsAddresses < 1
                    || maxDnsAddresses > 128)
                throw new IllegalArgumentException("Invalid probe limits");
        }
    }

    public record Target(
            URI uri,
            String networkPolicyKey,
            String username,
            String password,
            Runnable authorizationCheck) {
        public Target(URI uri, String networkPolicyKey, String username, String password) {
            this(uri, networkPolicyKey, username, password, () -> {});
        }

        public Target {
            java.util.Objects.requireNonNull(authorizationCheck);
        }

        public boolean sameConnection(Target other) {
            return other != null
                    && java.util.Objects.equals(uri, other.uri)
                    && java.util.Objects.equals(networkPolicyKey, other.networkPolicyKey)
                    && java.util.Objects.equals(username, other.username)
                    && java.util.Objects.equals(password, other.password);
        }

        @Override
        public String toString() {
            return "Target[redacted]";
        }
    }

    /** One execution's cancellation handle. Socket registration and cancellation share a lock. */
    public static final class Cancellation {
        private volatile boolean cancelled;
        private volatile boolean timedOut;
        private final AtomicBoolean claimed = new AtomicBoolean();
        private volatile CompletableFuture<Void> resourcesStopped =
                CompletableFuture.completedFuture(null);
        private Socket socket;
        private Runnable cancelAction = () -> {};

        public synchronized void cancel() {
            cancelled = true;
            closeSocket();
            cancelAction.run();
        }

        public boolean isCancelled() {
            return cancelled;
        }

        /** Result completion is not DNS/resource completion; a target gate waits for the latter. */
        public void afterResourcesStopped(Runnable action) {
            resourcesStopped.thenRun(action);
        }

        /** Gives the active probe exclusive ownership of target resource cancellation. */
        public synchronized boolean claimResources(
                CompletableFuture<Void> stopped, Runnable onCancel) {
            if (cancelled || !claimed.compareAndSet(false, true)) return false;
            resourcesStopped = java.util.Objects.requireNonNull(stopped);
            cancelAction = java.util.Objects.requireNonNull(onCancel);
            return true;
        }

        private synchronized void timeout() {
            timedOut = true;
            closeSocket();
        }

        private synchronized boolean register(Socket next) {
            if (cancelled || timedOut || socket != null) {
                close(next);
                return false;
            }
            socket = next;
            return true;
        }

        private synchronized void release(Socket current) {
            close(current);
            if (socket == current) socket = null;
        }

        private void closeSocket() {
            if (socket != null) close(socket);
        }

        private static void close(Socket socket) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // A closed/failed socket is never reused.
            }
        }
    }

    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(String host) throws IOException;
    }

    private final CameraNetworkPolicy rules;
    private final Limits limits;
    private final Resolver resolver;
    private final Semaphore slots;
    private final ThreadPoolExecutor dns;
    private final ScheduledThreadPoolExecutor deadlines;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object lifecycle = new Object();
    private final Set<Execution> active = ConcurrentHashMap.newKeySet();
    private final Set<String> endpoints = ConcurrentHashMap.newKeySet();

    public RtspDescribeProbe(CameraNetworkPolicy rules, Limits limits) {
        this(rules, limits, InetAddress::getAllByName);
    }

    /** Narrow DNS hook for deterministic cancellation fixtures, not a protocol registry. */
    RtspDescribeProbe(CameraNetworkPolicy rules, Limits limits, Resolver resolver) {
        this.rules = java.util.Objects.requireNonNull(rules);
        this.limits = java.util.Objects.requireNonNull(limits);
        this.resolver = java.util.Objects.requireNonNull(resolver);
        slots = new Semaphore(limits.concurrency(), true);
        dns =
                new ThreadPoolExecutor(
                        limits.dnsThreads(),
                        limits.dnsThreads(),
                        0,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(limits.dnsQueueCapacity()),
                        task -> {
                            var thread = new Thread(task, "camera-status-dns");
                            thread.setDaemon(true);
                            return thread;
                        },
                        new ThreadPoolExecutor.AbortPolicy());
        deadlines =
                new ScheduledThreadPoolExecutor(
                        1,
                        task -> {
                            var thread = new Thread(task, "camera-status-deadline");
                            thread.setDaemon(true);
                            return thread;
                        });
        deadlines.setRemoveOnCancelPolicy(true);
    }

    public CameraProbeResult execute(Target target, long deadlineNanos, Cancellation cancellation) {
        long started = System.nanoTime();
        java.util.Objects.requireNonNull(cancellation);
        if (cancellation.isCancelled()) return result(Outcome.CANCELLED, "CANCELLED", 0, started);
        if (!cancellation.claimed.compareAndSet(false, true))
            return result(Outcome.NOT_EXECUTED, "CANCELLATION_IN_USE", 0, started);
        var execution = new Execution(cancellation, deadlineNanos);
        synchronized (lifecycle) {
            if (closed.get()) return result(Outcome.NOT_EXECUTED, "PROBE_CLOSED", 0, started);
            if (!slots.tryAcquire()) return result(Outcome.NOT_EXECUTED, "PROBE_BUSY", 0, started);
            cancellation.resourcesStopped = new CompletableFuture<>();
            active.add(execution);
        }
        java.util.concurrent.ScheduledFuture<?> timeout = null;
        Resolution resolution = null;
        Socket socket = null;
        String endpoint = null;
        int status = 0;
        try {
            execution.check();
            if (deadlineNanos - started > TimeUnit.MINUTES.toNanos(5))
                throw new Failure(Outcome.NOT_EXECUTED, "INVALID_DEADLINE");
            String host = validate(target);
            timeout =
                    deadlines.schedule(
                            cancellation::timeout,
                            Math.max(0, deadlineNanos - System.nanoTime()),
                            TimeUnit.NANOSECONDS);
            authorize(target, execution);
            execution.references.incrementAndGet();
            resolution = new Resolution(host, execution);
            try {
                dns.execute(resolution);
            } catch (RejectedExecutionException ex) {
                resolution.finish();
                throw new Failure(Outcome.NOT_EXECUTED, "DNS_BUSY");
            }
            InetAddress[] addresses = awaitDns(resolution, execution);
            if (addresses == null || addresses.length == 0)
                throw new Failure(Outcome.FAILED, "DNS_UNAVAILABLE");
            if (addresses.length > limits.maxDnsAddresses())
                throw new Failure(Outcome.NOT_EXECUTED, "NETWORK_BLOCKED");
            for (var address : addresses) {
                if (address == null) throw new Failure(Outcome.FAILED, "DNS_UNAVAILABLE");
                allowed(address.getHostAddress(), target.networkPolicyKey());
            }
            execution.check();
            int port = target.uri().getPort() < 0 ? 554 : target.uri().getPort();
            endpoint =
                    addresses[0].getHostAddress().toLowerCase(java.util.Locale.ROOT) + "#" + port;
            if (!endpoints.add(endpoint)) {
                endpoint = null;
                throw new Failure(Outcome.NOT_EXECUTED, "ENDPOINT_BUSY");
            }
            socket = newSocket(execution);
            String authorization = null;
            for (int sequence = 1; sequence <= 2; sequence++) {
                execution.check();
                RtspResponseParser.Response response =
                        request(
                                target,
                                socket,
                                addresses[0],
                                port,
                                sequence,
                                authorization,
                                execution);
                status = response.status();
                execution.check();
                if (status == 401 && sequence == 1) {
                    try {
                        authorization =
                                CameraRequestAuthentication.challenge(
                                        response.headers().get("www-authenticate"),
                                        "DESCRIBE",
                                        target.uri().toASCIIString(),
                                        target.username(),
                                        target.password());
                    } catch (CameraAdapterException ex) {
                        throw new Failure(
                                "UNSUPPORTED_AUTHENTICATION".equals(ex.reasonCode())
                                        ? Outcome.UNSUPPORTED
                                        : Outcome.FAILED,
                                "UNSUPPORTED_AUTHENTICATION".equals(ex.reasonCode())
                                        ? "AUTH_UNSUPPORTED"
                                        : "AUTH_REJECTED");
                    }
                    // Some cameras bind the challenge to this TCP connection. Reconnect only
                    // when the peer explicitly requires it, without adding a request or deadline.
                    String connection = response.headers().get("connection");
                    if (connection != null
                            && java.util.Arrays.stream(connection.split(","))
                                    .anyMatch(value -> value.strip().equalsIgnoreCase("close"))) {
                        cancellation.release(socket);
                        socket = newSocket(execution);
                    }
                    continue;
                }
                if (status == 401 || status == 403)
                    throw new Failure(Outcome.FAILED, "AUTH_REJECTED");
                if (status == 404) throw new Failure(Outcome.FAILED, "RTSP_PATH_NOT_FOUND");
                if (status >= 300 && status < 400)
                    throw new Failure(Outcome.FAILED, "RTSP_REDIRECT_REJECTED");
                if (status != 200) throw new Failure(Outcome.FAILED, "RTSP_REJECTED");
                if (!RtspSdpValidator.isVideoSdp(response, limits.maxLineBytes()))
                    throw new Failure(Outcome.FAILED, "SDP_INVALID");
                execution.check();
                return result(Outcome.ACCESSIBLE, "RTSP_ACCESSIBLE", status, started);
            }
            throw new Failure(Outcome.FAILED, "AUTH_REJECTED");
        } catch (Failure failure) {
            if (cancellation.isCancelled() || Thread.currentThread().isInterrupted())
                return result(Outcome.CANCELLED, "CANCELLED", status, started);
            return result(failure.outcome, failure.reason, status, started);
        } catch (SocketTimeoutException | TimeoutException ex) {
            return result(
                    cancellation.isCancelled() ? Outcome.CANCELLED : Outcome.FAILED,
                    cancellation.isCancelled() ? "CANCELLED" : "RTSP_TIMEOUT",
                    status,
                    started);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cancellation.cancel();
            return result(Outcome.CANCELLED, "CANCELLED", status, started);
        } catch (IOException ex) {
            return result(
                    cancellation.isCancelled() ? Outcome.CANCELLED : Outcome.FAILED,
                    cancellation.isCancelled()
                            ? "CANCELLED"
                            : cancellation.timedOut || System.nanoTime() - deadlineNanos >= 0
                                    ? "RTSP_TIMEOUT"
                                    : "RTSP_CONNECTION_FAILED",
                    status,
                    started);
        } catch (RejectedExecutionException ex) {
            if (cancellation.isCancelled() || Thread.currentThread().isInterrupted())
                return result(Outcome.CANCELLED, "CANCELLED", status, started);
            return result(Outcome.NOT_EXECUTED, "PROBE_CLOSED", status, started);
        } finally {
            if (socket != null) cancellation.release(socket);
            if (timeout != null) timeout.cancel(false);
            if (resolution != null && dns.remove(resolution)) resolution.finish();
            if (endpoint != null) endpoints.remove(endpoint);
            execution.release();
        }
    }

    private String validate(Target target) {
        if (target == null
                || target.uri() == null
                || !"rtsp".equalsIgnoreCase(target.uri().getScheme())
                || target.uri().getHost() == null
                || target.uri().getRawUserInfo() != null
                || target.uri().getRawFragment() != null
                || target.uri().getRawPath() == null
                || !target.uri().getRawPath().startsWith("/")
                || target.uri().toASCIIString().length() + 32 > limits.maxLineBytes()
                || target.uri().toString().codePoints().anyMatch(Character::isISOControl)
                || (target.username() == null) != (target.password() == null)
                || invalidSecret(target.username(), 128)
                || invalidSecret(target.password(), 512))
            throw new Failure(Outcome.NOT_EXECUTED, "INVALID_TARGET");
        int port = target.uri().getPort() < 0 ? 554 : target.uri().getPort();
        if (port < 1 || port > 65535) throw new Failure(Outcome.NOT_EXECUTED, "INVALID_TARGET");
        String host = target.uri().getHost().replace("[", "").replace("]", "");
        allowed(host, target.networkPolicyKey());
        return host;
    }

    private static boolean invalidSecret(String value, int maximum) {
        return value != null
                && (value.codePointCount(0, value.length()) > maximum
                        || value.codePoints().anyMatch(Character::isISOControl));
    }

    private void allowed(String host, String policy) {
        try {
            rules.host(host, policy);
        } catch (RuntimeException ex) {
            throw new Failure(Outcome.NOT_EXECUTED, "NETWORK_BLOCKED");
        }
    }

    private InetAddress[] awaitDns(Resolution resolution, Execution execution)
            throws InterruptedException, TimeoutException {
        while (true) {
            execution.check();
            long remaining = execution.deadline - System.nanoTime();
            try {
                return resolution.addresses.get(
                        Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)),
                        TimeUnit.NANOSECONDS);
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof Failure failure) throw failure;
                throw new Failure(Outcome.FAILED, "DNS_UNAVAILABLE");
            } catch (TimeoutException ex) {
                if (System.nanoTime() - execution.deadline >= 0) throw ex;
            }
        }
    }

    private static Socket newSocket(Execution execution) {
        var socket = new Socket();
        if (!execution.cancellation.register(socket)) {
            execution.check();
            throw new Failure(Outcome.NOT_EXECUTED, "CANCELLATION_IN_USE");
        }
        return socket;
    }

    private RtspResponseParser.Response request(
            Target target,
            Socket socket,
            InetAddress address,
            int port,
            int sequence,
            String authorization,
            Execution execution)
            throws IOException {
        authorize(target, execution);
        if (!socket.isConnected())
            socket.connect(new InetSocketAddress(address, port), remainingMillis(execution));
        socket.setSoTimeout(remainingMillis(execution));
        var value =
                "DESCRIBE "
                        + target.uri().toASCIIString()
                        + " RTSP/1.0\r\nCSeq: "
                        + sequence
                        + "\r\nAccept: application/sdp\r\n"
                        + (authorization == null ? "" : "Authorization: " + authorization + "\r\n")
                        + "\r\n";
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limits.maxHeaderBytes())
            throw new Failure(Outcome.NOT_EXECUTED, "REQUEST_LIMIT");
        execution.check();
        socket.getOutputStream().write(bytes);
        socket.getOutputStream().flush();
        execution.check();
        return RtspResponseParser.read(socket.getInputStream(), sequence, limits);
    }

    private static void authorize(Target target, Execution execution) {
        execution.check();
        try {
            target.authorizationCheck().run();
        } catch (CameraAdapterException ex) {
            throw new Failure(Outcome.NOT_EXECUTED, authorizationReason(ex));
        } catch (RuntimeException ex) {
            throw new Failure(Outcome.NOT_EXECUTED, "AUTHORIZATION_UNAVAILABLE");
        }
        execution.check();
    }

    public static String authorizationReason(CameraAdapterException exception) {
        return switch (exception.reasonCode() == null ? "" : exception.reasonCode()) {
            case "ACTOR_REVOKED",
                    "CONFIGURATION_CHANGED",
                    "CONFIGURATION_UNAVAILABLE",
                    "TARGET_DELETED",
                    "CHECK_INTERRUPTED",
                    "CHECK_NO_LONGER_ACTIVE",
                    "CHECK_EXPIRED",
                    "SESSION_STORE_UNAVAILABLE" ->
                    exception.reasonCode();
            default -> "AUTHORIZATION_UNAVAILABLE";
        };
    }

    private int remainingMillis(Execution execution) {
        execution.check();
        long millis = TimeUnit.NANOSECONDS.toMillis(execution.deadline - System.nanoTime());
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, millis));
    }

    private static CameraProbeResult result(
            Outcome outcome, String reason, int status, long started) {
        return new CameraProbeResult(
                outcome,
                reason,
                status,
                Math.max(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)),
                null);
    }

    @Override
    public void close() {
        synchronized (lifecycle) {
            if (!closed.compareAndSet(false, true)) return;
            active.forEach(execution -> execution.cancellation.cancel());
        }
        for (Runnable queued : dns.shutdownNow()) ((Resolution) queued).finish();
        deadlines.shutdownNow();
    }

    /**
     * False means a resolver/active check is still running; close cannot interrupt system DNS
     * reliably.
     */
    public boolean awaitStopped(Duration timeout) throws InterruptedException {
        java.util.Objects.requireNonNull(timeout);
        if (timeout.isNegative() || timeout.compareTo(Duration.ofMinutes(1)) > 0)
            throw new IllegalArgumentException("Invalid stop timeout");
        long until = System.nanoTime() + timeout.toNanos();
        if (!dns.awaitTermination(timeout.toNanos(), TimeUnit.NANOSECONDS)) return false;
        return deadlines.awaitTermination(
                        Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS)
                && active.isEmpty();
    }

    private final class Execution {
        final Cancellation cancellation;
        final long deadline;
        final AtomicInteger references = new AtomicInteger(1);

        Execution(Cancellation cancellation, long deadline) {
            this.cancellation = cancellation;
            this.deadline = deadline;
        }

        void check() {
            if (cancellation.isCancelled() || Thread.currentThread().isInterrupted())
                throw new Failure(Outcome.CANCELLED, "CANCELLED");
            if (closed.get()) throw new Failure(Outcome.CANCELLED, "CANCELLED");
            if (cancellation.timedOut || System.nanoTime() - deadline >= 0)
                throw new Failure(Outcome.FAILED, "RTSP_TIMEOUT");
        }

        void release() {
            if (references.decrementAndGet() == 0) {
                active.remove(this);
                slots.release();
                cancellation.resourcesStopped.complete(null);
            }
        }
    }

    private final class Resolution implements Runnable {
        final String host;
        final Execution execution;
        final CompletableFuture<InetAddress[]> addresses = new CompletableFuture<>();
        final AtomicBoolean finished = new AtomicBoolean();

        Resolution(String host, Execution execution) {
            this.host = host;
            this.execution = execution;
        }

        @Override
        public void run() {
            try {
                execution.check();
                addresses.complete(resolver.resolve(host));
            } catch (Exception ex) {
                addresses.completeExceptionally(ex);
            } finally {
                finish();
            }
        }

        void finish() {
            if (finished.compareAndSet(false, true)) execution.release();
        }
    }

    static final class Failure extends RuntimeException {
        final Outcome outcome;
        final String reason;

        Failure(Outcome outcome, String reason) {
            super(reason);
            this.outcome = outcome;
            this.reason = reason;
        }
    }
}
