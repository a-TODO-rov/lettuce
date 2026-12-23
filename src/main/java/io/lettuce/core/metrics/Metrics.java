/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.metrics;

/**
 * The metrics library that Lettuce records its metrics into, such as Micrometer ({@link MicrometerMetrics}). Lettuce decides
 * which metrics exist, with their names, units and attributes; an implementation only creates the instruments and records the
 * points. Configure it on {@link io.lettuce.core.resource.ClientResources.Builder#metrics(Metrics)}. Metrics are off by
 * default.
 *
 * @since 8.0
 */
public interface Metrics {

    /**
     * Create the histogram described by {@code spec}.
     *
     * @param spec the histogram, must not be {@code null}.
     * @return the histogram.
     */
    Histogram histogram(InstrumentSpec spec);

    /**
     * Create the counter described by {@code spec}.
     *
     * @param spec the counter, must not be {@code null}.
     * @return the counter.
     */
    Counter counter(InstrumentSpec spec);

    /**
     * Return whether these metrics record anything. Lettuce observes nothing for metrics that are not enabled.
     *
     * @return {@code true} if enabled.
     */
    default boolean isEnabled() {
        return true;
    }

    /**
     * Return metrics that record nothing, the default.
     *
     * @return the disabled metrics.
     */
    static Metrics disabled() {
        return DisabledMetrics.INSTANCE;
    }

    /**
     * A histogram of {@code double} values.
     */
    interface Histogram {

        /**
         * Record {@code value}.
         *
         * @param value the value, in the unit of the histogram.
         * @param attributes the attributes of the point.
         */
        void record(double value, TelemetryAttributes attributes);

    }

    /**
     * A counter of {@code long} increments.
     */
    interface Counter {

        /**
         * Add {@code value}.
         *
         * @param value the increment.
         * @param attributes the attributes of the point.
         */
        void add(long value, TelemetryAttributes attributes);

    }

}
