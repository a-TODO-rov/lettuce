package io.lettuce.core.observability;

import static io.lettuce.TestTags.INTEGRATION_TEST;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.ReadFrom;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.event.command.CommandBaseEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.lettuce.core.event.command.CommandWrittenEvent;
import io.lettuce.core.masterreplica.MasterReplica;
import io.lettuce.core.masterreplica.StatefulRedisMasterReplicaConnection;
import io.lettuce.core.metrics.CommandLatencyRecorder;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.test.settings.TestSettings;

/**
 * PoC: a Master/Replica connection whose only telemetry is a client {@link CommandListener} (no tracing, no metrics, latency
 * recorder off). {@code MasterReplicaChannelWriter} dispatches through each node's own connection, whose writer chain has the
 * client's {@code CommandListenerWriter}, so the node connection observes the command.
 */
@Tag(INTEGRATION_TEST)
class ObservabilityPocMasterReplicaIntegrationTests {

    @Test
    void clientListenerAloneGetsOneEventSetPerCommand() {

        ClientResources resources = ClientResources.builder().commandLatencyRecorder(CommandLatencyRecorder.disabled()).build();
        RedisClient client = RedisClient.create(resources);

        Queue<String> events = new LinkedBlockingQueue<>();
        client.addListener(new CommandListener() {

            @Override
            public void commandStarted(CommandStartedEvent event) {
                record("started", event);
            }

            @Override
            public void commandWritten(CommandWrittenEvent event) {
                record("written", event);
            }

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                record("succeeded", event);
            }

            private void record(String what, CommandBaseEvent event) {
                String type = event.getCommand().getType().toString();
                if (type.equals("SET") || type.equals("GET")) {
                    events.add(type + " " + what + " observed=" + (event.getObservationContext() != null));
                }
            }

        });

        List<RedisURI> nodes = Arrays.asList(RedisURI.create(TestSettings.host(), TestSettings.port(3)),
                RedisURI.create(TestSettings.host(), TestSettings.port(4)));
        StatefulRedisMasterReplicaConnection<String, String> connection = MasterReplica.connect(client, StringCodec.UTF8,
                nodes);
        connection.setReadFrom(ReadFrom.UPSTREAM);

        connection.sync().set("poc:mr", "v");
        connection.sync().get("poc:mr");

        List<String> seen = events.stream().collect(Collectors.toList());
        System.out.println("===== Master/Replica, client listener only =====");
        seen.forEach(System.out::println);

        assertThat(seen).containsExactly("SET started observed=true", "SET written observed=true",
                "SET succeeded observed=true", "GET started observed=true", "GET written observed=true",
                "GET succeeded observed=true");

        connection.close();
        client.shutdown();
        resources.shutdown();
    }

}
