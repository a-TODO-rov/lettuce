package io.lettuce.core.observability;

import io.lettuce.core.event.command.CommandWrittenEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.tracing.Tracer;
import io.lettuce.core.tracing.Tracing;

/**
 * Turns command events into spans through the existing {@link Tracing} SPI, so Brave, Micrometer Tracing and OTel's Lettuce
 * library keep working unchanged. One span per command: it starts at the first write (where spans start today) and finishes on
 * completion; a retry or redirection adds an annotation instead of a second span.
 * <p>
 * PoC of the target architecture.
 */
final class TracingCommandListener implements CommandListener {

    private static final String SPAN = TracingCommandListener.class.getName() + ".span";

    private final Tracing tracing;

    TracingCommandListener(Tracing tracing) {
        this.tracing = tracing;
    }

    @Override
    public void commandWritten(CommandWrittenEvent event) {

        ObservationContext observation = event.getObservationContext();

        if (event.getAttempt() > 1) {

            Tracer.Span span = (Tracer.Span) event.getContext().get(SPAN);
            if (span != null) {
                span.annotate("redis.attempt." + event.getAttempt());
            }
            return;
        }

        Tracer tracer = tracing.getTracerProvider().getTracer();
        Tracer.Span span = observation.getParentTraceContext() != null ? tracer.nextSpan(observation.getParentTraceContext())
                : tracer.nextSpan();
        span.name(event.getCommand().getType().toString());
        span.remoteEndpoint(tracing.createEndpoint(observation.getRemoteAddress()));
        // the span registers its own completion callback (error tag, finish) on the observed command
        span.start(observation.getObservedCommand());
        event.getContext().put(SPAN, span);
    }

}
