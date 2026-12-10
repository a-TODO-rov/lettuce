package io.lettuce.core.observability.otel;

import java.util.function.LongSupplier;

import io.lettuce.core.LettuceVersion;
import io.lettuce.core.internal.LettuceAssert;
import io.lettuce.core.observability.InstrumentSpec;
import io.lettuce.core.observability.MeterBackend;
import io.lettuce.core.observability.TelemetryAttributes;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongUpDownCounter;

/**
 * {@link MeterBackend} that records through the OpenTelemetry API. Lettuce depends on the API only; the application brings and
 * configures the SDK. This is the whole adapter.
 * <p>
 * Attributes keep their type ({@code server.port} stays a number), and the HLD buckets are passed as advice, so an SDK view can
 * still override them.
 */
public final class OpenTelemetryMeterBackend implements MeterBackend {

    private final Meter meter;

    private OpenTelemetryMeterBackend(Meter meter) {
        this.meter = meter;
    }

    /**
     * @param openTelemetry the application's OpenTelemetry instance.
     * @return the backend.
     */
    public static OpenTelemetryMeterBackend create(OpenTelemetry openTelemetry) {

        LettuceAssert.notNull(openTelemetry, "OpenTelemetry must not be null");
        return new OpenTelemetryMeterBackend(
                openTelemetry.meterBuilder("io.lettuce.core").setInstrumentationVersion(LettuceVersion.getVersion()).build());
    }

    @Override
    public DoubleHistogram histogram(InstrumentSpec spec) {

        io.opentelemetry.api.metrics.DoubleHistogram histogram = meter.histogramBuilder(spec.getName()).setUnit(spec.getUnit())
                .setDescription(spec.getDescription()).setExplicitBucketBoundariesAdvice(spec.getBuckets()).build();

        return (value, attributes) -> histogram.record(value, toAttributes(attributes));
    }

    @Override
    public LongCounter counter(InstrumentSpec spec) {

        io.opentelemetry.api.metrics.LongCounter counter = meter.counterBuilder(spec.getName()).setUnit(spec.getUnit())
                .setDescription(spec.getDescription()).build();

        return (value, attributes) -> counter.add(value, toAttributes(attributes));
    }

    @Override
    public Registration observe(InstrumentSpec spec, TelemetryAttributes attributes, LongSupplier value) {

        // db.client.connection.count is an UpDownCounter in the conventions; the observable form reads the current value.
        Attributes otelAttributes = toAttributes(attributes);
        ObservableLongUpDownCounter counter = meter.upDownCounterBuilder(spec.getName()).setUnit(spec.getUnit())
                .setDescription(spec.getDescription())
                .buildWithCallback(measurement -> measurement.record(value.getAsLong(), otelAttributes));

        return counter::close;
    }

    private static Attributes toAttributes(TelemetryAttributes attributes) {

        AttributesBuilder builder = Attributes.builder();
        attributes.forEach((key, value) -> {
            if (value instanceof Long) {
                builder.put(key, (Long) value);
            } else {
                builder.put(key, value.toString());
            }
        });
        return builder.build();
    }

}
