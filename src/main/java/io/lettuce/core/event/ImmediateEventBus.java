/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.event;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import io.lettuce.core.Subscription;
import io.lettuce.core.internal.LettuceAssert;
import io.netty.util.internal.logging.InternalLogger;
import io.netty.util.internal.logging.InternalLoggerFactory;

/**
 * {@link EventBus} that delivers each event to its subscribers on the publishing thread, before {@link #publish(Event)}
 * returns. It drops no events and does not record them for JFR. Subscribers must therefore return quickly and must not block:
 * they run on the thread that publishes, for example a netty event loop.
 * <p>
 * A subscriber for a type receives the events of that type and of its subtypes, so subscribing to a common supertype receives a
 * whole group of events. {@link #hasSubscribers(Class)} lets a publisher skip creating events that nobody receives. A
 * subscriber that throws is logged and does not stop delivery to the others.
 *
 * @since 8.0
 */
public class ImmediateEventBus implements EventBus {

    private static final InternalLogger logger = InternalLoggerFactory.getInstance(ImmediateEventBus.class);

    private static final ImmediateEventBus NONE = new ImmediateEventBus(false);

    private final boolean accepting;

    private final CopyOnWriteArrayList<EventSubscription> subscriptions = new CopyOnWriteArrayList<>();

    /**
     * Create a new {@link ImmediateEventBus} without subscribers.
     */
    public ImmediateEventBus() {
        this(true);
    }

    private ImmediateEventBus(boolean accepting) {
        this.accepting = accepting;
    }

    /**
     * Return a shared {@link EventBus} that has no subscribers and accepts none: publishing does nothing and subscribing throws
     * {@link UnsupportedOperationException}.
     *
     * @return the shared bus without subscribers.
     */
    public static EventBus none() {
        return NONE;
    }

    @Override
    public void publish(Event event) {

        LettuceAssert.notNull(event, "Event must not be null");

        for (EventSubscription subscription : subscriptions) {
            subscription.deliver(event);
        }
    }

    @Override
    public Subscription subscribe(Consumer<Event> listener) {
        return subscribe(Event.class, listener);
    }

    @Override
    public <T extends Event> Subscription subscribe(Class<T> type, Consumer<T> listener) {

        LettuceAssert.notNull(type, "Event type must not be null");
        LettuceAssert.notNull(listener, "Listener must not be null");

        if (!accepting) {
            throw new UnsupportedOperationException("ImmediateEventBus.none() does not accept subscribers");
        }

        EventSubscription subscription = new EventSubscription(type, event -> listener.accept(type.cast(event)));
        subscriptions.add(subscription);
        return subscription;
    }

    @Override
    public boolean hasSubscribers(Class<? extends Event> type) {

        LettuceAssert.notNull(type, "Event type must not be null");

        for (EventSubscription subscription : subscriptions) {
            // a subscription for a supertype receives all events of type, one for a subtype some of them
            if (subscription.type.isAssignableFrom(type) || type.isAssignableFrom(subscription.type)) {
                return true;
            }
        }

        return false;
    }

    private class EventSubscription implements Subscription {

        final Class<? extends Event> type;

        private final Consumer<Event> listener;

        private volatile boolean closed;

        EventSubscription(Class<? extends Event> type, Consumer<Event> listener) {
            this.type = type;
            this.listener = listener;
        }

        void deliver(Event event) {

            if (closed || !type.isInstance(event)) {
                return;
            }

            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                logger.warn("Event bus listener threw while handling {}", event.getClass().getName(), e);
            }
        }

        @Override
        public void close() {

            if (closed) {
                return;
            }

            closed = true;
            subscriptions.remove(this);
        }

    }

}
