/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import io.lettuce.core.event.EventBus;
import io.lettuce.core.event.ImmediateEventBus;
import io.lettuce.core.internal.ExceptionFactory;
import io.lettuce.core.output.CommandOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.CommandWrapper;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.ClientResources;
import io.netty.channel.Channel;

/**
 * Carries the {@link CommandRecord} of an observed command through its lifecycle. Every layer that handles the command reports
 * to it: it records what happened and then publishes the matching {@link CommandObservationEvent} on the observation bus.
 * <p>
 * Created once per command by {@link #observe(RedisCommand, EventBus)}, where the command's handle reaches Lettuce. A command
 * carries at most one; any layer finds it with {@link #of(RedisCommand)}.
 *
 * @param <K> Key type.
 * @param <V> Value type.
 * @param <T> Command output type.
 * @since 8.0
 */
public final class ObservedCommand<K, V, T> extends CommandWrapper<K, V, T> {

    private final CommandRecord record;

    private final EventBus bus;

    private ObservedCommand(RedisCommand<K, V, T> command, CommandRecord record, EventBus bus) {
        super(command);
        this.record = record;
        this.bus = bus;
    }

    /**
     * Return the observation bus of {@code resources}.
     *
     * @param resources the client resources, may be {@code null}.
     * @return the observation bus, {@link ImmediateEventBus#none()} if there is none.
     */
    public static EventBus observationBus(ClientResources resources) {

        EventBus bus = resources != null ? resources.observationBus() : null;
        return bus != null ? bus : ImmediateEventBus.none();
    }

    /**
     * @param bus the observation bus.
     * @return {@code true} if a {@link CommandObservationEvent} published on {@code bus} could reach a subscriber.
     */
    public static boolean isObserving(EventBus bus) {
        return bus.hasSubscribers(CommandObservationEvent.class);
    }

    /**
     * Start observing {@code command}, unless nothing subscribes to command events or it is already observed. Publishes
     * {@link CommandObservationStarted}. If the command holds an {@link AsyncCommand}, the handle an application holds, the
     * observation also ends when that handle completes, so a cancel by the application is seen.
     *
     * @param command the command.
     * @param bus the observation bus of the connection that handles the command.
     * @return the command to pass on: an {@link ObservedCommand} wrapping {@code command}, or {@code command} itself if it is
     *         already observed or nothing subscribes.
     */
    public static <K, V, T> RedisCommand<K, V, T> observe(RedisCommand<K, V, T> command, EventBus bus) {

        if (!isObserving(bus) || of(command) != null) {
            return command;
        }

        ObservedCommand<K, V, T> observed = new ObservedCommand<>(command, new CommandRecord(command, System.nanoTime()), bus);

        AsyncCommand<?, ?, ?> handle = CommandWrapper.unwrap(command, AsyncCommand.class);

        if (handle != null) {
            handle.whenComplete((result, error) -> observed.ended(error));
        }

        if (bus.hasSubscribers(CommandObservationStarted.class)) {
            bus.publish(new CommandObservationStarted(observed.record, command));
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

        if (bus.hasSubscribers(CommandObservationWritten.class)) {
            bus.publish(new CommandObservationWritten(record, command, channel));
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

        if (bus.hasSubscribers(CommandObservationReplied.class)) {
            bus.publish(new CommandObservationReplied(record, command, channel));
        }
    }

    /**
     * Report that the command ended. Only the first report counts.
     *
     * @param error the error the command ended with, or {@code null} if it succeeded.
     */
    public void ended(Throwable error) {

        if (record.end(System.nanoTime(), error) && bus.hasSubscribers(CommandObservationEnded.class)) {
            bus.publish(new CommandObservationEnded(record, this));
        }
    }

    @Override
    protected void doOnComplete() {

        CommandOutput<K, V, T> output = getOutput();

        if (output != null && output.hasError()) {
            ended(ExceptionFactory.createExecutionException(output.getError()));
        } else {
            ended(null);
        }
    }

    @Override
    protected void doOnError(Throwable throwable) {
        ended(throwable);
    }

}
