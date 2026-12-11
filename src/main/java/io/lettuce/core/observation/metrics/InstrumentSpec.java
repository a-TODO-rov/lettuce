/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation.metrics;

/**
 * What a metric is, independent of the library that records it: name, unit, description and, for histograms, the bucket
 * boundaries.
 *
 * @since 8.0
 */
public final class InstrumentSpec {

    private final String name;

    private final String unit;

    private final String description;

    private final double[] buckets;

    private InstrumentSpec(String name, String unit, String description, double[] buckets) {
        this.name = name;
        this.unit = unit;
        this.description = description;
        this.buckets = buckets;
    }

    /**
     * @param name the metric name.
     * @param unit the unit, as in the OpenTelemetry conventions.
     * @param description the description.
     * @param buckets the bucket boundaries, in {@code unit}.
     * @return a histogram spec.
     */
    public static InstrumentSpec histogram(String name, String unit, String description, double... buckets) {
        return new InstrumentSpec(name, unit, description, buckets.clone());
    }

    /**
     * @param name the metric name.
     * @param unit the unit, as in the OpenTelemetry conventions.
     * @param description the description.
     * @return a counter spec.
     */
    public static InstrumentSpec counter(String name, String unit, String description) {
        return new InstrumentSpec(name, unit, description, new double[0]);
    }

    public String getName() {
        return name;
    }

    public String getUnit() {
        return unit;
    }

    public String getDescription() {
        return description;
    }

    public double[] getBuckets() {
        return buckets.clone();
    }

}
