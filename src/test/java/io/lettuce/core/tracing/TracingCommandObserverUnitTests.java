/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.tracing;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.Collections;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.observation.ObservedCommand;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.protocol.TracedCommand;
import io.netty.channel.Channel;

/**
 * Unit tests for {@link TracingCommandObserver}.
 */
@Tag(UNIT_TEST)
class TracingCommandObserverUnitTests {

    private final Tracing tracing = mock(Tracing.class);

    private final Tracer tracer = mock(Tracer.class);

    private final Tracer.Span span = mock(Tracer.Span.class);

    private final TraceContext context = new TraceContext() {
    };

    @Test
    void shouldStartASpanPerWriteInTheContextOfTheTracedCommand() {

        TracingCommandObserver observer = observer();
        Channel channel = channel(6379);
        RedisCommand<String, String, String> command = ObservedCommand.observe(new TracedCommand<>(newCommand(), context),
                Collections.singletonList(observer));

        ObservedCommand.of(command).written(command, channel, System.nanoTime());
        ObservedCommand.of(command).written(command, channel, System.nanoTime());

        verify(tracer, times(2)).nextSpan(context);
        verify(span, times(2)).name("GET");
        verify(span, times(2)).start(command);
    }

    @Test
    void shouldUseTheRemoteAddressOfTheChannelAsEndpoint() {

        TracingCommandObserver observer = observer();
        Channel first = channel(6379);
        Channel second = channel(6380);

        write(observer, first);
        write(observer, second);

        verify(tracing).createEndpoint(first.remoteAddress());
        verify(tracing).createEndpoint(second.remoteAddress());
    }

    private void write(TracingCommandObserver observer, Channel channel) {

        RedisCommand<String, String, String> command = ObservedCommand.observe(new TracedCommand<>(newCommand(), context),
                Collections.singletonList(observer));
        ObservedCommand.of(command).written(command, channel, System.nanoTime());
    }

    private TracingCommandObserver observer() {

        TracerProvider tracerProvider = mock(TracerProvider.class);
        when(tracing.getTracerProvider()).thenReturn(tracerProvider);
        when(tracerProvider.getTracer()).thenReturn(tracer);
        when(tracer.nextSpan(any())).thenReturn(span);
        when(tracing.createEndpoint(any())).thenReturn(mock(Tracing.Endpoint.class));

        return TracingCommandObserver.create(tracing);
    }

    private static Channel channel(int port) {

        Channel channel = mock(Channel.class);
        when(channel.remoteAddress()).thenReturn(new InetSocketAddress("127.0.0.1", port));
        return channel;
    }

    private static AsyncCommand<String, String, String> newCommand() {
        return new AsyncCommand<>(new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8)));
    }

}
