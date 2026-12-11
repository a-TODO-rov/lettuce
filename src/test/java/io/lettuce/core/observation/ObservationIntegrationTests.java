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
import io.lettuce.core.Subscription;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandArgs;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.test.Wait;
import io.lettuce.test.settings.TestSettings;

/**
 * Integration tests for the observation engine against a standalone Redis.
 */
@Tag(INTEGRATION_TEST)
class ObservationIntegrationTests {

    private final List<CommandObservationEvent> events = new CopyOnWriteArrayList<>();

    private DefaultClientResources resources;

    private RedisClient client;

    private StatefulRedisConnection<String, String> connection;

    private Subscription registration;

    @BeforeEach
    void before() {

        resources = DefaultClientResources.create();
        registration = resources.observationBus().subscribe(CommandObservationEvent.class, events::add);

        client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        connection = client.connect();

        // the handshake's commands may end just after connect returns: wait for them, then drop them
        Wait.untilTrue(() -> count(CommandObservationStarted.class) == count(CommandObservationEnded.class)).waitOrTimeout();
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
        CommandRecord record = events.get(0).getRecord();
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
        assertThat(events.get(3).getRecord().getError()).isInstanceOf(RedisCommandExecutionException.class);
    }

    @Test
    void shouldStopReportingAfterClose() {

        registration.close();

        connection.sync().get("key");

        assertThat(events).isEmpty();
    }

    private long count(Class<? extends CommandObservationEvent> type) {
        return events.stream().filter(type::isInstance).count();
    }

    private void assertLifecycle(CommandType type) {

        Wait.untilEquals(4, events::size).waitOrTimeout();

        assertThat(events.stream().map(Object::getClass).collect(Collectors.toList())).containsExactly(
                CommandObservationStarted.class, CommandObservationWritten.class, CommandObservationReplied.class,
                CommandObservationEnded.class);
        assertThat(events).allMatch(event -> event.getRecord() == events.get(0).getRecord());
        assertThat(events.get(0).getRecord().getCommand().getType()).isEqualTo(type);
    }

}
