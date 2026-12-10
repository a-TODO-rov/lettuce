package io.lettuce.core.observability.otel;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

import io.lettuce.core.LettuceVersion;
import io.lettuce.core.internal.LettuceAssert;
import io.lettuce.core.observability.RedisClientMetrics;
import io.lettuce.core.protocol.CompleteableCommand;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.tracing.TraceContext;
import io.lettuce.core.tracing.TraceContextProvider;
import io.lettuce.core.tracing.Tracer;
import io.lettuce.core.tracing.TracerProvider;
import io.lettuce.core.tracing.Tracing;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TracerBuilder;
import io.opentelemetry.context.Context;

/**
 * {@link Tracing} through the OpenTelemetry API: one client span per command, named after the command, with the OTel database
 * conventions ({@code db.system.name}, {@code db.operation.name}, {@code server.address}, {@code server.port}) and, on error,
 * the same {@code error.type} / {@code db.response.status_code} as Lettuce's metrics. Configure it like any other tracing:
 *
 * <pre class="code">
 * ClientResources.builder().tracing(OpenTelemetryTracing.create(openTelemetry))
 *         .metrics(OpenTelemetryMeterBackend.create(openTelemetry)).build();
 * </pre>
 *
 * The parent span is {@link Context#current()} on the thread that dispatches the command. Command arguments are not recorded
 * ({@code db.query.text} may hold sensitive values). Needs {@code opentelemetry-api} on the class path; the application brings
 * the SDK.
 * <p>
 * PoC: Lettuce's own OTel tracing adapter, beside Brave, Micrometer Tracing and OTel's own Lettuce library.
 */
public final class OpenTelemetryTracing implements Tracing {

    static final String INSTRUMENTATION_SCOPE = "io.lettuce.core";

    private static final AttributeKey<String> DB_SYSTEM_NAME = AttributeKey.stringKey("db.system.name");

    private static final AttributeKey<String> DB_OPERATION_NAME = AttributeKey.stringKey("db.operation.name");

    private static final AttributeKey<String> SERVER_ADDRESS = AttributeKey.stringKey("server.address");

    private static final AttributeKey<Long> SERVER_PORT = AttributeKey.longKey("server.port");

    private final io.opentelemetry.api.trace.Tracer otelTracer;

    private final TracerProvider tracerProvider;

    private OpenTelemetryTracing(OpenTelemetry openTelemetry) {
        // the version is null when Lettuce runs without its jar manifest (tests, IDE); getTracer(name, null) then returns a
        // tracer that does not record
        TracerBuilder builder = openTelemetry.getTracerProvider().tracerBuilder(INSTRUMENTATION_SCOPE);
        String version = LettuceVersion.getVersion();
        this.otelTracer = (version != null ? builder.setInstrumentationVersion(version) : builder).build();
        OtelTracer tracer = new OtelTracer();
        this.tracerProvider = () -> tracer;
    }

    /**
     * Create tracing that records spans through {@code openTelemetry}.
     *
     * @param openTelemetry the application's OpenTelemetry instance, for example {@code GlobalOpenTelemetry.get()}.
     * @return the tracing.
     */
    public static OpenTelemetryTracing create(OpenTelemetry openTelemetry) {

        LettuceAssert.notNull(openTelemetry, "OpenTelemetry must not be null");
        return new OpenTelemetryTracing(openTelemetry);
    }

    @Override
    public TracerProvider getTracerProvider() {
        return tracerProvider;
    }

    @Override
    public TraceContextProvider initialTraceContextProvider() {
        return () -> new OtelTraceContext(Context.current());
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean includeCommandArgsInSpanTags() {
        return false;
    }

    @Override
    public Endpoint createEndpoint(SocketAddress socketAddress) {

        if (socketAddress instanceof InetSocketAddress) {
            InetSocketAddress inet = (InetSocketAddress) socketAddress;
            return new OtelEndpoint(inet.getHostString(), inet.getPort());
        }

        return new OtelEndpoint(socketAddress == null ? null : socketAddress.toString(), -1);
    }

    /**
     * The caller's OpenTelemetry {@link Context}, carried from dispatch to the span.
     */
    static final class OtelTraceContext implements TraceContext {

        final Context context;

        OtelTraceContext(Context context) {
            this.context = context;
        }

    }

    static final class OtelEndpoint implements Endpoint {

        final String address;

        final int port;

        OtelEndpoint(String address, int port) {
            this.address = address;
            this.port = port;
        }

    }

    private final class OtelTracer extends Tracer {

        @Override
        public Span nextSpan() {
            return new OtelSpan(Context.current());
        }

        @Override
        public Span nextSpan(TraceContext traceContext) {
            return new OtelSpan(
                    traceContext instanceof OtelTraceContext ? ((OtelTraceContext) traceContext).context : Context.current());
        }

    }

    /**
     * Lettuce sets the name, tags and endpoint before {@link #start}; OpenTelemetry needs them on the span builder, so they are
     * collected first.
     */
    private final class OtelSpan extends Tracer.Span {

        private final Context parent;

        private final AttributesBuilder attributes = Attributes.builder().put(DB_SYSTEM_NAME, "redis");

        private String name = "redis";

        private volatile io.opentelemetry.api.trace.Span span;

        OtelSpan(Context parent) {
            this.parent = parent;
        }

        @Override
        public Tracer.Span start(RedisCommand<?, ?, ?> command) {

            name = command.getType().toString();
            attributes.put(DB_OPERATION_NAME, name);

            SpanBuilder builder = otelTracer.spanBuilder(name).setParent(parent).setSpanKind(SpanKind.CLIENT)
                    .setAllAttributes(attributes.build());
            io.opentelemetry.api.trace.Span started = builder.startSpan();
            this.span = started;

            if (!(command instanceof CompleteableCommand)) {
                throw new IllegalArgumentException("Command " + command
                        + " must implement CompleteableCommand to attach Span completion to command completion");
            }

            ((CompleteableCommand<?>) command).onComplete((result, throwable) -> {

                String errorReply = command.getOutput() != null ? command.getOutput().getError() : null;
                Throwable error = throwable;
                if (error == null && errorReply != null) {
                    error = io.lettuce.core.internal.ExceptionFactory.createExecutionException(errorReply);
                }
                if (error != null) {
                    error(error);
                }
                finish();
            });

            return this;
        }

        @Override
        public Tracer.Span name(String name) {
            this.name = name;
            return this;
        }

        @Override
        public Tracer.Span annotate(String value) {

            io.opentelemetry.api.trace.Span current = span;
            if (current != null) {
                current.addEvent(value);
            }
            return this;
        }

        @Override
        public Tracer.Span tag(String key, String value) {

            io.opentelemetry.api.trace.Span current = span;
            if (current != null) {
                current.setAttribute(key, value);
            } else {
                attributes.put(key, value);
            }
            return this;
        }

        @Override
        public Tracer.Span error(Throwable throwable) {

            io.opentelemetry.api.trace.Span current = span;
            if (current == null) {
                return this;
            }

            RedisClientMetrics.errorAttributes(throwable).forEach((key, value) -> {
                if (value instanceof Long) {
                    current.setAttribute(key, (Long) value);
                } else {
                    current.setAttribute(key, String.valueOf(value));
                }
            });
            current.recordException(throwable);
            current.setStatus(StatusCode.ERROR);
            return this;
        }

        @Override
        public Tracer.Span remoteEndpoint(Endpoint endpoint) {

            if (endpoint instanceof OtelEndpoint) {
                OtelEndpoint otel = (OtelEndpoint) endpoint;
                if (otel.address != null) {
                    attributes.put(SERVER_ADDRESS, otel.address);
                }
                if (otel.port >= 0) {
                    attributes.put(SERVER_PORT, (long) otel.port);
                }
            }
            return this;
        }

        @Override
        public void finish() {

            io.opentelemetry.api.trace.Span current = span;
            if (current != null) {
                current.end();
            }
        }

    }

}
