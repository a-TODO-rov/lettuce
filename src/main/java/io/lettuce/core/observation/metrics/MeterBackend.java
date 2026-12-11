/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation.metrics;

/**
 * The metrics library that records points: one implementation per library (Micrometer, OpenTelemetry). Lettuce decides what to
 * record and with which attributes; the backend only records.
 *
 * @since 8.0
 */
public interface MeterBackend {

    /**
     * @param spec the histogram.
     * @return the instrument that records into it.
     */
    DoubleHistogram histogram(InstrumentSpec spec);

    /**
     * @param spec the counter.
     * @return the instrument that adds to it.
     */
    LongCounter counter(InstrumentSpec spec);

    /**
     * A histogram of {@code double} values.
     */
    interface DoubleHistogram {

        void record(double value, TelemetryAttributes attributes);

    }

    /**
     * A counter of {@code long} increments.
     */
    interface LongCounter {

        void add(long value, TelemetryAttributes attributes);

    }

}
