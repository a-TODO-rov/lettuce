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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.codec.StringCodec;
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

    private final CommandObserver recording = new CommandObserver() {

        @Override
        public void started(CommandRecord record) {
            events.add("started");
        }

        @Override
        public void written(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
            events.add("written " + record.getAttempts());
        }

        @Override
        public void replied(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
            events.add("decoded");
        }

        @Override
        public void ended(CommandRecord record) {
            events.add("ended " + errorName(record));
        }

    };

    private final List<CommandObserver> observers = Collections.singletonList(recording);

    @Test
    void shouldNotObserveWithoutObservers() {

        AsyncCommand<String, String, String> command = newCommand();

        assertThat(ObservedCommand.observe(command, Collections.emptyList())).isSameAs(command);
        assertThat(events).isEmpty();
    }

    @Test
    void shouldStartOnceAndNotObserveTwice() {

        RedisCommand<String, String, String> observed = ObservedCommand.observe(newCommand(), observers);
        RedisCommand<String, String, String> wrapped = new CommandWrapper<>(observed);

        assertThat(observed).isInstanceOf(ObservedCommand.class);
        assertThat(ObservedCommand.observe(wrapped, observers)).isSameAs(wrapped);
        assertThat(ObservedCommand.of(wrapped)).isSameAs(observed);
        assertThat(events).containsExactly("started");
    }

    @Test
    void shouldRecordEachMomentThenReportIt() {

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, observers));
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

        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(newCommand(), observers));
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
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, observers));

        handle.cancel(true);
        observed.complete();

        assertThat(events).containsExactly("started", "ended CancellationException");
        assertThat(observed.getRecord().getError()).isInstanceOf(CancellationException.class);
    }

    @Test
    void shouldEndWhenTheObservedCommandIsCancelled() {

        // a command without an application handle ends when it is cancelled through its observation, e.g. by the endpoint
        Command<String, String, String> command = new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8));
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(command, observers));

        observed.cancel();

        assertThat(events).containsExactly("started", "ended CancellationException");
    }

    @Test
    void shouldEndWithTheErrorReply() {

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, observers));

        observed.getOutput().setError("ERR oops");
        observed.complete();

        assertThat(events).containsExactly("started", "ended RedisCommandExecutionException");
        assertThat(observed.getRecord().getError()).isInstanceOf(RedisCommandExecutionException.class);
    }

    @Test
    void shouldTakeTheEndTimeBeforeTheApplicationCallbacks() {

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(ObservedCommand.observe(handle, observers));
        long[] callbackStart = new long[1];
        handle.thenRun(() -> callbackStart[0] = System.nanoTime());

        observed.complete();

        assertThat(observed.getRecord().getEndNanoTime()).isLessThanOrEqualTo(callbackStart[0]);
        assertThat(events).containsExactly("started", "ended ok");
    }

    @Test
    void shouldIsolateAFailingObserver() {

        CommandObserver failing = new CommandObserver() {

            @Override
            public void started(CommandRecord record) {
                throw new IllegalStateException("boom");
            }

            @Override
            public void ended(CommandRecord record) {
                throw new IllegalStateException("boom");
            }

        };

        AsyncCommand<String, String, String> handle = newCommand();
        ObservedCommand<?, ?, ?> observed = ObservedCommand
                .of(ObservedCommand.observe(handle, Arrays.asList(failing, recording)));

        observed.complete();

        assertThat(events).containsExactly("started", "ended ok");
        assertThat(handle.isDone()).isTrue();
    }

    @Test
    void shouldMarkCommandsObservedAtTheWireAsInternal() {

        CommandRecord application = ObservedCommand.of(ObservedCommand.observe(newCommand(), observers)).getRecord();
        CommandRecord internal = ObservedCommand.of(ObservedCommand.observeInternal(newCommand(), observers)).getRecord();

        assertThat(application.isInternal()).isFalse();
        assertThat(internal.isInternal()).isTrue();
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
