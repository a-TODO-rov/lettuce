/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation.metrics;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.metrics.InstrumentSpec;
import io.lettuce.core.metrics.Metrics;
import io.lettuce.core.metrics.TelemetryAttributes;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.observation.CommandObserver;
import io.lettuce.core.observation.ObservedCommand;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;
import io.netty.channel.Channel;

/**
 * Unit tests for {@link CommandMetricsObserver}, with a backend that keeps the points in memory.
 */
@Tag(UNIT_TEST)
class CommandMetricsObserverUnitTests {

    private final RecordingBackend backend = new RecordingBackend();

    private List<CommandObserver> observers = Collections.emptyList();

    @Test
    void shouldRecordTheDurationOfACommand() {

        observers = Collections
                .singletonList(CommandMetricsObserver.create(backend, TelemetryAttributes.empty().and("app", "test")));

        ObservedCommand<?, ?, ?> observed = observe(CommandType.SET);
        observed.written(observed, channel(), System.nanoTime());
        observed.complete();

        assertThat(backend.points).hasSize(1);
        Point point = backend.points.get(0);
        assertThat(point.metric).isEqualTo("db.client.operation.duration");
        assertThat(point.value).isPositive();
        assertThat(point.attributes.get("db.system.name")).isEqualTo("redis");
        assertThat(point.attributes.get("db.operation.name")).isEqualTo("SET");
        assertThat(point.attributes.get("server.address")).isEqualTo("redis");
        assertThat(point.attributes.get("server.port")).isEqualTo("6379");
        assertThat(point.attributes.get("redis.client.operation.retry_attempts")).isEqualTo("0");
        assertThat(point.attributes.get("app")).isEqualTo("test");
        assertThat(point.attributes.get("error.type")).isNull();
    }

    @Test
    void shouldNotRecordCommandsLettuceIssuesItself() {

        observers = Collections.singletonList(CommandMetricsObserver.create(backend, TelemetryAttributes.empty()));

        RedisCommand<String, String, String> handshake = ObservedCommand.observeInternal(
                new AsyncCommand<>(new Command<>(CommandType.HELLO, new StatusOutput<>(StringCodec.UTF8))), observers);
        ObservedCommand<?, ?, ?> observed = ObservedCommand.of(handshake);
        observed.written(observed, channel(), System.nanoTime());
        observed.complete();

        assertThat(backend.points).isEmpty();
    }

    @Test
    void shouldCountAnErrorReplyAndRecordItsDuration() {

        observers = Collections.singletonList(CommandMetricsObserver.create(backend, TelemetryAttributes.empty()));

        ObservedCommand<?, ?, ?> observed = observe(CommandType.LPUSH);
        observed.written(observed, channel(), System.nanoTime());
        observed.written(observed, channel(), System.nanoTime());
        observed.getOutput().setError("WRONGTYPE Operation against a key holding the wrong kind of value");
        observed.complete();

        assertThat(backend.points).extracting(point -> point.metric).containsExactly("redis.client.errors",
                "db.client.operation.duration");

        Point error = backend.points.get(0);
        assertThat(error.value).isEqualTo(1);
        assertThat(error.attributes.get("error.type")).isEqualTo("WRONGTYPE");
        assertThat(error.attributes.get("db.response.status_code")).isEqualTo("WRONGTYPE");
        assertThat(error.attributes.get("redis.client.errors.category")).isEqualTo("server");
        assertThat(error.attributes.get("redis.client.errors.internal")).isEqualTo("false");
        assertThat(error.attributes.get("redis.client.operation.retry_attempts")).isEqualTo("1");

        assertThat(backend.points.get(1).attributes.get("error.type")).isEqualTo("WRONGTYPE");
    }

    @Test
    void shouldRecordNothingBeforeTheCommandEnds() {

        observers = Collections.singletonList(CommandMetricsObserver.create(backend, TelemetryAttributes.empty()));

        ObservedCommand<?, ?, ?> observed = observe(CommandType.GET);
        observed.written(observed, channel(), System.nanoTime());

        assertThat(backend.points).isEmpty();
    }

    private ObservedCommand<?, ?, ?> observe(CommandType type) {
        return ObservedCommand.of(ObservedCommand.observe(newCommand(type), observers));
    }

    private static AsyncCommand<String, String, String> newCommand(CommandType type) {
        return new AsyncCommand<>(new Command<>(type, new StatusOutput<>(StringCodec.UTF8)));
    }

    private static Channel channel() {

        Channel channel = mock(Channel.class);
        when(channel.remoteAddress()).thenReturn(InetSocketAddress.createUnresolved("redis", 6379));
        return channel;
    }

    static class Point {

        final String metric;

        final double value;

        final TelemetryAttributes attributes;

        Point(String metric, double value, TelemetryAttributes attributes) {
            this.metric = metric;
            this.value = value;
            this.attributes = attributes;
        }

    }

    static class RecordingBackend implements Metrics {

        final List<Point> points = new ArrayList<>();

        @Override
        public Histogram histogram(InstrumentSpec spec) {
            return (value, attributes) -> points.add(new Point(spec.getName(), value, attributes));
        }

        @Override
        public Counter counter(InstrumentSpec spec) {
            return (value, attributes) -> points.add(new Point(spec.getName(), value, attributes));
        }

    }

}
