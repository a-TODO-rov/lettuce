package io.lettuce.core;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import io.lettuce.core.api.StatefulConnection;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.observation.CommandObserver;
import io.lettuce.core.observation.CommandRecord;
import io.lettuce.core.observation.ObservedCommand;
import io.lettuce.core.output.StatusOutput;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;
import io.netty.util.concurrent.ImmediateEventExecutor;

/**
 * Unit tests for {@link RedisPublisher}.
 */
@Tag(UNIT_TEST)
class RedisPublisherUnitTests {

    @Test
    void shouldSignalErrorWhenStateChangesConcurrently() {

        Command<String, String, String> command = new Command<>(CommandType.EVALSHA, new StatusOutput<>(StringCodec.UTF8),
                null);

        // Simulates the subscribing thread flipping DEMAND -> READING right before the error's CAS to COMPLETED.
        RedisPublisher.RedisSubscription<String> subscription = new RedisPublisher.RedisSubscription<String>(
                mock(StatefulConnection.class), command, false, ImmediateEventExecutor.INSTANCE) {

            private boolean raced;

            @Override
            boolean changeState(RedisPublisher.State oldState, RedisPublisher.State newState) {

                if (!raced && oldState == RedisPublisher.State.DEMAND && newState == RedisPublisher.State.COMPLETED) {
                    raced = true;
                    super.changeState(RedisPublisher.State.DEMAND, RedisPublisher.State.READING);
                }
                return super.changeState(oldState, newState);
            }

        };

        Subscriber<String> subscriber = mock(Subscriber.class);
        subscription.subscribe(subscriber);
        subscription.changeState(RedisPublisher.State.NO_DEMAND, RedisPublisher.State.DEMAND);

        RedisCommandExecutionException error = new RedisCommandExecutionException("NOSCRIPT No matching script");
        subscription.onError(error);

        verify(subscriber).onSubscribe(any());
        verify(subscriber).onError(error);
        verifyNoMoreInteractions(subscriber);
    }

    @Test
    void shouldStartTheObservationAtDemandAndEndItOnceOnCancel() {

        List<String> events = new ArrayList<>();
        StatefulConnection<String, String> connection = observingConnection(events, null);

        Subscription subscription = subscribe(connection);

        assertThat(events).isEmpty();

        subscription.request(1);
        assertThat(events).containsExactly("started GET");

        subscription.cancel();
        subscription.cancel();
        assertThat(events).containsExactly("started GET", "ended CancellationException");
    }

    @Test
    void shouldNotObserveACommandCancelledBeforeDemand() {

        List<String> events = new ArrayList<>();
        StatefulConnection<String, String> connection = observingConnection(events, null);

        Subscription subscription = subscribe(connection);
        subscription.cancel();
        subscription.request(1);

        assertThat(events).isEmpty();
    }

    @Test
    void shouldEndTheObservationOnceWhenCancelledWhileDispatching() {

        List<String> events = new ArrayList<>();
        AtomicReference<Subscription> subscription = new AtomicReference<>();
        StatefulConnection<String, String> connection = observingConnection(events, () -> subscription.get().cancel());

        subscription.set(subscribe(connection));
        subscription.get().request(1);

        assertThat(events).containsExactly("started GET", "ended CancellationException");
    }

    /**
     * A connection whose dispatch observes the command, as {@link RedisChannelHandler} does, then runs {@code duringDispatch}
     * before it returns.
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static StatefulConnection<String, String> observingConnection(List<String> events, Runnable duringDispatch) {

        List<CommandObserver> observers = Collections.singletonList(new CommandObserver() {

            @Override
            public void started(CommandRecord record) {
                events.add("started " + record.getCommand().getType());
            }

            @Override
            public void ended(CommandRecord record) {
                events.add("ended " + record.getError().getClass().getSimpleName());
            }

        });

        StatefulConnection<String, String> connection = mock(StatefulConnection.class);
        when(connection.dispatch(any(RedisCommand.class))).thenAnswer(invocation -> {

            RedisCommand observed = ObservedCommand.observe((RedisCommand) invocation.getArgument(0), observers);

            if (duringDispatch != null) {
                duringDispatch.run();
            }

            return observed;
        });

        return connection;
    }

    private static Subscription subscribe(StatefulConnection<String, String> connection) {

        Command<String, String, String> command = new Command<>(CommandType.GET, new StatusOutput<>(StringCodec.UTF8));
        RedisPublisher<String, String, String> publisher = new RedisPublisher<>(command, connection, false,
                ImmediateEventExecutor.INSTANCE);

        AtomicReference<Subscription> subscription = new AtomicReference<>();
        Subscriber<String> subscriber = mock(Subscriber.class);
        doAnswer(invocation -> {
            subscription.set(invocation.getArgument(0));
            return null;
        }).when(subscriber).onSubscribe(any());

        publisher.subscribe(subscriber);
        return subscription.get();
    }

}
