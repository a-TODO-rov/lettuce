/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import static io.lettuce.TestTags.INTEGRATION_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandArgs;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.test.Wait;
import io.lettuce.test.settings.TestSettings;
import io.netty.channel.Channel;

/**
 * Integration tests for the observation engine against a standalone Redis.
 */
@Tag(INTEGRATION_TEST)
class ObservationIntegrationTests {

    private final List<Moment> events = new CopyOnWriteArrayList<>();

    private final CommandObserver recording = new CommandObserver() {

        @Override
        public void started(CommandRecord record) {
            events.add(new Moment("started", record));
        }

        @Override
        public void written(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
            events.add(new Moment("written", record));
        }

        @Override
        public void replied(CommandRecord record, RedisCommand<?, ?, ?> command, Channel channel) {
            events.add(new Moment("replied", record));
        }

        @Override
        public void ended(CommandRecord record) {
            events.add(new Moment("ended", record));
        }

    };

    private DefaultClientResources resources;

    private RedisClient client;

    private StatefulRedisConnection<String, String> connection;

    @BeforeEach
    void before() {

        resources = DefaultClientResources.builder().commandObservers(Collections.singletonList(recording)).build();

        client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        connection = client.connect();

        // the handshake's commands may end just after connect returns: wait for them, then drop them
        Wait.untilTrue(() -> count("started") == count("ended")).waitOrTimeout();
        events.clear();
    }

    @AfterEach
    void after() {
        connection.close();
        client.shutdown(Duration.ZERO, Duration.ZERO);
        resources.shutdown(0, 0, TimeUnit.SECONDS);
    }

    @Test
    void shouldObserveAsyncCommand() throws Exception {

        connection.async().set("key", "value").get(5, TimeUnit.SECONDS);

        assertLifecycle(CommandType.SET);
        CommandRecord record = events.get(0).record;
        assertThat(record.getAttempts()).isEqualTo(1);
        assertThat(record.getError()).isNull();
        assertThat(record.getEndNanoTime()).isGreaterThanOrEqualTo(record.getFirstResponseNanoTime());
        assertThat(record.getFirstResponseNanoTime()).isGreaterThanOrEqualTo(record.getWriteNanoTime());
        assertThat(record.getWriteNanoTime()).isGreaterThanOrEqualTo(record.getStartNanoTime());
    }

    @Test
    void shouldObserveSyncCommand() {

        connection.sync().get("key");

        assertLifecycle(CommandType.GET);
    }

    @Test
    void shouldObserveReactiveCommandAtSubscribe() {

        connection.reactive().get("key").block(Duration.ofSeconds(5));

        assertLifecycle(CommandType.GET);
    }

    @Test
    void shouldObserveCustomCommandDispatchedOnTheConnection() throws Exception {

        AsyncCommand<String, String, String> command = new AsyncCommand<>(
                new Command<>(CommandType.PING, new StatusOutput<>(StringCodec.UTF8), new CommandArgs<>(StringCodec.UTF8)));

        connection.dispatch(command);
        command.get(5, TimeUnit.SECONDS);

        assertLifecycle(CommandType.PING);
    }

    @Test
    void shouldEndWithTheErrorReply() {

        connection.sync().set("string", "value");
        // the SET's end event may arrive just after the call returns
        Wait.untilEquals(4, events::size).waitOrTimeout();
        events.clear();

        assertThatThrownBy(() -> connection.sync().lpush("string", "element"))
                .isInstanceOf(RedisCommandExecutionException.class);

        assertLifecycle(CommandType.LPUSH);
        assertThat(events.get(3).record.getError()).isInstanceOf(RedisCommandExecutionException.class);
    }

    @Test
    void shouldNotCountTheApplicationCallbackInTheDuration() throws Exception {

        connection.async().set("key", "value").thenRun(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertLifecycle(CommandType.SET);
        CommandRecord record = events.get(0).record;
        assertThat(TimeUnit.NANOSECONDS.toMillis(record.getEndNanoTime() - record.getStartNanoTime())).isLessThan(200);
    }

    private long count(String moment) {
        return events.stream().filter(event -> event.name.equals(moment)).count();
    }

    private void assertLifecycle(CommandType type) {

        Wait.untilEquals(4, events::size).waitOrTimeout();

        assertThat(events.stream().map(event -> event.name).collect(Collectors.toList())).containsExactly("started", "written",
                "replied", "ended");
        assertThat(events).allMatch(event -> event.record == events.get(0).record);
        assertThat(events.get(0).record.getCommand().getType()).isEqualTo(type);
    }

    static class Moment {

        final String name;

        final CommandRecord record;

        Moment(String name, CommandRecord record) {
            this.name = name;
            this.record = record;
        }

    }

}
