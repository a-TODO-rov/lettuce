/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.lettuce.core.metrics.Metrics;
import io.lettuce.core.metrics.TelemetryAttributes;
import io.lettuce.core.observation.metrics.CommandMetricsObserver;
import io.lettuce.core.resource.ClientResources;

/**
 * The single place that decides which {@link CommandObserver command observers} exist. Observers hold no state, so one set per
 * {@link ClientResources} serves every connection and every command handler created with those resources: the set is created on
 * first use and cached until the resources are no longer referenced.
 * <p>
 * This class is part of the internal API and may change without notice.
 *
 * @since 8.0
 */
public final class ObserverFactory {

    // weak keys: a cached set does not keep its client resources alive; an observer must not reference its resources
    private static final Map<ClientResources, List<CommandObserver>> OBSERVERS = Collections
            .synchronizedMap(new WeakHashMap<>());

    private ObserverFactory() {
    }

    /**
     * Return the command observers that {@code resources} enable, the same set for every call with the same resources.
     *
     * @param resources the client resources, must not be {@code null}.
     * @return the observers, unmodifiable, empty if there are none.
     */
    public static List<CommandObserver> getObservers(ClientResources resources) {
        return OBSERVERS.computeIfAbsent(resources, ObserverFactory::createObservers);
    }

    /**
     * Create the observers of {@code resources}: one for {@link Metrics} if it is enabled.
     */
    private static List<CommandObserver> createObservers(ClientResources resources) {

        Metrics metrics = resources.metrics();

        if (metrics != null && metrics.isEnabled()) {
            return Collections.singletonList(CommandMetricsObserver.create(metrics, TelemetryAttributes.empty()));
        }

        return Collections.emptyList();
    }

}
