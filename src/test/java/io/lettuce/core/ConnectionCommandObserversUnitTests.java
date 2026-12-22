/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.observation.CommandObserver;
import io.lettuce.core.observation.CommandRecord;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.PushHandler;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.core.tracing.Tracing;
import io.lettuce.core.tracing.TracingCommandObserver;
import io.lettuce.test.ReflectionTestUtils;

/**
 * Unit tests for the command observers of a {@link RedisChannelHandler}.
 */
@Tag(UNIT_TEST)
class ConnectionCommandObserversUnitTests {

    @Test
    void shouldHaveNoObserversAndObserveNothingByDefault() {

        StatefulRedisConnectionImpl<String, String> connection = connection(mock(DefaultClientResources.class));
        AsyncCommand<String, String, String> command = newCommand(CommandType.PING);

        assertThat(connection.getCommandObservers()).isEmpty();
        assertThat(connection.dispatch(command)).isSameAs(command);
    }

    @Test
    void shouldHaveNoObserversWithOtherClientResources() {
        assertThat(connection(mock(ClientResources.class)).getCommandObservers()).isEmpty();
    }

    @Test
    void shouldObserveWithTheTracingObserverWhenTracingIsEnabled() {

        ClientResources resources = mock(ClientResources.class);
        Tracing tracing = mock(Tracing.class);
        when(tracing.isEnabled()).thenReturn(true);
        when(resources.tracing()).thenReturn(tracing);

        RedisChannelWriter writer = mock(RedisChannelWriter.class);
        when(writer.getClientResources()).thenReturn(resources);
        StatefulRedisConnectionImpl<String, String> connection = new StatefulRedisConnectionImpl<>(writer,
                mock(PushHandler.class), StringCodec.UTF8, Duration.ofSeconds(5));

        assertThat(connection.getCommandObservers()).hasSize(1).hasOnlyElementsOfType(TracingCommandObserver.class);
    }

    @Test
    void shouldReportToTheObserversOfItsConnectionOnly() {

        List<String> started = new ArrayList<>();
        StatefulRedisConnectionImpl<String, String> first = connection(mock(DefaultClientResources.class));
        StatefulRedisConnectionImpl<String, String> second = connection(mock(DefaultClientResources.class));
        ReflectionTestUtils.setField(first, "observers", Collections.singletonList(recording("first", started)));
        ReflectionTestUtils.setField(second, "observers", Collections.singletonList(recording("second", started)));

        first.dispatch(newCommand(CommandType.PING));
        second.dispatch(newCommand(CommandType.ECHO));
        first.dispatch(newCommand(CommandType.GET));

        assertThat(started).containsExactly("first: PING", "second: ECHO", "first: GET");
    }

    private static CommandObserver recording(String name, List<String> started) {

        return new CommandObserver() {

            @Override
            public void started(CommandRecord record) {
                started.add(name + ": " + record.getCommand().getType());
            }

        };
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static StatefulRedisConnectionImpl<String, String> connection(ClientResources resources) {

        when(resources.tracing()).thenReturn(Tracing.disabled());

        RedisChannelWriter writer = mock(RedisChannelWriter.class);
        when(writer.getClientResources()).thenReturn(resources);
        when(writer.write(any(RedisCommand.class))).thenAnswer(invocation -> invocation.getArgument(0));

        return new StatefulRedisConnectionImpl<>(writer, mock(PushHandler.class), StringCodec.UTF8, Duration.ofSeconds(5));
    }

    private static AsyncCommand<String, String, String> newCommand(CommandType type) {
        return new AsyncCommand<>(new Command<>(type, new StatusOutput<>(StringCodec.UTF8)));
    }

}
