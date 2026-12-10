package io.lettuce.core.observability;

import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.lettuce.core.metrics.CommandLatencyRecorder;

/**
 * Feeds the existing {@link CommandLatencyRecorder} (the built-in collector or {@code MicrometerCommandLatencyRecorder}) from
 * the observation, in place of the per-connection {@code LatencyMeteredCommand}. Records once per command, consistent with the
 * new metrics: latencies are measured from the first write, the first response is the first byte of the final reply, and the
 * addresses are those of the node that answered. As before, only commands that received a reply are recorded (a server error
 * reply counts; a timeout or cancel without reply does not).
 * <p>
 * PoC of the target architecture.
 */
final class LatencyRecorderListener implements CommandListener {

    private final CommandLatencyRecorder recorder;

    LatencyRecorderListener(CommandLatencyRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        record(event.getObservationContext());
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        record(event.getObservationContext());
    }

    private void record(ObservationContext context) {

        if (context == null || context.getFirstWriteNanos() == 0 || context.getFirstResponseNanos() == 0
                || context.getRemoteAddress() == null || context.getLocalAddress() == null) {
            return;
        }

        long firstResponse = context.getFirstResponseNanos() - context.getFirstWriteNanos();
        long completion = System.nanoTime() - context.getFirstWriteNanos();

        recorder.recordCommandLatency(context.getLocalAddress(), context.getRemoteAddress(), context.getCommand(),
                firstResponse, completion);
    }

}
