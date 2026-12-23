/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation.metrics;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import io.lettuce.core.LettuceVersion;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.metrics.InstrumentSpec;
import io.lettuce.core.metrics.Metrics;
import io.lettuce.core.metrics.TelemetryAttributes;
import io.lettuce.core.observation.CommandObserver;
import io.lettuce.core.observation.CommandRecord;

/**
 * Turns the end of each observed command, as a {@link CommandObserver}, into the command metrics of the OpenTelemetry Redis
 * conventions, and records them through a {@link Metrics}:
 * <ul>
 * <li>{@link #OPERATION_DURATION}: from the start of the command's observation to its end, with the outcome the application
 * sees;</li>
 * <li>{@link #ERRORS}: one count if the command ended with an error.</li>
 * </ul>
 * It reads only the command's {@link CommandRecord}: the record holds the facts, this class decides the metrics, the backend
 * records them. Commands Lettuce issues itself ({@link CommandRecord#isInternal()}) are not recorded: they are not operations
 * the application asked for. The observer holds no state; one serves every connection of a client resources.
 * <p>
 * This class is part of the internal API and may change without notice.
 *
 * @since 8.0
 */
public final class CommandMetricsObserver implements CommandObserver {

    public static final InstrumentSpec OPERATION_DURATION = InstrumentSpec.histogram("db.client.operation.duration", "s",
            "Duration of database client operations.", 0.0001, 0.0005, 0.001, 0.005, 0.01, 0.05, 0.1, 0.5, 1, 2.5);

    public static final InstrumentSpec ERRORS = InstrumentSpec.counter("redis.client.errors", "{error}",
            "Number of errors, returned to the application or handled by the client.");

    private final TelemetryAttributes common;

    private final Metrics.Histogram operationDuration;

    private final Metrics.Counter errors;

    private CommandMetricsObserver(Metrics backend, TelemetryAttributes customAttributes) {
        this.common = TelemetryAttributes.empty().and("db.system.name", "redis")
                .and("redis.client.library", "lettuce:" + LettuceVersion.getVersion()).and(customAttributes);
        this.operationDuration = backend.histogram(OPERATION_DURATION);
        this.errors = backend.counter(ERRORS);
    }

    /**
     * Create command metrics that record through {@code backend}.
     *
     * @param backend the backend that records.
     * @param customAttributes attributes added to every point.
     * @return the command metrics.
     */
    public static CommandMetricsObserver create(Metrics backend, TelemetryAttributes customAttributes) {
        return new CommandMetricsObserver(backend, customAttributes);
    }

    @Override
    public void ended(CommandRecord record) {

        if (record.isInternal()) {
            return;
        }

        TelemetryAttributes attributes = common.and(server(record.getRemoteAddress()))
                .and("db.operation.name", record.getCommand().getType().toString())
                .and("redis.client.operation.retry_attempts", Integer.toString(Math.max(0, record.getAttempts() - 1)));

        Throwable error = unwrap(record.getError());

        if (error != null) {
            attributes = attributes.and(errorAttributes(error));
            errors.add(1, attributes.and("redis.client.errors.internal", "false"));
        }

        operationDuration.record((record.getEndNanoTime() - record.getStartNanoTime()) / 1_000_000_000d, attributes);
    }

    static TelemetryAttributes server(SocketAddress remote) {

        if (remote instanceof InetSocketAddress) {
            InetSocketAddress address = (InetSocketAddress) remote;
            return TelemetryAttributes.empty().and("server.address", address.getHostString()).and("server.port",
                    Integer.toString(address.getPort()));
        }

        return remote == null ? TelemetryAttributes.empty()
                : TelemetryAttributes.empty().and("server.address", remote.toString());
    }

    static TelemetryAttributes errorAttributes(Throwable error) {

        // an error reply carries its prefix (WRONGTYPE) as status code and type; anything else its exception class
        String statusCode = statusCode(error);

        return TelemetryAttributes.empty().and("db.response.status_code", statusCode)
                .and("error.type", statusCode != null ? statusCode : error.getClass().getName())
                .and("redis.client.errors.category", error instanceof RedisCommandExecutionException ? "server" : "other");
    }

    static String statusCode(Throwable error) {

        if (!(error instanceof RedisCommandExecutionException) || error.getMessage() == null) {
            return null;
        }

        String message = error.getMessage();
        int space = message.indexOf(' ');
        String prefix = space < 0 ? message : message.substring(0, space);

        for (int i = 0; i < prefix.length(); i++) {

            char c = prefix.charAt(i);

            if (!(Character.isUpperCase(c) || c == '_' || c == '-')) {
                return null;
            }
        }

        return prefix.isEmpty() ? null : prefix;
    }

    private static Throwable unwrap(Throwable error) {

        Throwable t = error;

        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }

        return t;
    }

}
