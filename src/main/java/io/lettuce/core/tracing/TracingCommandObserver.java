/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.tracing;

import io.lettuce.core.observation.CommandObserver;
import io.lettuce.core.observation.CommandRecord;
import io.lettuce.core.protocol.CommandWrapper;
import io.lettuce.core.protocol.CompleteableCommand;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.protocol.TracedCommand;
import io.netty.channel.Channel;

/**
 * {@link CommandObserver} that creates the {@link Tracer.Span spans} of {@link Tracing}: a span starts each time a command is
 * written to a connection, in the trace context the command carries. It holds no state: one observer serves every connection of
 * a {@link io.lettuce.core.resource.ClientResources}. The span finishes when the command completes, as
 * {@link Tracer.Span#start(RedisCommand)} arranges.
 * <p>
 * This class is part of the internal API and may change without notice.
 *
 * @since 8.0
 */
public final class TracingCommandObserver implements CommandObserver {

    private final Tracing tracing;

    private TracingCommandObserver(Tracing tracing) {
        this.tracing = tracing;
    }

    /**
     * @param tracing the tracing infrastructure, must be enabled.
     * @return an observer that creates spans with {@code tracing}.
     */
    public static TracingCommandObserver create(Tracing tracing) {
        return new TracingCommandObserver(tracing);
    }

    @Override
    public void written(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {

        if (!(command instanceof CompleteableCommand)) {
            return;
        }

        TracedCommand<?, ?, ?> traced = CommandWrapper.unwrap(command, TracedCommand.class);
        TraceContextProvider provider = traced != null ? traced : tracing.initialTraceContextProvider();

        if (provider == null) {
            return;
        }

        Tracer.Span span = tracing.getTracerProvider().getTracer().nextSpan(provider.getTraceContext());
        span.name(command.getType().toString());
        span.remoteEndpoint(tracing.createEndpoint(channel.remoteAddress()));
        span.start(command);

        if (traced != null) {
            // TracedCommand annotates the span while the command is encoded
            traced.setSpan(span);
        }
    }

}
