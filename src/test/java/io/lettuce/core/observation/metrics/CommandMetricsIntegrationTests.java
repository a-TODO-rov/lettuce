/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation.metrics;

import static io.lettuce.TestTags.INTEGRATION_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.test.Wait;
import io.lettuce.test.settings.TestSettings;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.search.Search;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Integration tests for {@link CommandMetrics} with {@link MicrometerMeterBackend} against a standalone Redis.
 */
@Tag(INTEGRATION_TEST)
class CommandMetricsIntegrationTests {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private DefaultClientResources resources;

    private RedisClient client;

    private StatefulRedisConnection<String, String> connection;

    @BeforeEach
    void before() {

        resources = DefaultClientResources.builder().commandObservers(Collections
                .singletonList(CommandMetrics.create(MicrometerMeterBackend.create(registry), TelemetryAttributes.empty())))
                .build();

        client = RedisClient.create(resources, RedisURI.create(TestSettings.host(), TestSettings.port()));
        connection = client.connect();
    }

    @AfterEach
    void after() {
        connection.close();
        client.shutdown(Duration.ZERO, Duration.ZERO);
        resources.shutdown(0, 0, TimeUnit.SECONDS);
    }

    @Test
    void shouldRecordCommandsOfEveryApi() {

        connection.sync().set("key", "value");
        connection.async().get("key").toCompletableFuture().join();
        connection.reactive().get("key").block(Duration.ofSeconds(5));

        Wait.untilEquals(2L, () -> durations(duration("GET"))).waitOrTimeout();

        assertThat(durations(duration("SET"))).isEqualTo(1);
        assertThat(duration("SET").tag("server.port", "" + TestSettings.port()).tag("db.system.name", "redis").timer())
                .isNotNull();
    }

    @Test
    void shouldCountTheErrorReply() {

        connection.sync().set("string", "value");

        assertThatThrownBy(() -> connection.sync().lpush("string", "element"))
                .isInstanceOf(RedisCommandExecutionException.class);

        Wait.untilEquals(1L, () -> durations(duration("LPUSH").tag("error.type", "WRONGTYPE"))).waitOrTimeout();

        Counter errors = registry.find(CommandMetrics.ERRORS.getName()).tag("db.operation.name", "LPUSH")
                .tag("redis.client.errors.category", "server").counter();
        assertThat(errors).isNotNull();
        assertThat(errors.count()).isEqualTo(1);
    }

    private Search duration(String operation) {
        return registry.find(CommandMetrics.OPERATION_DURATION.getName()).tag("db.operation.name", operation);
    }

    private static long durations(Search search) {
        return search.timers().stream().mapToLong(Timer::count).sum();
    }

}
