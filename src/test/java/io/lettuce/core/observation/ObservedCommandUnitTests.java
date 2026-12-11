/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.event.ImmediateEventBus;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.CommandWrapper;
import io.lettuce.core.protocol.RedisCommand;
import io.netty.channel.Channel;

/**
 * Unit tests for {@link ObservedCommand}.
 */
@Tag(UNIT_TEST)
class ObservedCommandUnitTests {

    private final List<String> events = new ArrayList<>();

    private final ImmediateEventBus bus = new ImmediateEventBus();

    {
        bus.subscribe(CommandObservationStarted.class, event -> events.add("started"));
        bus.subscribe(CommandObservationWritten.class, event -> events.add("written " + event.getRecord().getAttempts()));
        bus.subscribe(CommandObservationReplied.class, event -> events.add("decoded"));
        bus.subscribe(CommandObservationEnded.class, event -> events.add("ended " + errorName(event.getRecord())));
    }

    @Test
    void shouldNotObserveWithoutSubscribers() {

        AsyncCommand<String, String, String> command = newCommand();

        assertThat(ObservedCommand.observe(command, ImmediateEventBus.none())).isSameAs(command);
        assertThat(events).isEmpty();
    }

    @Test
    void shouldStartOnceAndNotObserveTwice() {

        RedisCommand<String, String, String> observed = ObservedCommand.observe(newCommand(), bus);
        RedisCommand<String, String, String> wrapped = new CommandWrapper<>(observed);

        assertThat(observed).isInstanceOf(ObservedCommand.class);
        assertThat(ObservedCommand.observe(wrapped, bus)).isSameAs(wrapped);
        assertThat(ObservedCommand.of(wrapped)).isSameAs(observed);
        assertThat(events).containsExactly("started");
    }

    @Test
    void shouldRecordEachMomentThenReportIt() {

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, bus));
        Channel channel = channel();

        observed.written(observed, channel, 10);
        observed.firstResponse(20);
        observed.firstResponse(30);
        observed.replyDecoded(observed, channel);
        observed.complete();

        CommandRecord record = observed.getRecord();

        assertThat(events).containsExactly("started", "written 1", "decoded", "ended ok");
        assertThat(record.getWriteNanoTime()).isEqualTo(10);
        assertThat(record.getFirstResponseNanoTime()).isEqualTo(20);
        assertThat(record.getRemoteAddress()).isEqualTo(channel.remoteAddress());
        assertThat(record.getEndNanoTime()).isNotEqualTo(CommandRecord.NOT_SET);
        assertThat(handle.isDone()).isTrue();
    }

    @Test
    void shouldCountWritesAfterRedirects() {

        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(newCommand(), bus));
        Channel channel = channel();

        observed.written(observed, channel, 10);
        observed.firstResponse(20);
        observed.written(observed, channel, 40);

        assertThat(observed.getRecord().getAttempts()).isEqualTo(2);
        assertThat(observed.getRecord().getFirstResponseNanoTime()).isEqualTo(CommandRecord.NOT_SET);
        assertThat(events).containsExactly("started", "written 1", "written 2");
    }

    @Test
    void shouldEndOnceWhenTheApplicationCancelsItsHandle() {

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, bus));

        handle.cancel(true);
        observed.complete();

        assertThat(events).containsExactly("started", "ended CancellationException");
        assertThat(observed.getRecord().getError()).isInstanceOf(CancellationException.class);
    }

    @Test
    void shouldEndWhenTheObservedCommandIsCancelled() {

        // a reactive subscriber's cancel reaches the command the publisher observed
        Command<String, String, String> command = new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8));
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(command, bus));

        observed.cancel();

        assertThat(events).containsExactly("started", "ended CancellationException");
    }

    @Test
    void shouldEndWithTheErrorReply() {

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, bus));

        observed.getOutput().setError("ERR oops");
        observed.complete();

        assertThat(events).containsExactly("started", "ended RedisCommandExecutionException");
        assertThat(observed.getRecord().getError()).isInstanceOf(RedisCommandExecutionException.class);
    }

    private static String errorName(CommandRecord record) {
        return record.getError() == null ? "ok" : record.getError().getClass().getSimpleName();
    }

    private static AsyncCommand<String, String, String> newCommand() {
        return new AsyncCommand<>(new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8)));
    }

    private static Channel channel() {

        Channel channel = mock(Channel.class);
        when(channel.remoteAddress()).thenReturn(InetSocketAddress.createUnresolved("redis", 6379));
        return channel;
    }

}
