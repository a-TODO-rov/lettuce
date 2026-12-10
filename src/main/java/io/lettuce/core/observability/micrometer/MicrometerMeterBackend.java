package io.lettuce.core.observability.micrometer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import io.lettuce.core.internal.LettuceAssert;
import io.lettuce.core.observability.InstrumentSpec;
import io.lettuce.core.observability.MeterBackend;
import io.lettuce.core.observability.TelemetryAttributes;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/**
 * {@link MeterBackend} that records into a Micrometer {@link MeterRegistry}. This is the whole adapter: it maps a histogram and
 * an observed value onto Micrometer and converts attributes to tags.
 * <p>
 * Two Micrometer limits stay visible: tag values are strings ({@code server.port} becomes {@code "6379"}), and the registry's
 * naming convention renders the final name (Prometheus: {@code db_client_operation_duration_s}).
 */
public final class MicrometerMeterBackend implements MeterBackend {

    private final MeterRegistry registry;

    private MicrometerMeterBackend(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * @param registry the registry to record into.
     * @return the backend.
     */
    public static MicrometerMeterBackend create(MeterRegistry registry) {

        LettuceAssert.notNull(registry, "MeterRegistry must not be null");
        return new MicrometerMeterBackend(registry);
    }

    @Override
    public DoubleHistogram histogram(InstrumentSpec spec) {

        // Micrometer histograms round each value up to a whole number before bucketing, so durations in seconds must go
        // through a Timer (recorded in nanoseconds). The cost: the registry, not Lettuce, picks the exported time unit.
        if ("s".equals(spec.getUnit())) {

            Duration[] buckets = spec.getBuckets().stream().map(s -> Duration.ofNanos((long) (s * 1_000_000_000d)))
                    .toArray(Duration[]::new);

            return (value, attributes) -> Timer.builder(spec.getName()).description(spec.getDescription())
                    .serviceLevelObjectives(buckets).tags(toTags(attributes)).register(registry)
                    .record((long) (value * 1_000_000_000d), TimeUnit.NANOSECONDS);
        }

        double[] buckets = spec.getBuckets().stream().mapToDouble(Double::doubleValue).toArray();

        return (value, attributes) -> DistributionSummary.builder(spec.getName()).baseUnit(spec.getUnit())
                .description(spec.getDescription()).serviceLevelObjectives(buckets).tags(toTags(attributes)).register(registry)
                .record(value);
    }

    @Override
    public LongCounter counter(InstrumentSpec spec) {

        return (value, attributes) -> Counter.builder(spec.getName()).baseUnit(spec.getUnit())
                .description(spec.getDescription()).tags(toTags(attributes)).register(registry).increment(value);
    }

    @Override
    public Registration observe(InstrumentSpec spec, TelemetryAttributes attributes, LongSupplier value) {

        Gauge gauge = Gauge.builder(spec.getName(), value::getAsLong).baseUnit(spec.getUnit())
                .description(spec.getDescription()).tags(toTags(attributes)).register(registry);

        return () -> registry.remove(gauge);
    }

    private static Tags toTags(TelemetryAttributes attributes) {

        List<Tag> tags = new ArrayList<>();
        attributes.forEach((key, value) -> tags.add(Tag.of(key, value.toString())));
        return Tags.of(tags);
    }

}
