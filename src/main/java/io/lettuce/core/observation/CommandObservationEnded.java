/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import io.lettuce.core.protocol.RedisCommand;

/**
 * A command ended: it completed, failed or was cancelled. Reported once per command.
 *
 * @since 8.0
 */
public final class CommandObservationEnded extends CommandObservationEvent {

    CommandObservationEnded(CommandRecord record, RedisCommand<?, ?, ?> command) {
        super(record, command);
    }

}
