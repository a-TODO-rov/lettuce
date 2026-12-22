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
 * Observes the lifecycle of commands. An observed command calls its observers itself, in order, after it has updated its
 * {@link CommandRecord}. Each method does nothing by default, so an observer implements only the moments it needs.
 * <p>
 * Observers run on the thread that reports the moment, often a netty event loop: they must return quickly and must not block.
 * An observer that throws does not stop the others; the first failure of each observer type is logged at WARN level, later ones
 * at DEBUG level.
 * <p>
 * This interface is part of the internal API and may change without notice.
 *
 * @since 8.0
 */
public interface CommandObserver {

    /**
     * The observation of a command started: where the command implementation dispatched it, otherwise where its connection
     * dispatched it; a reactive command at the first demand; a command Lettuce issues itself where it is written to the
     * connection (see {@link CommandRecord#isInternal()}).
     *
     * @param record the record of the command.
     */
    default void started(CommandRecord record) {
    }

    /**
     * The command was written to a connection. Reported once per write, so a redirected or retried command reports it again.
     *
     * @param record the record of the command.
     * @param command the command as it was handed to the connection.
     * @param channel the channel the command is written to.
     */
    default void written(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
    }

    /**
     * A reply to the command was decoded.
     *
     * @param record the record of the command.
     * @param command the command as it is held on the connection's stack.
     * @param channel the channel the reply was read from.
     */
    default void replied(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
    }

    /**
     * The command ended: it completed, failed or was cancelled. Reported once per command. The end time in the record is taken
     * before the application's callbacks on the command run.
     *
     * @param record the record of the command.
     */
    default void ended(CommandRecord record) {
    }

}
