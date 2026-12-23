/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.metrics;

/**
 * {@link Metrics} that record nothing.
 */
enum DisabledMetrics implements Metrics {

    INSTANCE;

    @Override
    public Histogram histogram(InstrumentSpec spec) {
        return (value, attributes) -> {
        };
    }

    @Override
    public Counter counter(InstrumentSpec spec) {
        return (value, attributes) -> {
        };
    }

    @Override
    public boolean isEnabled() {
        return false;
    }

}
