package io.lettuce.core.observability;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.ConnectionState;
import io.lettuce.core.RedisChannelHandler;
import io.lettuce.core.RedisConnectionStateListener;
import io.lettuce.core.observability.micrometer.MicrometerMeterBackend;
import io.lettuce.core.protocol.DefaultEndpoint;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * PoC: the connection's telemetry facts, held by its {@link ConnectionState}, and the metrics that read them.
 */
@Tag(UNIT_TEST)
class ConnectionObservationPocUnitTests {

    private static final SocketAddress SERVER = InetSocketAddress.createUnresolved("redis-1", 6379);

    @Test
    void connectionStateHoldsOneRecordForTheWholeConnection() {

        ConnectionState state = new ConnectionState();

        assertThat(state.getObservation()).isNotNull().isSameAs(state.getObservation());
    }

    @Test
    void recordsConnectDuration() {

        ConnectionObservation observation = new ConnectionObservation();
        assertThat(observation.getLastConnectDurationNanos()).isEqualTo(-1);

        observation.connected(); // no start recorded: unknown
        assertThat(observation.getLastConnectDurationNanos()).isEqualTo(-1);

        observation.connectStarted();
        observation.connected();
        assertThat(observation.getLastConnectDurationNanos()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void decidesTheCloseReason() {

        ConnectionObservation observation = new ConnectionObservation();

        observation.connected();
        observation.disconnected(false);
        assertThat(observation.getLastCloseReason()).isEqualTo(ConnectionObservation.SERVER_CLOSE);

        observation.connected();
        IOException reset = new IOException("Connection reset by peer");
        observation.error(reset);
        observation.disconnected(false);
        assertThat(observation.getLastCloseReason()).isEqualTo(ConnectionObservation.ERROR);
        assertThat(observation.getLastCloseError()).isSameAs(reset);

        observation.connected();
        observation.error(reset);
        observation.disconnected(true);
        assertThat(observation.getLastCloseReason()).isEqualTo(ConnectionObservation.APPLICATION_CLOSE);
        assertThat(observation.getLastCloseError()).isNull();
    }

    @Test
    void anErrorBeforeAReconnectDoesNotLeakIntoTheNextClose() {

        ConnectionObservation observation = new ConnectionObservation();

        observation.error(new IOException("boom"));
        observation.connected();
        observation.disconnected(false);

        assertThat(observation.getLastCloseReason()).isEqualTo(ConnectionObservation.SERVER_CLOSE);
    }

    @Test
    void metricsReadTheSameRecordAsAnyListener() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));
        RedisConnectionStateListener listener = metrics.connectionListener("client-1");

        ConnectionState state = new ConnectionState();
        RedisChannelHandler<?, ?> connection = mock(RedisChannelHandler.class);
        when(connection.getConnectionState()).thenReturn(state);
        ConnectionObservation observation = connection.getConnectionState().getObservation();

        // connected: create time comes from the record
        observation.connectStarted();
        observation.connected();
        listener.onRedisConnected(connection, SERVER);

        assertThat(registry.get("db.client.connection.create_time").tag("db.client.connection.pool.name", "client-1").timer()
                .count()).isEqualTo(1);

        // closed after an error: reason and error attributes come from the record
        observation.error(new IOException("Connection reset by peer"));
        observation.disconnected(false);
        listener.onRedisDisconnected(connection);

        assertThat(registry.get("redis.client.connection.closed").tag("redis.client.connection.close.reason", "error")
                .tag("redis.client.errors.category", "network").tag("error.type", IOException.class.getName()).counter()
                .count()).isEqualTo(1);

        // closed by the application
        observation.connected();
        observation.disconnected(true);
        listener.onRedisDisconnected(connection);

        assertThat(registry.get("redis.client.connection.closed")
                .tag("redis.client.connection.close.reason", "application_close").counter().count()).isEqualTo(1);
    }

    @Test
    void connectionWithoutStateIsIgnored() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisConnectionStateListener listener = RedisClientMetrics.create(MicrometerMeterBackend.create(registry))
                .connectionListener("client-1");
        RedisChannelHandler<?, ?> connection = mock(RedisChannelHandler.class);

        listener.onRedisConnected(connection, SERVER);
        listener.onRedisDisconnected(connection);

        assertThat(registry.find("redis.client.connection.closed").counter()).isNull();
    }

    @Test
    void pendingRequestsAreReadFromTheEndpointsOfOpenConnections() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        RedisChannelHandler<?, ?> closing = connection(3);
        List<RedisChannelHandler<?, ?>> open = new ArrayList<>(Arrays.asList(closing, connection(2)));
        metrics.observePendingRequests("client-1", () -> open);

        assertThat(pending(registry)).isEqualTo(5);

        open.remove(closing);
        assertThat(pending(registry)).isEqualTo(2);
    }

    private static double pending(SimpleMeterRegistry registry) {
        return registry.get("db.client.connection.pending_requests").tag("db.client.connection.pool.name", "client-1").gauge()
                .value();
    }

    private static RedisChannelHandler<?, ?> connection(int queued) {

        DefaultEndpoint endpoint = mock(DefaultEndpoint.class);
        when(endpoint.getQueueSize()).thenReturn(queued);

        RedisChannelHandler<?, ?> connection = mock(RedisChannelHandler.class);
        when(connection.getChannelWriter()).thenReturn(endpoint);
        return connection;
    }

}
