package io.lettuce.core.observability;

/**
 * The telemetry facts of one connection that no other component keeps: how long the last connect took, and why the last channel
 * closed. The connection counterpart of {@link ObservationContext}, which exists once per command.
 * <p>
 * Held by the connection's {@code ConnectionState} ({@code connection.getConnectionState().getObservation()}), next to the
 * connection's identity (database, handshake response, client name), for the whole life of the connection, across reconnects.
 * The existing hooks record the facts before they notify {@code RedisConnectionStateListener}s, so every listener - Lettuce's
 * metrics or the application's own - reads the same facts.
 * <p>
 * Writers run on the I/O thread or the reconnect executor; readers on any thread.
 * <p>
 * PoC; part of the internal API.
 */
public final class ConnectionObservation {

    /**
     * {@code redis.client.connection.close.reason}: the application closed the connection.
     */
    public static final String APPLICATION_CLOSE = "application_close";

    /**
     * {@code redis.client.connection.close.reason}: the channel failed with an error before it closed.
     */
    public static final String ERROR = "error";

    /**
     * {@code redis.client.connection.close.reason}: the channel closed without an error the client saw (server or network).
     */
    public static final String SERVER_CLOSE = "server_close";

    private volatile long connectStartNanos;

    private volatile long lastConnectDurationNanos = -1;

    private volatile Throwable lastError;

    private volatile String lastCloseReason;

    private volatile Throwable lastCloseError;

    // recorded by the existing hooks

    /**
     * A connect started: the initial connect, or a reconnect attempt.
     */
    public void connectStarted() {
        this.connectStartNanos = System.nanoTime();
    }

    /**
     * The channel is ready for commands: TCP, TLS and the handshake are done.
     */
    public void connected() {

        long start = connectStartNanos;
        this.lastConnectDurationNanos = start != 0 ? System.nanoTime() - start : -1;
        this.connectStartNanos = 0;
        this.lastError = null;
    }

    /**
     * The channel reported an error.
     *
     * @param error the error.
     */
    public void error(Throwable error) {
        this.lastError = error;
    }

    /**
     * The channel closed. Decides the close reason from what was recorded before.
     *
     * @param closedByApplication {@code true} if the application closed the connection.
     */
    public void disconnected(boolean closedByApplication) {

        Throwable error = lastError;
        this.lastCloseError = closedByApplication ? null : error;
        this.lastCloseReason = closedByApplication ? APPLICATION_CLOSE : error != null ? ERROR : SERVER_CLOSE;
        this.lastError = null;
    }

    // read by listeners and metrics

    /**
     * @return how long the last successful connect took, in nanoseconds, or {@code -1} if unknown.
     */
    public long getLastConnectDurationNanos() {
        return lastConnectDurationNanos;
    }

    /**
     * @return why the last channel closed ({@link #APPLICATION_CLOSE}, {@link #ERROR}, {@link #SERVER_CLOSE}), or {@code null}
     *         if none closed yet.
     */
    public String getLastCloseReason() {
        return lastCloseReason;
    }

    /**
     * @return the error that preceded the last close, if the reason is {@link #ERROR}; otherwise {@code null}.
     */
    public Throwable getLastCloseError() {
        return lastCloseError;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [lastConnectDurationNanos=" + lastConnectDurationNanos + ", lastCloseReason="
                + lastCloseReason + "]";
    }

}
