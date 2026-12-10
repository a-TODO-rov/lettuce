package io.lettuce.core.observability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.internal.ExceptionFactory;
import io.lettuce.core.metrics.CommandLatencyRecorder;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.CompleteableCommand;
import io.lettuce.core.protocol.CommandWrapper;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.tracing.TraceContext;
import io.lettuce.core.tracing.TraceContextProvider;
import io.lettuce.core.tracing.Tracing;

/**
 * The command wrapper that carries a {@link ObservationContext}. Created once per command at dispatch whenever tracing or
 * metrics are on; it replaces {@code TracedCommand} at dispatch (it provides the parent trace context the same way).
 * <p>
 * PoC of the target architecture.
 */
public final class ObservedCommand<K, V, T> extends CommandWrapper<K, V, T> implements TraceContextProvider {

    private final ObservationContext observation;

    private final TraceContext traceContext;

    private final CompleteableCommand<T> completionSource;

    private ObservedCommand(RedisCommand<K, V, T> command, TraceContext traceContext, List<CommandListener> listeners) {
        super(command);
        this.traceContext = traceContext;
        this.observation = new ObservationContext(command, this, traceContext, listeners);
        this.completionSource = completionSource(command);

        if (completionSource != null) {
            completionSource.onComplete((result, error) -> observation.completed(resolve(completionSource, error)));
        }

        observation.started();
    }

    /**
     * The command the application holds: an {@link AsyncCommand} (async and sync API), otherwise the direct delegate (for
     * example the reactive subscription command). Its completion is what the application sees, including its own cancel, which
     * never reaches this wrapper.
     */
    @SuppressWarnings("unchecked")
    private static <T> CompleteableCommand<T> completionSource(RedisCommand<?, ?, T> command) {

        AsyncCommand<?, ?, T> async = CommandWrapper.unwrap((RedisCommand) command, AsyncCommand.class);

        if (async != null) {
            return async;
        }

        return command instanceof CompleteableCommand ? (CompleteableCommand<T>) command : null;
    }

    private static Throwable resolve(CompleteableCommand<?> source, Throwable error) {

        if (error != null || source instanceof AsyncCommand) {
            return error;
        }

        // a plain wrapper reports an error reply as a normal completion
        String reply = ((RedisCommand<?, ?, ?>) source).getOutput() != null
                ? ((RedisCommand<?, ?, ?>) source).getOutput().getError()
                : null;
        return reply != null ? ExceptionFactory.createExecutionException(reply) : null;
    }

    /**
     * Return the listeners that observed commands feed, or {@code null} if nothing is configured to observe commands. Commands
     * are observed if tracing, metrics or the command latency recorder are on; the order is tracing, metrics, latency recorder.
     * Computed once per connection. Tolerates a {@link ClientResources} that returns {@code null}, such as a mock.
     *
     * @param resources the client resources.
     * @return the listeners, or {@code null}.
     */
    public static List<CommandListener> listeners(ClientResources resources) {

        Tracing tracing = resources.tracing();
        RedisClientMetrics metrics = resources.metrics();
        List<CommandListener> listeners = new ArrayList<>(2);

        if (tracing != null && tracing.isEnabled()) {
            listeners.add(new TracingCommandListener(tracing));
        }

        if (metrics != null) {
            listeners.add(metrics);
        }

        // the existing latency path (built-in collector or Micrometer recorder), now fed once per command
        CommandLatencyRecorder latencyRecorder = resources.commandLatencyRecorder();
        if (latencyRecorder != null && latencyRecorder.isEnabled()) {
            listeners.add(new LatencyRecorderListener(latencyRecorder));
        }

        return listeners.isEmpty() ? null : Collections.unmodifiableList(listeners);
    }

    /**
     * Wrap {@code command} so that its events reach {@code listeners}. A command that is already observed is not wrapped twice.
     *
     * @param command the command the application dispatched.
     * @param tracing the tracing of the client resources, for the caller's trace context.
     * @param listeners the listeners from {@link #listeners(ClientResources)}.
     * @return the observed command.
     */
    public static <K, V, T> RedisCommand<K, V, T> wrap(RedisCommand<K, V, T> command, Tracing tracing,
            List<CommandListener> listeners) {

        if (CommandWrapper.unwrap(command, ObservedCommand.class) != null) {
            return command;
        }

        TraceContext parent = null;

        if (tracing.isEnabled()) {
            // the reactive API attaches the subscriber's context earlier, as a TracedCommand; keep it as the parent
            TraceContextProvider provider = CommandWrapper.unwrap(command, TraceContextProvider.class);
            if (provider == null) {
                provider = tracing.initialTraceContextProvider();
            }
            parent = provider != null ? provider.getTraceContext() : null;
        }

        return new ObservedCommand<>(command, parent, listeners);
    }

    /**
     * Create an observed command directly, for tests.
     */
    static <K, V, T> ObservedCommand<K, V, T> create(RedisCommand<K, V, T> command, TraceContext parent,
            List<CommandListener> listeners) {
        return new ObservedCommand<>(command, parent, listeners);
    }

    public ObservationContext getObservationContext() {
        return observation;
    }

    @Override
    public TraceContext getTraceContext() {
        return traceContext;
    }

    @Override
    protected void doOnComplete() {

        // fallback when there is no completion source to listen to
        if (completionSource == null) {
            String error = getOutput() != null ? getOutput().getError() : null;
            observation.completed(error != null ? ExceptionFactory.createExecutionException(error) : null);
        }
    }

    @Override
    protected void doOnError(Throwable throwable) {

        // Lettuce-side failures (disconnect, cancel of the wrapper) may not reach the completion source; the first report wins
        observation.completed(throwable);
    }

}
