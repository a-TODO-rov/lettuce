/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import java.net.SocketAddress;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

import io.lettuce.core.protocol.RedisCommand;

/**
 * What was recorded about one observed command, from its start to its end. Data only: the {@link ObservedCommand} that carries
 * the record updates it and then calls its {@link CommandObserver observers}. All times are {@link System#nanoTime()} values.
 *
 * @since 8.0
 */
public final class CommandRecord {

    /**
     * Value of a time that has not been reached yet.
     */
    public static final long NOT_SET = -1;

    private static final AtomicIntegerFieldUpdater<CommandRecord> ENDED = AtomicIntegerFieldUpdater
            .newUpdater(CommandRecord.class, "ended");

    private final RedisCommand<?, ?, ?> command;

    private final long startNanoTime;

    private final boolean internal;

    // written on the I/O thread, read by listeners that may run on another thread (timeouts, cancellation)
    private volatile int attempts;

    private volatile long writeNanoTime = NOT_SET;

    private volatile long firstResponseNanoTime = NOT_SET;

    private volatile SocketAddress remoteAddress;

    private volatile SocketAddress localAddress;

    private volatile long endNanoTime = NOT_SET;

    private volatile Throwable error;

    // accessed via ENDED
    @SuppressWarnings("unused")
    private volatile int ended;

    CommandRecord(RedisCommand<?, ?, ?> command, long startNanoTime, boolean internal) {
        this.command = command;
        this.startNanoTime = startNanoTime;
        this.internal = internal;
    }

    void written(SocketAddress remoteAddress, SocketAddress localAddress, long nanoTime) {
        this.remoteAddress = remoteAddress;
        this.localAddress = localAddress;
        this.firstResponseNanoTime = NOT_SET;
        this.writeNanoTime = nanoTime;
        this.attempts = attempts + 1;
    }

    void firstResponse(long nanoTime) {
        if (firstResponseNanoTime == NOT_SET) {
            firstResponseNanoTime = nanoTime;
        }
    }

    boolean end(long nanoTime, Throwable error) {

        if (!ENDED.compareAndSet(this, 0, 1)) {
            return false;
        }

        this.error = error;
        this.endNanoTime = nanoTime;
        return true;
    }

    /**
     * @return the observed command, as it was when its observation started.
     */
    public RedisCommand<?, ?, ?> getCommand() {
        return command;
    }

    /**
     * @return when the observation started, see {@link CommandObserver#started(CommandRecord)}.
     */
    public long getStartNanoTime() {
        return startNanoTime;
    }

    /**
     * @return {@code true} if Lettuce issued the command itself (such as a handshake command, a re-authentication, an
     *         {@code ASKING} or a hash-import command) and its observation started where it was written; {@code false} for a
     *         command of the application.
     */
    public boolean isInternal() {
        return internal;
    }

    /**
     * @return the latest write time, or {@link #NOT_SET} if the command was not written yet.
     */
    public long getWriteNanoTime() {
        return writeNanoTime;
    }

    /**
     * @return when the first bytes of the reply to the latest write arrived, or {@link #NOT_SET}.
     */
    public long getFirstResponseNanoTime() {
        return firstResponseNanoTime;
    }

    /**
     * @return when the command ended, or {@link #NOT_SET} if it has not ended yet.
     */
    public long getEndNanoTime() {
        return endNanoTime;
    }

    /**
     * @return the number of writes, including writes after a redirection or a reconnect.
     */
    public int getAttempts() {
        return attempts;
    }

    /**
     * @return the remote address of the latest write, or {@code null}.
     */
    public SocketAddress getRemoteAddress() {
        return remoteAddress;
    }

    /**
     * @return the local address of the latest write, or {@code null}.
     */
    public SocketAddress getLocalAddress() {
        return localAddress;
    }

    /**
     * @return the error the command ended with, or {@code null} if it succeeded or has not ended.
     */
    public Throwable getError() {
        return error;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " [command=" + command.getType() + ", internal=" + internal + ", attempts="
                + attempts + ", ended=" + (endNanoTime != NOT_SET) + ']';
    }

}
