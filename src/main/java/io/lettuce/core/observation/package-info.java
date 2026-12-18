/**
 * Internal observation engine: one {@link io.lettuce.core.observation.CommandRecord record} travels with each observed command
 * through its whole lifecycle, together with the {@link io.lettuce.core.observation.CommandObserver observers} of its
 * connection. The layers that handle the command record what they see, and the command calls its observers.
 * <p>
 * This package is part of the internal API and may change without notice.
 */
package io.lettuce.core.observation;
