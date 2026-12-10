package io.lettuce.core.observability;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

import javax.net.ssl.SSLException;

import io.lettuce.core.ConnectionState;
import io.lettuce.core.Delegating;
import io.lettuce.core.LettuceVersion;
import io.lettuce.core.RedisChannelHandler;
import io.lettuce.core.RedisChannelWriter;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisConnectionStateListener;
import io.lettuce.core.Subscription;
import io.lettuce.core.cluster.event.AskRedirectionEvent;
import io.lettuce.core.cluster.event.MovedRedirectionEvent;
import io.lettuce.core.cluster.event.RedirectionEventSupport;
import io.lettuce.core.event.Event;
import io.lettuce.core.event.EventBus;
import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.lettuce.core.internal.LettuceAssert;
import io.lettuce.core.protocol.DefaultEndpoint;
import io.lettuce.core.resource.ClientResources;

/**
 * The metrics core: all Redis-specific metric logic, written once for every backend - instrument definitions, attribute names
 * and values, error classification. It is fed by:
 * <ul>
 * <li>{@link ObservationContext}: one per command, as a {@link CommandListener} fed by {@link ObservedCommand}, for
 * {@code db.client.operation.duration} and {@code redis.client.errors}.</li>
 * <li>{@link EventBus}: MOVED and ASK redirections, for {@code redis.client.errors} with {@code internal=true}.</li>
 * <li>The client's channel group, for {@code db.client.connection.count}.</li>
 * <li>{@link RedisConnectionStateListener} events, reading the connection's {@link ConnectionObservation}, for
 * {@code db.client.connection.create_time} and {@code redis.client.connection.closed}.</li>
 * <li>The client's open connections, read at collection time, for {@code db.client.connection.pending_requests}.</li>
 * </ul>
 * A {@link MeterBackend} only forwards the results to its library.
 * <p>
 * PoC of the target architecture.
 */
public final class RedisClientMetrics implements CommandListener {

    /**
     * Command duration as the application sees it, from dispatch to completion, in seconds. PoC buckets: 10 values, not the
     * HLD's full list.
     */
    public static final InstrumentSpec OPERATION_DURATION = InstrumentSpec.histogram("db.client.operation.duration", "s",
            "Duration of database client operations.", 0.0001, 0.0005, 0.001, 0.005, 0.01, 0.05, 0.1, 0.5, 1, 2.5);

    /**
     * All errors, those returned to the application and those Lettuce handled itself.
     */
    public static final InstrumentSpec ERRORS = InstrumentSpec.counter("redis.client.errors", "{error}",
            "Number of errors, returned to the application or handled by the client.");

    /**
     * Number of open connections, read from the client's state at collection time. The HLD's idle/used split does not fit a
     * shared (multiplexed) connection, so the PoC reports open connections without a state attribute.
     */
    public static final InstrumentSpec CONNECTION_COUNT = InstrumentSpec.observed("db.client.connection.count", "{connection}",
            "Number of connections that are currently open.");

    /**
     * Time to create a connection, from the start of the connect to the end of the handshake, in seconds. Initial connects and
     * reconnects. PoC buckets.
     */
    public static final InstrumentSpec CONNECTION_CREATE_TIME = InstrumentSpec.histogram("db.client.connection.create_time",
            "s", "Time it took to create a new connection.", 0.0001, 0.0005, 0.001, 0.005, 0.01, 0.05, 0.1, 0.5, 1, 5, 10);

    /**
     * Closed connections (TCP sockets), with the reason.
     */
    public static final InstrumentSpec CONNECTION_CLOSED = InstrumentSpec.counter("redis.client.connection.closed",
            "{connection}", "Number of closed connections.");

    /**
     * Commands handed to the channel and not yet written, read at collection time. PoC: commands buffered while disconnected
     * and commands waiting for their reply are not included.
     */
    public static final InstrumentSpec PENDING_REQUESTS = InstrumentSpec.observed("db.client.connection.pending_requests",
            "{request}", "Number of pending requests on open connections.");

    private final TelemetryAttributes common;

    private final MeterBackend backend;

    private final MeterBackend.DoubleHistogram operationDuration;

    private final MeterBackend.LongCounter errors;

    private final MeterBackend.DoubleHistogram connectionCreateTime;

    private final MeterBackend.LongCounter connectionsClosed;

    private final Set<EventBus> subscribedBuses = Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * Create the metrics for {@code backend}.
     *
     * @param backend the metrics library adapter.
     * @return the metrics.
     */
    public static RedisClientMetrics create(MeterBackend backend) {
        return create(backend, TelemetryAttributes.empty());
    }

    /**
     * Create the metrics for {@code backend}, adding {@code customAttributes} to every measurement.
     *
     * @param backend the metrics library adapter.
     * @param customAttributes attributes added to every measurement, for example to tell clients apart.
     * @return the metrics.
     */
    public static RedisClientMetrics create(MeterBackend backend, TelemetryAttributes customAttributes) {

        LettuceAssert.notNull(backend, "MeterBackend must not be null");
        LettuceAssert.notNull(customAttributes, "TelemetryAttributes must not be null");

        return new RedisClientMetrics(backend, customAttributes);
    }

    RedisClientMetrics(MeterBackend backend, TelemetryAttributes customAttributes) {

        this.backend = backend;
        this.common = TelemetryAttributes.empty().and("db.system.name", "redis")
                .and("redis.client.library", "lettuce:" + LettuceVersion.getVersion()).and(customAttributes);
        this.operationDuration = backend.histogram(OPERATION_DURATION);
        this.errors = backend.counter(ERRORS);
        this.connectionCreateTime = backend.histogram(CONNECTION_CREATE_TIME);
        this.connectionsClosed = backend.counter(CONNECTION_CLOSED);
    }

    /**
     * Return the metrics of {@code resources}, or {@code null} if none is configured. Tolerates a {@link ClientResources} that
     * returns {@code null}, such as a mock.
     *
     * @param resources the client resources.
     * @return the metrics, or {@code null}.
     */
    public static RedisClientMetrics of(ClientResources resources) {

        return resources.metrics();
    }

    /**
     * Record one completed command: {@code db.client.operation.duration}, and {@code redis.client.errors} on error.
     *
     * @param observation the observation of the command.
     * @param error the error, or {@code null} on success.
     */
    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        record(event.getObservationContext(), null);
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        record(event.getObservationContext(), event.getCause());
    }

    private void record(ObservationContext observation, Throwable error) {

        // only the per-command events from ObservedCommand carry an observation context; a listener added to a client is
        // ignored
        if (observation == null) {
            return;
        }

        double seconds = (System.nanoTime() - observation.getStartNanos()) / 1_000_000_000d;
        TelemetryAttributes attributes = common.and(server(observation.getRemoteAddress())).and("db.operation.name",
                observation.getCommand().getType().toString());

        if (error == null) {
            operationDuration.record(seconds, attributes);
            return;
        }

        TelemetryAttributes withError = withError(attributes, unwrap(error));
        operationDuration.record(seconds, withError);
        errors.add(1, withError.and("redis.client.errors.internal", "false"));
    }

    /**
     * The address of the server that answered, from the connection the command was last written to. {@code db.namespace} is not
     * known at this point (PoC gap).
     */
    static TelemetryAttributes server(SocketAddress remote) {

        if (remote instanceof InetSocketAddress) {
            InetSocketAddress inet = (InetSocketAddress) remote;
            return TelemetryAttributes.empty().and("server.address", inet.getHostString()).and("server.port", inet.getPort());
        }

        return remote == null ? TelemetryAttributes.empty()
                : TelemetryAttributes.empty().and("server.address", remote.toString());
    }

    /**
     * Subscribe to {@code eventBus} for client-handled errors. Subscribing twice to the same bus is a no-op, because
     * {@link ClientResources#mutate()} shares the bus between resources.
     *
     * @param eventBus the event bus.
     * @return the subscription, or {@code null} if already subscribed.
     */
    public Subscription subscribeTo(EventBus eventBus) {

        synchronized (subscribedBuses) {
            if (!subscribedBuses.add(eventBus)) {
                return null;
            }
        }

        return eventBus.subscribe(RedirectionEventSupport.class, this::onRedirection);
    }

    /**
     * Report the number of open connections of one client. The value is read each time metrics are collected, so it cannot
     * drift the way counting connect and close events can.
     *
     * @param poolName the {@code db.client.connection.pool.name} value.
     * @param openConnections read at collection time.
     * @return the registration; close it when the client shuts down.
     */
    public MeterBackend.Registration observeConnections(String poolName, LongSupplier openConnections) {
        return backend.observe(CONNECTION_COUNT, common.and("db.client.connection.pool.name", poolName), openConnections);
    }

    /**
     * A {@link RedisConnectionStateListener} for one client: on each event it reads the connection's
     * {@link ConnectionObservation}, the same record any other listener sees.
     *
     * @param poolName the {@code db.client.connection.pool.name} value.
     * @return the listener, to add to the client.
     */
    public RedisConnectionStateListener connectionListener(String poolName) {

        TelemetryAttributes pool = common.and("db.client.connection.pool.name", poolName);

        return new RedisConnectionStateListener() {

            @Override
            public void onRedisConnected(RedisChannelHandler<?, ?> connection, SocketAddress socketAddress) {

                ConnectionObservation observation = observation(connection);
                long nanos = observation != null ? observation.getLastConnectDurationNanos() : -1;
                if (nanos >= 0) {
                    connectionCreateTime.record(nanos / 1_000_000_000d, pool);
                }
            }

            @Override
            public void onRedisDisconnected(RedisChannelHandler<?, ?> connection) {

                ConnectionObservation observation = observation(connection);
                if (observation == null) {
                    return;
                }
                TelemetryAttributes attributes = pool.and("redis.client.connection.close.reason",
                        observation.getLastCloseReason());
                Throwable error = observation.getLastCloseError();

                connectionsClosed.add(1, error != null ? withError(attributes, unwrap(error)) : attributes);
            }

        };
    }

    /**
     * Report the pending requests of one client, read from its open connections' endpoints each time metrics are collected. A
     * closed connection is no longer open, so it cannot stay counted.
     *
     * @param poolName the {@code db.client.connection.pool.name} value.
     * @param openConnections the client's open connections, read at collection time.
     * @return the registration; close it when the client shuts down.
     */
    public MeterBackend.Registration observePendingRequests(String poolName,
            Supplier<? extends Collection<? extends RedisChannelHandler<?, ?>>> openConnections) {

        return backend.observe(PENDING_REQUESTS, common.and("db.client.connection.pool.name", poolName), () -> {
            long count = 0;
            for (RedisChannelHandler<?, ?> connection : openConnections.get()) {
                DefaultEndpoint endpoint = find(connection.getChannelWriter(), DefaultEndpoint.class);
                if (endpoint != null) {
                    count += endpoint.getQueueSize();
                }
            }
            return count;
        });
    }

    /**
     * The connection's telemetry record, held by its {@link ConnectionState}; {@code null} if it has none.
     */
    static ConnectionObservation observation(RedisChannelHandler<?, ?> connection) {

        ConnectionState state = connection.getConnectionState();
        return state != null ? state.getObservation() : null;
    }

    /**
     * Find a writer of {@code type} in a chain of {@link Delegating} writers.
     */
    static <T> T find(RedisChannelWriter writer, Class<T> type) {

        Object current = writer;
        while (current != null) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            current = current instanceof Delegating ? ((Delegating<?>) current).getDelegate() : null;
        }
        return null;
    }

    private void onRedirection(Event event) {

        RedirectionEventSupport redirection = (RedirectionEventSupport) event;
        String type = event instanceof MovedRedirectionEvent ? "MOVED" : event instanceof AskRedirectionEvent ? "ASK" : null;

        errors.add(1,
                common.and("db.operation.name", redirection.getCommand()).and("error.type", type)
                        .and("db.response.status_code", type).and("redis.client.errors.category", "server")
                        .and("redis.client.errors.internal", "true"));
    }

    /**
     * The error attributes ({@code error.type}, {@code db.response.status_code}, {@code redis.client.errors.category}) for
     * {@code error}, the same for spans and metrics.
     *
     * @param error the error.
     * @return the attributes.
     */
    public static TelemetryAttributes errorAttributes(Throwable error) {
        return withError(TelemetryAttributes.empty(), unwrap(error));
    }

    static TelemetryAttributes withError(TelemetryAttributes attributes, Throwable error) {

        String statusCode = statusCode(error);
        String category = category(error, statusCode);

        return attributes.and("db.response.status_code", statusCode)
                .and("error.type", statusCode != null ? statusCode : error.getClass().getName())
                .and("redis.client.errors.category", category);
    }

    /**
     * The server error prefix, taken from the error reply only. Client-side errors have no status code.
     */
    static String statusCode(Throwable error) {

        if (!(error instanceof RedisCommandExecutionException) || error.getMessage() == null) {
            return null;
        }

        String message = error.getMessage();
        int space = message.indexOf(' ');
        String prefix = space < 0 ? message : message.substring(0, space);

        for (int i = 0; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            if (!(Character.isUpperCase(c) || c == '_' || c == '-')) {
                return null;
            }
        }

        return prefix.isEmpty() ? null : prefix;
    }

    /**
     * The HLD error category, decided by exception type and status code, never by free message text.
     */
    static String category(Throwable error, String statusCode) {

        if ("NOAUTH".equals(statusCode) || "WRONGPASS".equals(statusCode) || "NOPERM".equals(statusCode)) {
            return "auth";
        }

        if (error instanceof RedisCommandExecutionException) {
            return "server";
        }

        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof SSLException) {
                return "tls";
            }
        }

        if (error instanceof RedisConnectionException || error instanceof RedisCommandTimeoutException
                || error instanceof IOException) {
            return "network";
        }

        return "other";
    }

    private static Throwable unwrap(Throwable error) {

        Throwable t = error;
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

}
