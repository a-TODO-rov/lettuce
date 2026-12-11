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
 * A reply to a command was decoded.
 *
 * @since 8.0
 */
public final class CommandObservationReplied extends CommandObservationEvent {

    private final Channel channel;

    CommandObservationReplied(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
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
