/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import io.lettuce.core.protocol.RedisCommand;
import io.netty.channel.Channel;

/**
 * A command was written to a connection. Reported once per write, so a redirected or retried command reports it again.
 *
 * @since 8.0
 */
public final class CommandObservationWritten extends CommandObservationEvent {

    private final Channel channel;

    CommandObservationWritten(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
        super(record, command);
        this.channel = channel;
    }

    /**
     * @return the channel of the connection the event happened on.
     */
    public Channel getChannel() {
        return channel;
    }

}
