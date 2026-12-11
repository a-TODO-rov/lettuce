/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.event;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.Subscription;
import io.netty.util.concurrent.ImmediateEventExecutor;

/**
 * Unit tests for {@link ImmediateEventBus}.
 */
@Tag(UNIT_TEST)
class ImmediateEventBusUnitTests {

    private final ImmediateEventBus bus = new ImmediateEventBus();

    private final List<String> received = new ArrayList<>();

    @Test
    void shouldHaveNoSubscribersInitially() {

        assertThat(bus.hasSubscribers(Event.class)).isFalse();
        assertThat(bus.hasSubscribers(First.class)).isFalse();
        assertThat(ImmediateEventBus.none().hasSubscribers(Event.class)).isFalse();
    }

    @Test
    void shouldRejectSubscribersOnNone() {

        assertThatThrownBy(() -> ImmediateEventBus.none().subscribe(First.class, event -> {
        })).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldDeliverOnThePublishingThreadBeforePublishReturns() {

        Thread publisher = Thread.currentThread();
        List<Thread> threads = new ArrayList<>();
        bus.subscribe(First.class, event -> threads.add(Thread.currentThread()));

        bus.publish(new First());

        assertThat(threads).containsExactly(publisher);
    }

    @Test
    void shouldDeliverEventsOnlyToSubscribersOfTheirType() {

        bus.subscribe(First.class, event -> received.add("first"));
        bus.subscribe(Second.class, event -> received.add("second"));

        bus.publish(new First());
        bus.publish(new Second());
        bus.publish(new Other());

        assertThat(received).containsExactly("first", "second");
    }

    @Test
    void shouldDeliverAGroupToASupertypeSubscriber() {

        bus.subscribe(Group.class, event -> received.add(event.getClass().getSimpleName()));
        bus.subscribe(event -> received.add("all"));

        bus.publish(new First());
        bus.publish(new Other());

        assertThat(received).containsExactly("First", "all", "all");
    }

    @Test
    void shouldReportWhichTypesCouldReachASubscriber() {

        bus.subscribe(First.class, event -> {
        });

        assertThat(bus.hasSubscribers(First.class)).isTrue();
        assertThat(bus.hasSubscribers(Group.class)).isTrue(); // some events of the group reach it
        assertThat(bus.hasSubscribers(Event.class)).isTrue();
        assertThat(bus.hasSubscribers(Second.class)).isFalse();
        assertThat(bus.hasSubscribers(Other.class)).isFalse();
    }

    @Test
    void shouldStopDeliveryOnlyForTheClosedSubscription() {

        Subscription first = bus.subscribe(First.class, event -> received.add("a"));
        bus.subscribe(First.class, event -> received.add("b"));

        first.close();
        first.close();
        bus.publish(new First());

        assertThat(received).containsExactly("b");
        assertThat(bus.hasSubscribers(First.class)).isTrue();
    }

    @Test
    void shouldHaveNoSubscribersAfterTheLastIsClosed() {

        Subscription subscription = bus.subscribe(First.class, event -> received.add("first"));
        bus.publish(new First());

        subscription.close();
        bus.publish(new First());

        assertThat(received).containsExactly("first");
        assertThat(bus.hasSubscribers(Event.class)).isFalse();
    }

    @Test
    void shouldIsolateAFailingSubscriber() {

        bus.subscribe(First.class, event -> {
            throw new IllegalStateException("boom");
        });
        bus.subscribe(First.class, event -> received.add("next"));

        bus.publish(new First());

        assertThat(received).containsExactly("next");
    }

    @Test
    void shouldAssumeSubscribersOnBusesThatDoNotKnowThem() {

        EventBus bus = new DefaultEventBus(ImmediateEventExecutor.INSTANCE);

        assertThat(bus.hasSubscribers(First.class)).isTrue();
    }

    interface Group extends Event {

    }

    static class First implements Group {

    }

    static class Second implements Group {

    }

    static class Other implements Event {

    }

}
