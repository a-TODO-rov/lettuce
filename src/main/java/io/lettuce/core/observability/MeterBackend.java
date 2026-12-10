package io.lettuce.core.observability;

import java.util.function.LongSupplier;

/**
 * The small interface a telemetry library adapter implements. It knows nothing about Redis: names, units, buckets, attributes
 * and when to measure are decided by {@link RedisClientMetrics}. An adapter only maps two primitives onto its library.
 * <p>
 * PoC: the adapters are {@code MicrometerMeterBackend} and {@code OpenTelemetryMeterBackend}.
 */
public interface MeterBackend {

    /**
     * Create a histogram for {@code spec}.
     *
     * @param spec the instrument definition.
     * @return the histogram.
     */
    DoubleHistogram histogram(InstrumentSpec spec);

    /**
     * Create a monotonic counter for {@code spec}.
     *
     * @param spec the instrument definition.
     * @return the counter.
     */
    LongCounter counter(InstrumentSpec spec);

    /**
     * Report the current value of {@code value} under {@code attributes} each time metrics are collected.
     *
     * @param spec the instrument definition.
     * @param attributes the attributes of the reported value.
     * @param value read at collection time.
     * @return a registration; closing it stops reporting.
     */
    Registration observe(InstrumentSpec spec, TelemetryAttributes attributes, LongSupplier value);

    /**
     * A histogram.
     */
    interface DoubleHistogram {

        void record(double value, TelemetryAttributes attributes);

    }

    /**
     * A monotonic counter.
     */
    interface LongCounter {

        void add(long value, TelemetryAttributes attributes);

    }

    /**
     * A registration that can be removed.
     */
    interface Registration extends AutoCloseable {

        @Override
        void close();

    }

}
