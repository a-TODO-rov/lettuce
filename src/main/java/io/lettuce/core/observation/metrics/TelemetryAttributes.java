/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation.metrics;

import java.util.Arrays;
import java.util.function.BiConsumer;

/**
 * An immutable, ordered set of attributes of a point. Adding a key that is already present replaces its value.
 *
 * @since 8.0
 */
public final class TelemetryAttributes {

    private static final TelemetryAttributes EMPTY = new TelemetryAttributes(new String[0], new String[0]);

    private final String[] keys;

    private final String[] values;

    private TelemetryAttributes(String[] keys, String[] values) {
        this.keys = keys;
        this.values = values;
    }

    /**
     * @return the empty attributes.
     */
    public static TelemetryAttributes empty() {
        return EMPTY;
    }

    /**
     * @param key the key.
     * @param value the value; {@code null} adds nothing.
     * @return attributes with {@code key} set to {@code value}.
     */
    public TelemetryAttributes and(String key, String value) {

        if (value == null) {
            return this;
        }

        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(key)) {
                String[] newValues = values.clone();
                newValues[i] = value;
                return new TelemetryAttributes(keys, newValues);
            }
        }

        String[] newKeys = Arrays.copyOf(keys, keys.length + 1);
        String[] newValues = Arrays.copyOf(values, values.length + 1);
        newKeys[keys.length] = key;
        newValues[values.length] = value;
        return new TelemetryAttributes(newKeys, newValues);
    }

    /**
     * @param other the attributes to add.
     * @return these attributes with all of {@code other} added.
     */
    public TelemetryAttributes and(TelemetryAttributes other) {

        TelemetryAttributes result = this;

        for (int i = 0; i < other.keys.length; i++) {
            result = result.and(other.keys[i], other.values[i]);
        }

        return result;
    }

    /**
     * @param key the key.
     * @return the value of {@code key}, or {@code null}.
     */
    public String get(String key) {

        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(key)) {
                return values[i];
            }
        }

        return null;
    }

    /**
     * @param action called with each key and value, in order.
     */
    public void forEach(BiConsumer<String, String> action) {
        for (int i = 0; i < keys.length; i++) {
            action.accept(keys[i], values[i]);
        }
    }

    @Override
    public String toString() {

        StringBuilder builder = new StringBuilder("{");

        for (int i = 0; i < keys.length; i++) {
            builder.append(i > 0 ? ", " : "").append(keys[i]).append('=').append(values[i]);
        }

        return builder.append('}').toString();
    }

}
