package io.lettuce.core.event.command;

import java.util.Map;

import io.lettuce.core.observability.ObservationContext;
import io.lettuce.core.protocol.RedisCommand;

/**
 * PoC: event for a command written to a connection. One per attempt: a cluster redirection or a retry after reconnect writes
 * the same command again. {@link #getObservationContext()} gives the attempt number and the remote address.
 */
public class CommandWrittenEvent extends CommandBaseEvent {

    public CommandWrittenEvent(RedisCommand<Object, Object, Object> command, Map<String, Object> context,
            ObservationContext observation) {
        super(command, context, observation);
    }

    /**
     * @return the attempt number, starting at 1.
     */
    public int getAttempt() {
        return getObservationContext().getAttempts();
    }

}
