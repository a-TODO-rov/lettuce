package io.lettuce.core.observability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Definition of one instrument: name, unit, description and, for histograms, the bucket boundaries. Lettuce owns these
 * definitions; a {@link MeterBackend} only creates the matching instrument in its library.
 * <p>
 * PoC: part of the backend-neutral core of the native observability proposal.
 */
public final class InstrumentSpec {

    private final String name;

    private final String unit;

    private final String description;

    private final List<Double> buckets;

    private InstrumentSpec(String name, String unit, String description, List<Double> buckets) {
        this.name = name;
        this.unit = unit;
        this.description = description;
        this.buckets = buckets;
    }

    /**
     * Create the definition of a histogram.
     *
     * @param name the instrument name.
     * @param unit the unit, for example {@code s}.
     * @param description the description.
     * @param buckets the explicit bucket boundaries, in {@code unit}.
     * @return the definition.
     */
    public static InstrumentSpec histogram(String name, String unit, String description, double... buckets) {

        List<Double> list = new ArrayList<>(buckets.length);

        for (double bucket : buckets) {
            list.add(bucket);
        }

        return new InstrumentSpec(name, unit, description, Collections.unmodifiableList(list));
    }

    /**
     * Create the definition of an instrument that reports a current value read at collection time.
     *
     * @param name the instrument name.
     * @param unit the unit, for example {@code {connection}}.
     * @param description the description.
     * @return the definition.
     */
    public static InstrumentSpec observed(String name, String unit, String description) {
        return new InstrumentSpec(name, unit, description, Collections.emptyList());
    }

    /**
     * Create the definition of a monotonic counter.
     *
     * @param name the instrument name.
     * @param unit the unit, for example {@code {error}}.
     * @param description the description.
     * @return the definition.
     */
    public static InstrumentSpec counter(String name, String unit, String description) {
        return new InstrumentSpec(name, unit, description, Collections.emptyList());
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

    public List<Double> getBuckets() {
        return buckets;
    }

}
