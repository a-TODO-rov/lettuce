/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.metrics.CommandLatencyRecorder;
import io.lettuce.core.observation.CommandObserver;
import io.lettuce.core.observation.CommandRecord;
import io.lettuce.core.observation.ObservedCommand;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.PushHandler;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.core.tracing.Tracing;
import io.lettuce.test.ReflectionTestUtils;

/**
 * Unit tests for where the observation of a command starts.
 */
@Tag(UNIT_TEST)
class CommandObservationStartUnitTests {

    private final List<String> events = new ArrayList<>();

    private final List<RedisCommand<?, ?, ?>> written = new ArrayList<>();

    private final CommandObserver observer = new CommandObserver() {

        @Override
        public void started(CommandRecord record) {
            events.add("started " + record.getCommand().getType());
        }

        @Override
        public void ended(CommandRecord record) {
            events.add("ended " + (record.getError() != null ? record.getError().getMessage() : "ok"));
        }

    };

    private RuntimeException writeFailure;

    @Test
    void shouldStartInTheCommandImplementationWithTheApplicationHandle() {

        StatefulRedisConnectionImpl<String, String> connection = connection();
        RedisAsyncCommands<String, String> async = connection.async();

        RedisFuture<String> future = async.get("key");

        assertThat(events).containsExactly("started GET");
        assertThat(written).hasSize(1);

        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(written.get(0));
        assertThat(observed).isNotNull();
        assertThat(observed.getRecord().getCommand()).isSameAs(future);
    }

    @Test
    void shouldEndTheObservationWhenTheConnectionFailsToDispatch() {

        writeFailure = new IllegalStateException("cannot write");
        StatefulRedisConnectionImpl<String, String> connection = connection();

        assertThatThrownBy(() -> connection.async().get("key")).isSameAs(writeFailure);
        assertThat(events).containsExactly("started GET", "ended cannot write");
    }

    @Test
    void shouldStartOnTheConnectionForCommandsDispatchedThere() {

        StatefulRedisConnectionImpl<String, String> connection = connection();

        connection.dispatch(newCommand(CommandType.PING));

        assertThat(events).containsExactly("started PING");
        assertThat(ObservedCommand.of(written.get(0))).isNotNull();
    }

    @Test
    void shouldNotObserveACommandTwice() {

        StatefulRedisConnectionImpl<String, String> connection = connection();
        RedisCommand<String, String, String> observed = ObservedCommand.observe(newCommand(CommandType.PING),
                connection.getCommandObservers());

        connection.dispatch(observed);

        assertThat(events).containsExactly("started PING");
        assertThat(written).containsExactly(observed);
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private StatefulRedisConnectionImpl<String, String> connection() {

        DefaultClientResources resources = mock(DefaultClientResources.class);
        when(resources.tracing()).thenReturn(Tracing.disabled());
        when(resources.commandLatencyRecorder()).thenReturn(CommandLatencyRecorder.disabled());

        RedisChannelWriter writer = mock(RedisChannelWriter.class);
        when(writer.getClientResources()).thenReturn(resources);
        when(writer.write(any(RedisCommand.class))).thenAnswer(invocation -> {

            if (writeFailure != null) {
                throw writeFailure;
            }

            written.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(writer.write(any(List.class))).thenAnswer(invocation -> {
            written.addAll(invocation.getArgument(0));
            return invocation.getArgument(0);
        });

        StatefulRedisConnectionImpl<String, String> connection = new StatefulRedisConnectionImpl<>(writer,
                mock(PushHandler.class), StringCodec.UTF8, Duration.ofSeconds(5));
        ReflectionTestUtils.setField(connection, "observers", Collections.singletonList(observer));
        return connection;
    }

    private static AsyncCommand<String, String, String> newCommand(CommandType type) {
        return new AsyncCommand<>(new Command<>(type, new StatusOutput<>(StringCodec.UTF8)));
    }

}
