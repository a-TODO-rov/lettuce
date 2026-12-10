package io.lettuce.core.observability;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import io.lettuce.core.CommandListenerWriter;
import io.lettuce.core.RedisChannelWriter;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.cluster.event.MovedRedirectionEvent;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.event.command.CommandBaseEvent;
import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.lettuce.core.event.command.CommandWrittenEvent;
import io.lettuce.core.metrics.CommandLatencyRecorder;
import io.lettuce.core.observability.micrometer.MicrometerMeterBackend;
import io.lettuce.core.observability.otel.OpenTelemetryMeterBackend;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.core.tracing.BraveTracing;
import io.lettuce.core.tracing.Tracing;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;

/**
 * PoC of the target architecture: one {@link ObservationContext} per command, delivered as {@link CommandListener} events to
 * the metrics core, the existing {@link io.lettuce.core.tracing.Tracing} SPI and custom listeners. Redirects come from the
 * existing {@code MovedRedirectionEvent} on the EventBus, and the connection count reads the client's existing channel group.
 * Metric scenarios run against Micrometer and OpenTelemetry.
 */
@Tag(UNIT_TEST)
class ObservabilityPocUnitTests {

    private static final InetSocketAddress LOCAL = new InetSocketAddress(InetAddress.getLoopbackAddress(), 50000);

    private static final InetSocketAddress REMOTE = new InetSocketAddress(InetAddress.getLoopbackAddress(), 6380);

    // ---- Command duration, from the per-command observation ---------------------------------------------------------

    @Test
    void micrometerRecordsOperationDuration() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        RedisCommand<String, String, ?> sent = sent(metrics, CommandType.GET);
        assertThat(registry.find("db.client.operation.duration").timer()).isNull(); // still in flight
        sent.complete();

        Timer timer = registry.find("db.client.operation.duration").tag("db.operation.name", "GET")
                .tag("db.system.name", "redis").tag("server.address", "localhost").tag("server.port", "6380").timer();

        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    void micrometerBucketsSubSecondDurations() {

        // Found against real Redis: a DistributionSummary rounds each value up to a whole number, so 3 ms landed in the 1 s
        // bucket. The Timer keeps sub-second durations in the right bucket.
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerMeterBackend.create(registry).histogram(RedisClientMetrics.OPERATION_DURATION).record(0.003,
                TelemetryAttributes.empty());

        CountAtBucket[] buckets = registry.find("db.client.operation.duration").timer().takeSnapshot().histogramCounts();

        assertThat(bucket(buckets, 0.001)).isZero();
        assertThat(bucket(buckets, 0.005)).isEqualTo(1);
    }

    @Test
    void openTelemetryRecordsOperationDuration() {

        InMemoryMetricReader reader = InMemoryMetricReader.create();
        RedisClientMetrics metrics = RedisClientMetrics.create(OpenTelemetryMeterBackend.create(openTelemetry(reader)));

        sent(metrics, CommandType.GET).complete();

        MetricData metric = find(reader.collectAllMetrics(), "db.client.operation.duration");
        HistogramPointData point = metric.getHistogramData().getPoints().iterator().next();

        assertThat(metric.getUnit()).isEqualTo("s");
        assertThat(point.getCount()).isEqualTo(1);
        assertThat(point.getBoundaries()).isEqualTo(RedisClientMetrics.OPERATION_DURATION.getBuckets());
        assertThat(point.getAttributes().get(AttributeKey.stringKey("db.operation.name"))).isEqualTo("GET");
        // typed attribute: the port stays a number
        assertThat(point.getAttributes().get(AttributeKey.longKey("server.port"))).isEqualTo(6380L);
    }

    // ---- Server error: duration with error attributes + error counter ----------------------------------------------

    @Test
    void micrometerRecordsServerError() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        sent(metrics, CommandType.LPUSH)
                .completeExceptionally(new RedisCommandExecutionException("WRONGTYPE Operation against a key"));

        assertThat(registry.find("db.client.operation.duration").tag("error.type", "WRONGTYPE")
                .tag("db.response.status_code", "WRONGTYPE").tag("redis.client.errors.category", "server").timer()).isNotNull();
        assertThat(registry.find("redis.client.errors").tag("error.type", "WRONGTYPE")
                .tag("redis.client.errors.internal", "false").counter().count()).isEqualTo(1);
    }

    @Test
    void openTelemetryRecordsServerError() {

        InMemoryMetricReader reader = InMemoryMetricReader.create();
        RedisClientMetrics metrics = RedisClientMetrics.create(OpenTelemetryMeterBackend.create(openTelemetry(reader)));

        sent(metrics, CommandType.LPUSH)
                .completeExceptionally(new RedisCommandExecutionException("WRONGTYPE Operation against a key"));

        Collection<MetricData> collected = reader.collectAllMetrics();
        HistogramPointData duration = find(collected, "db.client.operation.duration").getHistogramData().getPoints().iterator()
                .next();

        assertThat(duration.getAttributes().get(AttributeKey.stringKey("error.type"))).isEqualTo("WRONGTYPE");
        assertThat(find(collected, "redis.client.errors").getLongSumData().getPoints().iterator().next().getValue())
                .isEqualTo(1);
    }

    // ---- Client-handled errors, from the existing redirect events on the EventBus ----------------------------------

    @Test
    void redirectFromEventBusCountsAsInternalError() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClientResources resources = DefaultClientResources.builder().metrics(MicrometerMeterBackend.create(registry)).build();

        resources.eventBus().publish(new MovedRedirectionEvent("GET", "key", 42, "MOVED 42 127.0.0.1:7380"));

        await().untilAsserted(() -> assertThat(registry.find("redis.client.errors").tag("error.type", "MOVED")
                .tag("redis.client.errors.internal", "true").counter()).isNotNull());

        resources.shutdown();
    }

    // ---- Connection count, read from the existing channel group at collection time ---------------------------------

    @Test
    void micrometerObservesConnections() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));
        AtomicLong open = new AtomicLong(2);

        MeterBackend.Registration registration = metrics.observeConnections("client-1", open::get);
        Gauge gauge = registry.find("db.client.connection.count").tag("db.client.connection.pool.name", "client-1").gauge();
        assertThat(gauge.value()).isEqualTo(2);

        open.set(3);
        assertThat(gauge.value()).isEqualTo(3);

        registration.close();
        assertThat(registry.find("db.client.connection.count").gauge()).isNull();
    }

    @Test
    void openTelemetryObservesConnections() {

        InMemoryMetricReader reader = InMemoryMetricReader.create();
        RedisClientMetrics metrics = RedisClientMetrics.create(OpenTelemetryMeterBackend.create(openTelemetry(reader)));
        AtomicLong open = new AtomicLong(2);

        MeterBackend.Registration registration = metrics.observeConnections("client-1", open::get);
        assertThat(connectionCount(reader)).isEqualTo(2);

        open.set(3);
        assertThat(connectionCount(reader)).isEqualTo(3);

        registration.close();
        assertThat(reader.collectAllMetrics()).noneMatch(m -> m.getName().equals("db.client.connection.count"));
    }

    @Test
    void clientReportsItsConnectionsUntilShutdown() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClientResources resources = DefaultClientResources.builder().metrics(MicrometerMeterBackend.create(registry)).build();

        RedisClient client = RedisClient.create(resources);
        Gauge gauge = registry.find("db.client.connection.count").gauge();
        assertThat(gauge).isNotNull();
        assertThat(gauge.value()).isZero();

        client.shutdown();
        assertThat(registry.find("db.client.connection.count").gauge()).isNull();

        resources.shutdown();
    }

    // ---- One observation, read by tracing and metrics ----------------------------------------------------------------

    @Test
    void errorReplyIsRecordedAsError() {

        // the real path: the server's error reply completes the command normally at the wrapper level
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        ObservedCommand<String, String, String> observed = sent(metrics, CommandType.LPUSH);
        observed.getOutput().setError("WRONGTYPE Operation against a key holding the wrong kind of value");
        observed.complete();

        assertThat(registry.find("redis.client.errors").tag("error.type", "WRONGTYPE").counter().count()).isEqualTo(1);
    }

    @Test
    void spanAndMetricComeFromTheSameObservation() {

        Queue<zipkin2.Span> spans = new LinkedBlockingQueue<>();
        brave.Tracing braveTracing = brave.Tracing.newBuilder().spanReporter(spans::add).build();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        ObservedCommand<String, String, String> observed = sent(metrics, BraveTracing.create(braveTracing), CommandType.GET);
        observed.complete();

        assertThat(spans).hasSize(1);
        assertThat(spans.peek().name()).isEqualTo("get");
        assertThat(spans.peek().remoteEndpoint().port()).isEqualTo(6380);
        assertThat(registry.find("db.client.operation.duration").tag("db.operation.name", "GET").timer().count()).isEqualTo(1);

        braveTracing.close();
    }

    @Test
    void redirectedCommandIsOneSpanAndOneMeasurement() {

        Queue<zipkin2.Span> spans = new LinkedBlockingQueue<>();
        brave.Tracing braveTracing = brave.Tracing.newBuilder().spanReporter(spans::add).build();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        ObservedCommand<String, String, String> observed = sent(metrics, BraveTracing.create(braveTracing), CommandType.GET);
        // MOVED: the cluster writer sends the same command to another node
        observed.getObservationContext().written(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7380), LOCAL);
        observed.complete();

        assertThat(observed.getObservationContext().getAttempts()).isEqualTo(2);
        assertThat(spans).hasSize(1);
        assertThat(spans.peek().annotations()).extracting(a -> a.value()).contains("redis.attempt.2");
        // one measurement, attributed to the node that answered
        assertThat(registry.find("db.client.operation.duration").timer().count()).isEqualTo(1);
        assertThat(registry.find("db.client.operation.duration").tag("server.port", "7380").timer()).isNotNull();

        braveTracing.close();
    }

    @Test
    void dispatchWrapsOnceAndOnlyWhenTracingOrMetricsAreOn() {

        RedisCommand<String, String, String> command = new AsyncCommand<>(
                new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8)));

        ClientResources off = resources(Tracing.disabled(), null);
        assertThat(ObservedCommand.listeners(off)).isNull();

        ClientResources on = resources(Tracing.disabled(),
                RedisClientMetrics.create(MicrometerMeterBackend.create(new SimpleMeterRegistry())));
        List<CommandListener> listeners = ObservedCommand.listeners(on);

        RedisCommand<String, String, String> observed = ObservedCommand.wrap(command, Tracing.disabled(), listeners);
        assertThat(observed).isInstanceOf(ObservedCommand.class);
        assertThat(ObservedCommand.wrap(observed, Tracing.disabled(), listeners)).isSameAs(observed);
    }

    @Test
    void tracingAloneTurnsObservationOn() {

        brave.Tracing braveTracing = brave.Tracing.newBuilder().build();

        List<CommandListener> listeners = ObservedCommand.listeners(resources(BraveTracing.create(braveTracing), null));

        assertThat(listeners).hasSize(1);
        assertThat(listeners.get(0)).isInstanceOf(TracingCommandListener.class);

        braveTracing.close();
    }

    // ---- The listener interface is CommandListener ---------------------------------------------------------------

    @Test
    void customCommandListenerGetsOneEventSetPerCommand() {

        List<String> events = new ArrayList<>();
        CommandListener mine = new CommandListener() {

            @Override
            public void commandStarted(CommandStartedEvent event) {
                events.add("started " + event.getCommand().getType());
            }

            @Override
            public void commandWritten(CommandWrittenEvent event) {
                events.add("written attempt " + event.getAttempt());
            }

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                events.add("succeeded, same observation: " + (event.getObservationContext() == observationOf(event)));
            }

        };

        // mechanism only: user listeners are not fed per command yet (that is the open merge decision)
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        ObservedCommand<String, String, String> observed = sent(Arrays.asList(metrics, mine), CommandType.GET);
        // MOVED: written again to another node
        observed.getObservationContext().written(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7380), LOCAL);
        observed.complete();

        assertThat(events).containsExactly("started GET", "written attempt 1", "written attempt 2",
                "succeeded, same observation: true");
        assertThat(registry.find("db.client.operation.duration").timer().count()).isEqualTo(1);
    }

    @Test
    void appSideCancelIsReportedOnceAsFailure() {

        // the bug in the previous PoC: the app cancels the AsyncCommand it holds, not the observation wrapper
        List<Throwable> failures = new ArrayList<>();
        List<String> successes = new ArrayList<>();
        CommandListener mine = new CommandListener() {

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                successes.add("succeeded");
            }

            @Override
            public void commandFailed(CommandFailedEvent event) {
                failures.add(event.getCause());
            }

        };

        AsyncCommand<String, String, String> held = new AsyncCommand<>(
                new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8)));
        ObservedCommand<String, String, String> observed = ObservedCommand.create(held, null, Collections.singletonList(mine));
        observed.getObservationContext().written(REMOTE, LOCAL);

        held.cancel(true); // future.cancel() in the application
        observed.complete(); // the reply arrives later and completes the stacked wrapper

        assertThat(failures).hasSize(1).first().isInstanceOf(CancellationException.class);
        assertThat(successes).isEmpty();
    }

    @Test
    void clientListenerGetsOneEventSetPerCommandAcrossNodes() {

        // a listener added with RedisClient.addListener; its CommandListenerWriter sits on every node connection
        List<String> events = new ArrayList<>();
        CommandListener existing = new CommandListener() {

            @Override
            public void commandStarted(CommandStartedEvent event) {
                events.add("started");
            }

            @Override
            public void commandWritten(CommandWrittenEvent event) {
                events.add("written " + event.getAttempt());
            }

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                events.add("succeeded");
            }

        };
        List<CommandListener> clientListeners = Collections.singletonList(existing);

        RedisChannelWriter node = mock(RedisChannelWriter.class);
        when(node.write(Mockito.<RedisCommand<String, String, ?>> any())).then(returnsFirstArg());
        CommandListenerWriter node1 = new CommandListenerWriter(node, clientListeners);
        CommandListenerWriter node2 = new CommandListenerWriter(node, clientListeners);

        ObservedCommand<String, String, String> observed = ObservedCommand.create(
                new AsyncCommand<>(new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8))), null,
                Collections.emptyList());

        assertThat(node1.write(observed)).isSameAs(observed); // not wrapped any more
        observed.getObservationContext().written(REMOTE, LOCAL);
        node2.write(observed); // after MOVED
        observed.getObservationContext().written(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7380), LOCAL);
        observed.complete();

        assertThat(events).containsExactly("started", "written 1", "written 2", "succeeded");
    }

    @Test
    void unobservedCommandsKeepThePerConnectionEvents() {

        List<String> events = new ArrayList<>();
        CommandListener existing = new CommandListener() {

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                events.add("succeeded, context=" + event.getObservationContext());
            }

        };

        RedisChannelWriter connection = mock(RedisChannelWriter.class);
        when(connection.write(Mockito.<RedisCommand<String, String, ?>> any())).then(returnsFirstArg());
        CommandListenerWriter writer = new CommandListenerWriter(connection, Collections.singletonList(existing));

        RedisCommand<String, String, String> plain = new AsyncCommand<>(
                new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8)));
        RedisCommand<String, String, String> sent = writer.write(plain);
        sent.complete();

        assertThat(sent).isNotSameAs(plain);
        assertThat(events).containsExactly("succeeded, context=null");
    }

    @Test
    void clientListenersAreDetectedInTheWriterChain() {

        RedisChannelWriter endpoint = mock(RedisChannelWriter.class);
        CommandListenerWriter withListeners = new CommandListenerWriter(endpoint,
                Collections.singletonList(new CommandListener() {
                }));

        assertThat(CommandListenerWriter.isPresent(withListeners)).isTrue();
        assertThat(CommandListenerWriter.isPresent(endpoint)).isFalse();
    }

    @Test
    void failingListenerDoesNotStopTheOthers() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CommandListener broken = new CommandListener() {

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                throw new IllegalStateException("broken listener");
            }

        };
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(registry));

        ObservedCommand<String, String, String> observed = sent(Arrays.asList(broken, metrics), CommandType.GET);
        observed.complete();

        assertThat(observed.isDone()).isTrue();
        assertThat(registry.find("db.client.operation.duration").timer().count()).isEqualTo(1);
    }

    @Test
    void tracingListenerComesFirstWhenTracingIsOn() {

        brave.Tracing braveTracing = brave.Tracing.newBuilder().build();
        RedisClientMetrics metrics = RedisClientMetrics.create(MicrometerMeterBackend.create(new SimpleMeterRegistry()));

        List<CommandListener> listeners = ObservedCommand.listeners(resources(BraveTracing.create(braveTracing), metrics));

        assertThat(listeners).hasSize(2);
        assertThat(listeners.get(0)).isInstanceOf(TracingCommandListener.class);
        assertThat(listeners.get(1)).isSameAs(metrics);

        braveTracing.close();
    }

    // ---- The existing CommandLatencyRecorder, fed once per command ---------------------------------------------------

    @Test
    void latencyRecorderIsFedOncePerCommandForTheNodeThatAnswered() {

        CommandLatencyRecorder recorder = mock(CommandLatencyRecorder.class);
        ObservedCommand<String, String, String> observed = sent(
                Collections.singletonList(new LatencyRecorderListener(recorder)), CommandType.GET);

        observed.getObservationContext().firstResponse(); // MOVED reply from node 1
        InetSocketAddress node2 = new InetSocketAddress(InetAddress.getLoopbackAddress(), 7380);
        observed.getObservationContext().written(node2, LOCAL); // attempt 2
        observed.getObservationContext().firstResponse(); // final reply
        observed.complete();

        ArgumentCaptor<Long> firstResponse = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> completion = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(recorder, Mockito.times(1)).recordCommandLatency(Mockito.eq(LOCAL), Mockito.eq(node2),
                Mockito.<RedisCommand<?, ?, ?>> any(), firstResponse.capture(), completion.capture());
        // measured from the first write, so the second attempt is included
        assertThat(firstResponse.getValue()).isPositive();
        assertThat(completion.getValue()).isGreaterThanOrEqualTo(firstResponse.getValue());
    }

    @Test
    void latencyRecorderSkipsCommandsWithoutReply() {

        CommandLatencyRecorder recorder = mock(CommandLatencyRecorder.class);
        ObservedCommand<String, String, String> observed = sent(
                Collections.singletonList(new LatencyRecorderListener(recorder)), CommandType.GET);

        observed.completeExceptionally(new RedisCommandTimeoutException("timed out")); // no reply arrived

        Mockito.verifyNoInteractions(recorder);
    }

    @Test
    void enabledLatencyRecorderAloneTurnsObservationOn() {

        CommandLatencyRecorder recorder = mock(CommandLatencyRecorder.class);
        when(recorder.isEnabled()).thenReturn(true);
        ClientResources resources = resources(Tracing.disabled(), null);
        when(resources.commandLatencyRecorder()).thenReturn(recorder);

        assertThat(ObservedCommand.listeners(resources)).hasSize(1).first().isInstanceOf(LatencyRecorderListener.class);

        when(recorder.isEnabled()).thenReturn(false);
        assertThat(ObservedCommand.listeners(resources)).isNull();
    }

    @Test
    void disabledByDefault() {

        ClientResources resources = mock(ClientResources.class, Mockito.CALLS_REAL_METHODS);
        assertThat(resources.metrics()).isNull();
        assertThat(RedisClientMetrics.of(mock(ClientResources.class))).isNull();
        assertThat(ObservedCommand.listeners(mock(ClientResources.class))).isNull();
    }

    /**
     * A command as the connection sees it: dispatched (observation created), written once, not yet completed.
     */
    private static ObservedCommand<String, String, String> sent(RedisClientMetrics metrics, CommandType type) {
        return sent(metrics, Tracing.disabled(), type);
    }

    private static ObservedCommand<String, String, String> sent(RedisClientMetrics metrics, Tracing tracing, CommandType type) {

        List<CommandListener> listeners = new ArrayList<>();
        if (tracing.isEnabled()) {
            listeners.add(new TracingCommandListener(tracing));
        }
        listeners.add(metrics);
        return sent(listeners, type);
    }

    private static ClientResources resources(Tracing tracing, RedisClientMetrics metrics) {

        ClientResources resources = mock(ClientResources.class);
        when(resources.tracing()).thenReturn(tracing);
        when(resources.metrics()).thenReturn(metrics);
        return resources;
    }

    private static ObservationContext observationOf(CommandBaseEvent event) {
        return ObservationContext.of(event.getObservationContext().getObservedCommand());
    }

    private static ObservedCommand<String, String, String> sent(List<CommandListener> listeners, CommandType type) {

        ObservedCommand<String, String, String> observed = ObservedCommand
                .create(new AsyncCommand<>(new Command<>(type, new StatusOutput<>(StringCodec.UTF8))), null, listeners);
        observed.getObservationContext().written(REMOTE, LOCAL);
        return observed;
    }

    // Metrics only: the trace SDK on the test class path is pinned to an older version by micrometer-tracing-integration-test.
    private static OpenTelemetry openTelemetry(InMemoryMetricReader reader) {

        SdkMeterProvider meterProvider = SdkMeterProvider.builder().registerMetricReader(reader).build();

        return new OpenTelemetry() {

            @Override
            public TracerProvider getTracerProvider() {
                return TracerProvider.noop();
            }

            @Override
            public MeterProvider getMeterProvider() {
                return meterProvider;
            }

            @Override
            public ContextPropagators getPropagators() {
                return ContextPropagators.noop();
            }

        };
    }

    private static double bucket(CountAtBucket[] buckets, double upperBoundSeconds) {

        for (CountAtBucket bucket : buckets) {
            if (Math.abs(bucket.bucket(TimeUnit.SECONDS) - upperBoundSeconds) < 1e-9) {
                return bucket.count();
            }
        }

        throw new AssertionError("No bucket " + upperBoundSeconds);
    }

    private static MetricData find(Collection<MetricData> metrics, String name) {
        return metrics.stream().filter(m -> m.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("No metric " + name + " in " + metrics));
    }

    private static long connectionCount(InMemoryMetricReader reader) {
        return find(reader.collectAllMetrics(), "db.client.connection.count").getLongSumData().getPoints().iterator().next()
                .getValue();
    }

}
