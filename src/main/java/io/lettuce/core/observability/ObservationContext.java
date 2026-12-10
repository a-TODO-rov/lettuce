package io.lettuce.core.observability;

import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.lettuce.core.event.command.CommandWrittenEvent;
import io.lettuce.core.protocol.CommandWrapper;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.tracing.TraceContext;
import io.netty.util.internal.logging.InternalLogger;
import io.netty.util.internal.logging.InternalLoggerFactory;

/**
 * One observation per command, created when the application dispatches the command and ended when the command completes. It
 * records the facts and passes them to {@link CommandListener}s as the existing command events, enriched with this observation;
 * it does not measure or trace anything itself. Because every listener reads the same object, a span and the duration metric
 * describe the same command, measured from the same moments.
 * <p>
 * Events, once per command except {@code commandWritten}:
 * <ul>
 * <li>{@code commandStarted} at dispatch;</li>
 * <li>{@code commandWritten} for each write to a connection (an attempt; a cluster redirection is attempt 2);</li>
 * <li>{@code commandSucceeded} or {@code commandFailed} when the command the application holds completes, including a cancel
 * ({@link java.util.concurrent.CancellationException}).</li>
 * </ul>
 * Listeners keep per-command state in {@link CommandStartedEvent#getContext()}, shared by all events of the command, as
 * {@link CommandListener}s do today.
 * <p>
 * PoC of the target architecture. Not thread-confined: the dispatch, the writes and the completion can run on different
 * threads.
 */
public final class ObservationContext {

    private static final InternalLogger logger = InternalLoggerFactory.getInstance(ObservationContext.class);

    private final RedisCommand<Object, Object, Object> command;

    private final ObservedCommand<?, ?, ?> observedCommand;

    private final long startNanos;

    private final long startMillis;

    private final TraceContext parent;

    // Lettuce's own listeners from dispatch, plus client listeners attached by CommandListenerWriter; copy on write
    private volatile List<CommandListener> listeners;

    // identity of the listener lists already attached, so a command passing several connections attaches them once
    private final List<Object> attachedSources = new ArrayList<>(1);

    private volatile CommandStartedEvent startedEvent;

    private final AtomicBoolean completed = new AtomicBoolean();

    private volatile Map<String, Object> context;

    private volatile int attempts;

    private volatile SocketAddress remoteAddress;

    private volatile SocketAddress localAddress;

    private volatile long firstWriteNanos;

    private volatile long firstResponseNanos;

    @SuppressWarnings("unchecked")
    ObservationContext(RedisCommand<?, ?, ?> command, ObservedCommand<?, ?, ?> observedCommand, TraceContext parent,
            List<CommandListener> listeners) {
        this.command = (RedisCommand<Object, Object, Object>) command;
        this.observedCommand = observedCommand;
        this.startNanos = System.nanoTime();
        this.startMillis = System.currentTimeMillis();
        this.parent = parent;
        this.listeners = listeners;
    }

    /**
     * Return the observation carried by {@code command} or one of its wrappers.
     *
     * @param command the command, may be wrapped.
     * @return the observation, or {@code null} if the command is not observed.
     */
    public static ObservationContext of(RedisCommand<?, ?, ?> command) {

        ObservedCommand<?, ?, ?> observed = CommandWrapper.unwrap(command, ObservedCommand.class);
        return observed == null ? null : observed.getObservationContext();
    }

    /**
     * Called once at dispatch.
     */
    void started() {

        CommandStartedEvent event = new CommandStartedEvent(command, startMillis, this);
        this.context = event.getContext();
        this.startedEvent = event;

        for (CommandListener listener : listeners) {
            try {
                listener.commandStarted(event);
            } catch (RuntimeException e) {
                logger.warn("CommandListener {} failed in commandStarted", listener, e);
            }
        }
    }

    /**
     * Attach the listeners a client registered with {@code addListener}. Called by {@code CommandListenerWriter} on each
     * connection the command passes; {@code source} (the client's listener list) is attached once per command, so a cluster
     * redirection does not attach it again. The attached listeners receive {@code commandStarted} now, with the dispatch time,
     * and all later events of the command.
     *
     * @param source the client's listener list, used as identity.
     * @param clientListeners the listeners to attach.
     */
    public void attach(Object source, List<CommandListener> clientListeners) {

        synchronized (attachedSources) {

            for (Object attached : attachedSources) {
                if (attached == source) {
                    return;
                }
            }

            attachedSources.add(source);
            List<CommandListener> combined = new ArrayList<>(listeners);
            combined.addAll(clientListeners);
            this.listeners = Collections.unmodifiableList(combined);
        }

        CommandStartedEvent event = startedEvent;
        for (CommandListener listener : clientListeners) {
            try {
                listener.commandStarted(event);
            } catch (RuntimeException e) {
                logger.warn("CommandListener {} failed in commandStarted", listener, e);
            }
        }
    }

    /**
     * Called by the connection each time the command is written.
     *
     * @param remote the remote address of the connection.
     * @param local the local address of the connection.
     */
    public void written(SocketAddress remote, SocketAddress local) {

        if (attempts == 0) {
            firstWriteNanos = System.nanoTime();
        }

        attempts++;
        this.remoteAddress = remote;
        this.localAddress = local;
        // a new attempt waits for a new reply; only the final reply's first byte counts
        this.firstResponseNanos = 0;

        CommandWrittenEvent event = new CommandWrittenEvent(command, context, this);

        for (CommandListener listener : listeners) {
            try {
                listener.commandWritten(event);
            } catch (RuntimeException e) {
                logger.warn("CommandListener {} failed in commandWritten", listener, e);
            }
        }
    }

    /**
     * Called by the connection when the first byte of a reply to this command arrives. Later calls for the same attempt are
     * ignored.
     */
    public void firstResponse() {

        if (firstResponseNanos == 0) {
            firstResponseNanos = System.nanoTime();
        }
    }

    /**
     * Called when the command completes; only the first call has an effect.
     *
     * @param error the error, or {@code null} on success.
     */
    void completed(Throwable error) {

        if (!completed.compareAndSet(false, true)) {
            return;
        }

        if (error == null) {

            CommandSucceededEvent event = new CommandSucceededEvent(command, context, startMillis, System.currentTimeMillis(),
                    this);
            for (CommandListener listener : listeners) {
                try {
                    listener.commandSucceeded(event);
                } catch (RuntimeException e) {
                    logger.warn("CommandListener {} failed in commandSucceeded", listener, e);
                }
            }
            return;
        }

        CommandFailedEvent event = new CommandFailedEvent(command, context, error, this);
        for (CommandListener listener : listeners) {
            try {
                listener.commandFailed(event);
            } catch (RuntimeException e) {
                logger.warn("CommandListener {} failed in commandFailed", listener, e);
            }
        }
    }

    /**
     * @return the command the application dispatched, without the observation wrapper.
     */
    public RedisCommand<Object, Object, Object> getCommand() {
        return command;
    }

    /**
     * @return the command as it travels through Lettuce, with the observation wrapper. A listener that needs a completion
     *         callback (such as a span) registers it on this command.
     */
    public ObservedCommand<?, ?, ?> getObservedCommand() {
        return observedCommand;
    }

    /**
     * @return {@link System#nanoTime()} at dispatch.
     */
    public long getStartNanos() {
        return startNanos;
    }

    /**
     * @return the trace context of the caller, or {@code null} if tracing is off.
     */
    public TraceContext getParentTraceContext() {
        return parent;
    }

    /**
     * @return the number of writes to a connection; {@code 0} if the command was never written.
     */
    public int getAttempts() {
        return attempts;
    }

    /**
     * @return the remote address of the last write, or {@code null} if the command was never written.
     */
    public SocketAddress getRemoteAddress() {
        return remoteAddress;
    }

    /**
     * @return the local address of the last write, or {@code null} if the command was never written.
     */
    public SocketAddress getLocalAddress() {
        return localAddress;
    }

    /**
     * @return {@link System#nanoTime()} at the first write, or {@code 0} if the command was never written.
     */
    public long getFirstWriteNanos() {
        return firstWriteNanos;
    }

    /**
     * @return {@link System#nanoTime()} when the first byte of the final reply arrived, or {@code 0} if no reply arrived for
     *         the last attempt.
     */
    public long getFirstResponseNanos() {
        return firstResponseNanos;
    }

    /**
     * @return {@code true} once the command completed.
     */
    public boolean isCompleted() {
        return completed.get();
    }

}
