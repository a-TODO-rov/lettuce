package io.lettuce.core.event.command;

import java.util.Map;

import io.lettuce.core.observability.ObservationContext;
import io.lettuce.core.protocol.RedisCommand;

/**
 * Base class for Redis command events.
 *
 * @author Mikhael Sokolov
 * @since 6.1
 */
public abstract class CommandBaseEvent {

    private final RedisCommand<Object, Object, Object> command;

    private final Map<String, Object> context;

    private final ObservationContext observation;

    protected CommandBaseEvent(RedisCommand<Object, Object, Object> command, Map<String, Object> context) {
        this(command, context, null);
    }

    /**
     * PoC: create an event that carries the {@link ObservationContext} of the command.
     *
     * @param command the command.
     * @param context the context shared by all events of this command.
     * @param observation the observation, may be {@code null}.
     */
    protected CommandBaseEvent(RedisCommand<Object, Object, Object> command, Map<String, Object> context,
            ObservationContext observation) {
        this.command = command;
        this.context = context;
        this.observation = observation;
    }

    /**
     * @return the actual command.
     */
    public RedisCommand<Object, Object, Object> getCommand() {
        return command;
    }

    /**
     * @return shared context.
     */
    public Map<String, Object> getContext() {
        return context;
    }

    /**
     * PoC: return the one observation of this command: nanosecond start time, attempts, remote address and the caller's trace
     * context. On a cluster connection, the events of all attempts of one command carry the same observation.
     *
     * @return the observation, or {@code null} if observability is off.
     */
    public ObservationContext getObservationContext() {
        return observation;
    }

    @Override
    public String toString() {
        StringBuffer sb = new StringBuffer();
        sb.append(getClass().getSimpleName());
        sb.append(" [command=").append(command);
        sb.append(", context=").append(context);
        sb.append(']');
        return sb.toString();
    }

}
