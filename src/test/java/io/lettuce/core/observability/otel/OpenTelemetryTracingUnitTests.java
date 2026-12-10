package io.lettuce.core.observability.otel;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.observability.ObservedCommand;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.ClientResources;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

/**
 * PoC: {@link OpenTelemetryTracing} driven by the observation engine, recorded by the OTel SDK.
 */
@Tag(UNIT_TEST)
class OpenTelemetryTracingUnitTests {

    private static final InetSocketAddress LOCAL = new InetSocketAddress(InetAddress.getLoopbackAddress(), 50000);

    private static final InetSocketAddress REMOTE = new InetSocketAddress(InetAddress.getLoopbackAddress(), 6380);

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();

    private final OpenTelemetrySdk otel = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build())
            .build();

    @AfterEach
    void close() {
        otel.close();
    }

    @Test
    void oneClientSpanPerCommandWithDatabaseConventions() {

        ObservedCommand<String, String, String> observed = sent(CommandType.GET);
        observed.complete();

        List<SpanData> spans = exporter.getFinishedSpanItems();
        assertThat(spans).hasSize(1);

        SpanData span = spans.get(0);
        assertThat(span.getName()).isEqualTo("GET");
        assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT);
        assertThat(span.getInstrumentationScopeInfo().getName()).isEqualTo("io.lettuce.core");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("db.system.name"))).isEqualTo("redis");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("db.operation.name"))).isEqualTo("GET");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("server.address"))).isEqualTo("localhost");
        assertThat(span.getAttributes().get(AttributeKey.longKey("server.port"))).isEqualTo(6380L);
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
    }

    @Test
    void errorReplyMarksTheSpanWithTheMetricsErrorAttributes() {

        ObservedCommand<String, String, String> observed = sent(CommandType.LPUSH);
        observed.getOutput().setError("WRONGTYPE Operation against a key holding the wrong kind of value");
        observed.complete();

        SpanData span = exporter.getFinishedSpanItems().get(0);
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type"))).isEqualTo("WRONGTYPE");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("db.response.status_code"))).isEqualTo("WRONGTYPE");
        assertThat(span.getEvents()).anyMatch(e -> e.getName().equals("exception"));
    }

    @Test
    void redirectedCommandIsOneSpanWithAnAttemptEvent() {

        ObservedCommand<String, String, String> observed = sent(CommandType.GET);
        observed.getObservationContext().written(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7380), LOCAL);
        observed.complete();

        assertThat(exporter.getFinishedSpanItems()).hasSize(1);
        assertThat(exporter.getFinishedSpanItems().get(0).getEvents()).anyMatch(e -> e.getName().equals("redis.attempt.2"));
    }

    @Test
    void parentIsTheCurrentSpanAtDispatch() {

        OpenTelemetryTracing tracing = OpenTelemetryTracing.create(otel);
        Span parent = otel.getTracer("app").spanBuilder("handle-request").startSpan();

        ObservedCommand<String, String, String> observed;
        try (Scope ignored = parent.makeCurrent()) {
            observed = dispatch(tracing, CommandType.GET);
        }
        observed.getObservationContext().written(REMOTE, LOCAL);
        observed.complete();
        parent.end();

        SpanData redis = exporter.getFinishedSpanItems().stream().filter(s -> s.getName().equals("GET")).findFirst().get();
        assertThat(redis.getParentSpanId()).isEqualTo(parent.getSpanContext().getSpanId());
        assertThat(redis.getTraceId()).isEqualTo(parent.getSpanContext().getTraceId());
    }

    private ObservedCommand<String, String, String> sent(CommandType type) {

        ObservedCommand<String, String, String> observed = dispatch(OpenTelemetryTracing.create(otel), type);
        observed.getObservationContext().written(REMOTE, LOCAL);
        return observed;
    }

    @SuppressWarnings("unchecked")
    private static ObservedCommand<String, String, String> dispatch(OpenTelemetryTracing tracing, CommandType type) {

        ClientResources resources = mock(ClientResources.class);
        when(resources.tracing()).thenReturn(tracing);
        List<CommandListener> listeners = ObservedCommand.listeners(resources);

        RedisCommand<String, String, String> command = new AsyncCommand<>(
                new Command<>(type, new StatusOutput<>(StringCodec.UTF8)));
        return (ObservedCommand<String, String, String>) ObservedCommand.wrap(command, tracing, listeners);
    }

}
