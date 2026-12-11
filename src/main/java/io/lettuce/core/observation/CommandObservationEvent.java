/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import io.lettuce.core.event.Event;
import io.lettuce.core.protocol.RedisCommand;

/**
 * An event about one observed command. Subscribe to this type to receive every event of a command's lifecycle, or to one of its
 * subtypes for a single moment. The {@link #getRecord() record} already holds what the event reports.
 *
 * @since 8.0
 */
public abstract class CommandObservationEvent implements Event {

    private final CommandRecord record;

    private final RedisCommand<?, ?, ?> command;

    CommandObservationEvent(CommandRecord record, RedisCommand<?, ?, ?> command) {
        this.record = record;
        this.command = command;
    }

    /**
     * @return the record of the command.
     */
    public CommandRecord getRecord() {
        return record;
    }

    /**
     * @return the command as the reporting layer holds it.
     */
    public RedisCommand<?, ?, ?> getCommand() {
        return command;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [record=" + record + ']';
    }

}
