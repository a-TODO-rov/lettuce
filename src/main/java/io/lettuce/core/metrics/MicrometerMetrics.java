/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.metrics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.lettuce.core.internal.LettuceAssert;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/**
 * {@link Metrics} that record into a Micrometer {@link MeterRegistry}:
 * 
 * <pre class="code">
 * 
 * ClientResources resources = ClientResources.builder().metrics(MicrometerMetrics.create(meterRegistry)).build();
 * </pre>
 *
 * @since 8.0
 */
public final class MicrometerMetrics implements Metrics {

    private final MeterRegistry registry;

    private MicrometerMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * @param registry the registry, must not be {@code null}.
     * @return metrics recording into {@code registry}.
     */
    public static MicrometerMetrics create(MeterRegistry registry) {

        LettuceAssert.notNull(registry, "MeterRegistry must not be null");

        return new MicrometerMetrics(registry);
    }

    @Override
    public Histogram histogram(InstrumentSpec spec) {

        double[] buckets = spec.getBuckets();

        // Micrometer rounds distribution summary values up to whole numbers, so durations in seconds go through a Timer
        if ("s".equals(spec.getUnit())) {

            Duration[] slos = new Duration[buckets.length];

            for (int i = 0; i < buckets.length; i++) {
                slos[i] = Duration.ofNanos((long) (buckets[i] * 1_000_000_000d));
            }

            return (value, attributes) -> Timer.builder(spec.getName()).description(spec.getDescription())
                    .serviceLevelObjectives(slos).tags(tags(attributes)).register(registry)
                    .record((long) (value * 1_000_000_000d), TimeUnit.NANOSECONDS);
        }

        return (value, attributes) -> DistributionSummary.builder(spec.getName()).baseUnit(spec.getUnit())
                .description(spec.getDescription()).serviceLevelObjectives(buckets).tags(tags(attributes)).register(registry)
                .record(value);
    }

    @Override
    public Counter counter(InstrumentSpec spec) {
        // Micrometer's Counter, not Metrics.Counter: the names clash in this class
        return (value, attributes) -> io.micrometer.core.instrument.Counter.builder(spec.getName()).baseUnit(spec.getUnit())
                .description(spec.getDescription()).tags(tags(attributes)).register(registry).increment(value);
    }

    private static Tags tags(TelemetryAttributes attributes) {

        List<Tag> tags = new ArrayList<>();
        attributes.forEach((key, value) -> tags.add(Tag.of(key, value)));
        return Tags.of(tags);
    }

}
