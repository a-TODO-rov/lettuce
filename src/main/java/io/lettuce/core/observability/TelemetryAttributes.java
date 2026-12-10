package io.lettuce.core.observability;

import java.util.Arrays;
import java.util.function.BiConsumer;

/**
 * Immutable set of typed attributes attached to a measurement. A value is either a {@link String} or a {@link Long}. A backend
 * that supports typed attributes (OpenTelemetry) keeps the type; a backend that does not (Micrometer) renders the value as a
 * string.
 * <p>
 * PoC: part of the backend-neutral core of the native observability proposal.
 */
public final class TelemetryAttributes {

    private static final TelemetryAttributes EMPTY = new TelemetryAttributes(new String[0], new Object[0]);

    private final String[] keys;

    private final Object[] values;

    private TelemetryAttributes(String[] keys, Object[] values) {
        this.keys = keys;
        this.values = values;
    }

    /**
     * @return an empty attribute set.
     */
    public static TelemetryAttributes empty() {
        return EMPTY;
    }

    /**
     * Return a new attribute set with {@code key} set to {@code value}. A {@code null} value leaves the set unchanged.
     *
     * @param key the attribute key.
     * @param value the attribute value, may be {@code null}.
     * @return the new attribute set.
     */
    public TelemetryAttributes and(String key, String value) {
        return value == null ? this : with(key, value);
    }

    /**
     * Return a new attribute set with {@code key} set to {@code value}.
     *
     * @param key the attribute key.
     * @param value the attribute value.
     * @return the new attribute set.
     */
    public TelemetryAttributes and(String key, long value) {
        return with(key, value);
    }

    /**
     * Return a new attribute set with all attributes of {@code other} added. Attributes of {@code other} replace attributes
     * with the same key.
     *
     * @param other the attributes to add.
     * @return the new attribute set.
     */
    public TelemetryAttributes and(TelemetryAttributes other) {

        TelemetryAttributes result = this;

        for (int i = 0; i < other.keys.length; i++) {
            result = result.with(other.keys[i], other.values[i]);
        }

        return result;
    }

    /**
     * Return the value of {@code key}.
     *
     * @param key the attribute key.
     * @return the value, or {@code null} if absent.
     */
    public Object get(String key) {

        int index = indexOf(key);
        return index < 0 ? null : values[index];
    }

    /**
     * Pass each key and value to {@code action}.
     *
     * @param action the action to call.
     */
    public void forEach(BiConsumer<String, Object> action) {

        for (int i = 0; i < keys.length; i++) {
            action.accept(keys[i], values[i]);
        }
    }

    private TelemetryAttributes with(String key, Object value) {

        int index = indexOf(key);

        if (index >= 0) {
            Object[] newValues = values.clone();
            newValues[index] = value;
            return new TelemetryAttributes(keys, newValues);
        }

        String[] newKeys = Arrays.copyOf(keys, keys.length + 1);
        Object[] newValues = Arrays.copyOf(values, values.length + 1);
        newKeys[keys.length] = key;
        newValues[values.length] = value;
        return new TelemetryAttributes(newKeys, newValues);
    }

    private int indexOf(String key) {

        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(key)) {
                return i;
            }
        }

        return -1;
    }

    @Override
    public String toString() {

        StringBuilder sb = new StringBuilder("{");

        for (int i = 0; i < keys.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(keys[i]).append('=').append(values[i]);
        }

        return sb.append('}').toString();
    }

}
