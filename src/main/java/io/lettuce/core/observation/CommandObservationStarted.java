/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import io.lettuce.core.protocol.RedisCommand;

/**
 * The observation of a command started: the command reached Lettuce.
 *
 * @since 8.0
 */
public final class CommandObservationStarted extends CommandObservationEvent {

    CommandObservationStarted(CommandRecord record, RedisCommand<?, ?, ?> command) {
        super(record, command);
    }

}
