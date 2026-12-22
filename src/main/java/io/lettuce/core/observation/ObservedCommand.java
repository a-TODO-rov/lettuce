/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

import io.lettuce.core.internal.ExceptionFactory;
import io.lettuce.core.output.CommandOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.CommandWrapper;
import io.lettuce.core.protocol.RedisCommand;
import io.netty.channel.Channel;
import io.netty.util.internal.logging.InternalLogger;
import io.netty.util.internal.logging.InternalLoggerFactory;

/**
 * Carries the {@link CommandRecord} of an observed command and the {@link CommandObserver observers} of the connection that
 * handles it. Every layer that handles the command reports to it: it records what happened, then calls each observer.
 * <p>
 * Created once per command: for an application command by {@link #observe(RedisCommand, List)}, where the command reaches
 * Lettuce; for a command Lettuce issues itself (handshake, re-authentication, cluster {@code ASKING}, hash import) by
 * {@link #observeInternal(RedisCommand, List)}, where it is written to the connection. A command carries at most one; any layer
 * finds it with {@link #of(RedisCommand)}.
 * <p>
 * This class is part of the internal API and may change without notice.
 *
 * @param <K> Key type.
 * @param <V> Value type.
 * @param <T> Command output type.
 * @since 8.0
 */
public final class ObservedCommand<K, V, T> extends CommandWrapper<K, V, T> {

    private static final InternalLogger logger = InternalLoggerFactory.getInstance(ObservedCommand.class);

    // observer types whose failure was already logged at WARN level
    private static final Map<Class<?>, Boolean> FAILED_OBSERVER_TYPES = new ConcurrentHashMap<>();

    private final CommandRecord record;

    private final List<CommandObserver> observers;

    private ObservedCommand(RedisCommand<K, V, T> command, CommandRecord record, List<CommandObserver> observers) {
        super(command);
        this.record = record;
        this.observers = observers;
    }

    /**
     * Start observing {@code command}, an application command, unless there are no observers or it is already observed. Reports
     * {@link CommandObserver#started(CommandRecord)}. If the command holds an {@link AsyncCommand}, the handle an application
     * holds, the observation also ends when that handle completes, so a cancel by the application is seen.
     *
     * @param command the command.
     * @param observers the observers of the connection that handles the command; the list must not change.
     * @return the command to pass on: an {@link ObservedCommand} wrapping {@code command}, or {@code command} itself if it is
     *         already observed or there are no observers.
     */
    public static <K, V, T> RedisCommand<K, V, T> observe(RedisCommand<K, V, T> command, List<CommandObserver> observers) {
        return observe(command, observers, false);
    }

    /**
     * Start observing {@code command}, a command Lettuce issues itself, where it is written to the connection. Same as
     * {@link #observe(RedisCommand, List)}, and the record is marked {@link CommandRecord#isInternal() internal}.
     *
     * @param command the command.
     * @param observers the observers of the connection that writes the command; the list must not change.
     * @return the command to pass on.
     */
    public static <K, V, T> RedisCommand<K, V, T> observeInternal(RedisCommand<K, V, T> command,
            List<CommandObserver> observers) {
        return observe(command, observers, true);
    }

    private static <K, V, T> RedisCommand<K, V, T> observe(RedisCommand<K, V, T> command, List<CommandObserver> observers,
            boolean internal) {

        if (observers.isEmpty() || of(command) != null) {
            return command;
        }

        ObservedCommand<K, V, T> observed = new ObservedCommand<>(command,
                new CommandRecord(command, System.nanoTime(), internal), observers);

        AsyncCommand<?, ?, ?> handle = CommandWrapper.unwrap(command, AsyncCommand.class);

        if (handle != null) {
            handle.whenComplete((result, error) -> observed.ended(error));
        }

        for (int i = 0; i < observers.size(); i++) {
            try {
                observers.get(i).started(observed.record);
            } catch (RuntimeException e) {
                failed(observers.get(i), "started", observed.getType(), e);
            }
        }

        return observed;
    }

    /**
     * Return the {@link ObservedCommand} of a command, looking through its wrappers.
     *
     * @param command the command, may be {@code null}.
     * @return the observed command, or {@code null} if the command is not observed.
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public static ObservedCommand<?, ?, ?> of(RedisCommand<?, ?, ?> command) {

        if (command == null) {
            return null;
        }

        return CommandWrapper.unwrap((RedisCommand) command, ObservedCommand.class);
    }

    /**
     * @return the record of the command.
     */
    public CommandRecord getRecord() {
        return record;
    }

    /**
     * Report that the command was written to a connection.
     *
     * @param command the command as it was handed to the connection.
     * @param channel the channel the command is written to.
     * @param nanoTime the write time.
     */
    public void written(RedisCommand<?, ?, ?> command, Channel channel, long nanoTime) {

        record.written(channel.remoteAddress(), channel.localAddress(), nanoTime);

        for (int i = 0; i < observers.size(); i++) {
            try {
                observers.get(i).written(record, command, channel);
            } catch (RuntimeException e) {
                failed(observers.get(i), "written", getType(), e);
            }
        }
    }

    /**
     * Report that the first bytes of a reply arrived. Only the first report after a write counts.
     *
     * @param nanoTime the time the reply bytes arrived.
     */
    public void firstResponse(long nanoTime) {
        record.firstResponse(nanoTime);
    }

    /**
     * Report that a reply to the command was decoded.
     *
     * @param command the command as it is held on the connection's stack.
     * @param channel the channel the reply was read from.
     */
    public void replyDecoded(RedisCommand<?, ?, ?> command, Channel channel) {

        for (int i = 0; i < observers.size(); i++) {
            try {
                observers.get(i).replied(record, command, channel);
            } catch (RuntimeException e) {
                failed(observers.get(i), "replied", getType(), e);
            }
        }
    }

    /**
     * Report that the command ended. Only the first report counts.
     *
     * @param error the error the command ended with, or {@code null} if it succeeded.
     */
    public void ended(Throwable error) {

        if (record.end(System.nanoTime(), error)) {
            notifyEnded();
        }
    }

    // The end time is taken before the wrapped command completes, because completing it runs the application's callbacks.

    @Override
    public void complete() {

        Throwable error = outputError();

        boolean ended = !isDone() && record.end(System.nanoTime(), error);

        super.complete();

        if (ended) {
            notifyEnded();
        }
    }

    @Override
    public boolean completeExceptionally(Throwable throwable) {

        boolean ended = !isDone() && record.end(System.nanoTime(), throwable);

        boolean result = super.completeExceptionally(throwable);

        if (ended) {
            notifyEnded();
        }

        return result;
    }

    @Override
    public void cancel() {

        boolean ended = !isDone() && record.end(System.nanoTime(), new CancellationException());

        super.cancel();

        if (ended) {
            notifyEnded();
        }
    }

    private Throwable outputError() {

        CommandOutput<K, V, T> output = getOutput();

        return output != null && output.hasError() ? ExceptionFactory.createExecutionException(output.getError()) : null;
    }

    private void notifyEnded() {

        for (int i = 0; i < observers.size(); i++) {
            try {
                observers.get(i).ended(record);
            } catch (RuntimeException e) {
                failed(observers.get(i), "ended", getType(), e);
            }
        }
    }

    private static void failed(CommandObserver observer, String moment, Object commandType, RuntimeException e) {

        if (FAILED_OBSERVER_TYPES.putIfAbsent(observer.getClass(), Boolean.TRUE) == null) {
            logger.warn(
                    "CommandObserver {} failed in {} for {}; later failures of this observer type are logged at DEBUG level",
                    observer, moment, commandType, e);
        } else if (logger.isDebugEnabled()) {
            logger.debug("CommandObserver {} failed in {} for {}", observer, moment, commandType, e);
        }
    }

}
