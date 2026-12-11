/**
 * Internal observation engine: one {@link io.lettuce.core.observation.CommandRecord record} travels with each observed command
 * through its whole lifecycle, the layers that handle the command record what they see in it, and
 * {@link io.lettuce.core.observation.CommandObservationEvent events} on the client resources'
 * {@link io.lettuce.core.resource.ClientResources#observationBus() observation bus} notify its subscribers.
 * <p>
 * This package is part of the internal API and may change without notice.
 */
package io.lettuce.core.observation;
