package io.lettuce.core.observability;

import static io.lettuce.TestTags.INTEGRATION_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.lettuce.core.observability.micrometer.MicrometerMeterBackend;
import io.lettuce.core.observability.otel.OpenTelemetryMeterBackend;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.tracing.BraveTracing;
import io.lettuce.test.settings.TestSettings;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

/**
 * PoC: real usage against a real Redis. The same application code runs twice, once with each backend, and prints what the
 * backend received.
 */
@Tag(INTEGRATION_TEST)
class ObservabilityPocIntegrationTests {

    @Test
    void micrometer() {

        // ---- application setup ----
        SimpleMeterRegistry registry = new SimpleMeterRegistry(); // in an app: Prometheus, OTLP, Datadog, ...

        ClientResources resources = ClientResources.builder().metrics(MicrometerMeterBackend.create(registry)).build();
        RedisClient client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        // ---------------------------

        runWorkload(client);

        print("Micrometer", registry.getMeters().stream().map(ObservabilityPocIntegrationTests::describe).sorted()
                .collect(Collectors.toList()));

        assertThat(registry.find("db.client.operation.duration").tag("db.operation.name", "GET").timer().count()).isEqualTo(2);
        assertThat(registry.find("redis.client.errors").tag("error.type", "WRONGTYPE").counter().count()).isEqualTo(1);

        client.shutdown();
        resources.shutdown();
    }

    @Test
    void openTelemetry() {

        // ---- application setup (the app owns the SDK; usually OpenTelemetrySdk or the agent's GlobalOpenTelemetry) ----
        InMemoryMetricReader reader = InMemoryMetricReader.create(); // in an app: PeriodicMetricReader + OTLP exporter
        OpenTelemetry openTelemetry = metricsOnly(SdkMeterProvider.builder().registerMetricReader(reader).build());

        ClientResources resources = ClientResources.builder().metrics(OpenTelemetryMeterBackend.create(openTelemetry)).build();
        RedisClient client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        // -----------------------------------------------------------------------------------------------------------------

        runWorkload(client);

        Collection<MetricData> metrics = reader.collectAllMetrics();
        print("OpenTelemetry",
                metrics.stream().flatMap(ObservabilityPocIntegrationTests::describe).sorted().collect(Collectors.toList()));

        assertThat(metrics).extracting(MetricData::getName).contains("db.client.operation.duration", "redis.client.errors",
                "db.client.connection.count");

        client.shutdown();
        resources.shutdown();
    }

    @Test
    void tracingAndMetricsFromOneObservation() {

        // ---- application setup: an existing tracer plus a metrics backend ----
        Queue<zipkin2.Span> spans = new LinkedBlockingQueue<>();
        brave.Tracing braveTracing = brave.Tracing.newBuilder().localServiceName("app").spanReporter(spans::add).build();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        // a third-party listener on the same events, e.g. a framework's own log or metrics
        Queue<String> log = new LinkedBlockingQueue<>();
        CommandListener slowCommandLog = new CommandListener() {

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                log(event.getObservationContext(), null);
            }

            @Override
            public void commandFailed(CommandFailedEvent event) {
                log(event.getObservationContext(), event.getCause());
            }

            private void log(ObservationContext observation, Throwable error) {
                log.add(observation.getCommand().getType() + " on " + observation.getRemoteAddress() + " attempts="
                        + observation.getAttempts() + (error != null ? " error=" + error.getMessage() : ""));
            }

        };

        ClientResources resources = ClientResources.builder().tracing(BraveTracing.create(braveTracing))
                .metrics(MicrometerMeterBackend.create(registry)).build();
        RedisClient client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        // an existing client listener: today's per-connection events, now with the observation context
        client.addListener(slowCommandLog);
        // ----------------------------------------------------------------------

        runWorkload(client);

        print("Brave spans",
                spans.stream().map(s -> s.name() + " " + s.remoteEndpoint() + " " + s.tags()).collect(Collectors.toList()));
        print("Micrometer", registry.getMeters().stream().map(ObservabilityPocIntegrationTests::describe).sorted()
                .collect(Collectors.toList()));

        print("Custom listener", log);

        // the same commands, counted once on each side
        assertThat(log.stream().filter(l -> l.startsWith("GET ")).count()).isEqualTo(2);
        assertThat(spans.stream().filter(s -> "get".equals(s.name())).count()).isEqualTo(2);
        assertThat(registry.find("db.client.operation.duration").tag("db.operation.name", "GET").timer().count()).isEqualTo(2);
        assertThat(spans.stream().filter(s -> "lpush".equals(s.name())).findFirst().get().tags()).containsKey("error");
        assertThat(registry.find("redis.client.errors").tag("error.type", "WRONGTYPE").counter().count()).isEqualTo(1);

        client.shutdown();
        resources.shutdown();
        braveTracing.close();
    }

    @Test
    void openTelemetryForTracesAndMetrics() {

        // ---- application setup: one OpenTelemetry SDK for both signals ----
        InMemorySpanExporter spans = InMemorySpanExporter.create(); // in an app: BatchSpanProcessor + OTLP exporter
        InMemoryMetricReader metricReader = InMemoryMetricReader.create(); // in an app: PeriodicMetricReader + OTLP exporter
        OpenTelemetrySdk otel = OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
                .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metricReader).build()).build();

        ClientResources resources = ClientResources.builder()
                .tracing(io.lettuce.core.observability.otel.OpenTelemetryTracing.create(otel))
                .metrics(OpenTelemetryMeterBackend.create(otel)).build();
        RedisClient client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        // -------------------------------------------------------------------

        io.opentelemetry.api.trace.Span request = otel.getTracer("app").spanBuilder("handle-request").startSpan();
        try (io.opentelemetry.context.Scope ignored = request.makeCurrent()) {
            runWorkload(client);
        }
        request.end();

        List<SpanData> finished = spans.getFinishedSpanItems();
        print("OpenTelemetry spans", finished.stream()
                .map(span -> span.getName() + " parent="
                        + (span.getParentSpanId().equals(request.getSpanContext().getSpanId()) ? "handle-request"
                                : span.getParentSpanId())
                        + " " + span.getStatus().getStatusCode() + " " + span.getAttributes())
                .collect(Collectors.toList()));

        // the app's commands are children of the request span, in the same trace
        List<SpanData> gets = finished.stream().filter(span -> span.getName().equals("GET")).collect(Collectors.toList());
        assertThat(gets).hasSize(2).allMatch(span -> span.getTraceId().equals(request.getSpanContext().getTraceId())
                && span.getParentSpanId().equals(request.getSpanContext().getSpanId()));
        assertThat(
                finished.stream().filter(span -> span.getName().equals("LPUSH")).findFirst().get().getStatus().getStatusCode())
                        .isEqualTo(StatusCode.ERROR);
        assertThat(metricReader.collectAllMetrics()).extracting(MetricData::getName).contains("db.client.operation.duration",
                "redis.client.errors");

        client.shutdown();
        resources.shutdown();
        otel.close();
    }

    /**
     * Ordinary application code: nothing in here knows about metrics.
     */
    private static void runWorkload(RedisClient client) {

        try (StatefulRedisConnection<String, String> connection = client.connect()) {

            RedisCommands<String, String> redis = connection.sync();

            redis.set("poc:user", "jane");
            redis.get("poc:user");
            redis.get("poc:missing");

            // a server error: LPUSH on a string key
            assertThatThrownBy(() -> redis.lpush("poc:user", "x")).isInstanceOf(RedisCommandExecutionException.class);

            redis.del("poc:user");
        }
    }

    private static String describe(Meter meter) {

        String tags = meter.getId().getTags().stream()
                .filter(t -> !t.getKey().equals("redis.client.library") && !t.getKey().equals("db.system.name"))
                .map(t -> t.getKey() + "=" + t.getValue()).collect(Collectors.joining(", "));
        String values = java.util.stream.StreamSupport.stream(meter.measure().spliterator(), false)
                .map(m -> m.getStatistic().name().toLowerCase() + "=" + format(m.getValue())).collect(Collectors.joining(" "));

        return meter.getId().getName() + " {" + tags + "} " + values;
    }

    private static java.util.stream.Stream<String> describe(MetricData metric) {

        switch (metric.getType()) {
            case HISTOGRAM:
                return metric.getHistogramData().getPoints().stream().map(p -> metric.getName() + " " + attrs(p.getAttributes())
                        + " count=" + p.getCount() + " sum=" + format(p.getSum()) + metric.getUnit());
            case LONG_SUM:
                return metric.getLongSumData().getPoints().stream()
                        .map(p -> metric.getName() + " " + attrs(p.getAttributes()) + " value=" + p.getValue());
            default:
                return java.util.stream.Stream.of(metric.getName() + " " + metric.getType());
        }
    }

    private static String attrs(io.opentelemetry.api.common.Attributes attributes) {

        return attributes.asMap().entrySet().stream()
                .filter(e -> !e.getKey().getKey().equals("redis.client.library")
                        && !e.getKey().getKey().equals("db.system.name"))
                .map(e -> e.getKey().getKey() + "=" + e.getValue()
                        + (e.getKey().getType() == io.opentelemetry.api.common.AttributeType.LONG ? "(long)" : ""))
                .sorted().collect(Collectors.joining(", ", "{", "}"));
    }

    private static String format(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e9 ? Long.toString((long) value)
                : String.format(java.util.Locale.ROOT, "%.6f", value);
    }

    private static void print(String backend, Collection<String> lines) {

        System.out.println();
        System.out.println("===== " + backend + " =====");
        lines.forEach(System.out::println);
        System.out.println();
    }

    // Metrics only: the trace SDK on the test class path is pinned to an older version by micrometer-tracing-integration-test.
    private static OpenTelemetry metricsOnly(SdkMeterProvider meterProvider) {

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

}
