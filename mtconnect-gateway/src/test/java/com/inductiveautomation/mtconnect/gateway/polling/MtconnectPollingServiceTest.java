package com.inductiveautomation.mtconnect.gateway.polling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.inductiveautomation.mtconnect.common.client.MtconnectClient;
import com.inductiveautomation.mtconnect.common.model.MtconnectDevices;
import com.inductiveautomation.mtconnect.common.model.MtconnectStreams;
import com.inductiveautomation.mtconnect.common.parser.MtconnectXmlParser;
import com.inductiveautomation.mtconnect.gateway.config.MtconnectConnectionResource;
import com.inductiveautomation.mtconnect.gateway.tags.ManagedTagWriter;
import com.inductiveautomation.mtconnect.gateway.tags.MtconnectTagProvider;
import com.inductiveautomation.mtconnect.gateway.tags.TagDefinition;
import com.inductiveautomation.mtconnect.gateway.tags.TagQualityState;
import com.inductiveautomation.mtconnect.gateway.tags.TagUpdate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class MtconnectPollingServiceTest {
    private static final String PROVIDER = "MTConnect";
    private static final String PATH = "[" + PROVIDER + "]/Machine/";
    private static final String TIMESTAMP = "2026-01-01T02:03:04.567Z";
    private static final String SPEED = item("speed", "Speed", "SAMPLE");
    private static final String LOAD = item("load", "Load", "SAMPLE");
    private final MutableClock clock = new MutableClock();
    private final RecordingWriter writer = new RecordingWriter();
    private final MtconnectTagProvider provider = new MtconnectTagProvider(writer);
    private final Agent agent = new Agent();
    private final MtconnectPollingService service = service("Machine", agent);

    @Test
    void publishesSourceTimeAndDistinguishesUnavailableFromInvalidValues() {
        agent.items = SPEED + LOAD + item("execution", "Execution", "EVENT") + item("system", "System", "CONDITION");
        agent.observations = """
                <Samples>%s%s</Samples>
                <Events><Execution dataItemId="execution" timestamp="%s">UNAVAILABLE</Execution></Events>
                <Condition>
                  <Warning dataItemId="system" nativeCode="B" sequence="3" timestamp="%s">Warn</Warning>
                  <Fault dataItemId="system" nativeCode="A" sequence="2" timestamp="%s">Fault</Fault>
                </Condition>
                """.formatted(observation("speed", "UNAVAILABLE"), observation("load", "not numeric"),
                        TIMESTAMP, TIMESTAMP, TIMESTAMP);
        service.start();
        assertEquals(0, agent.probes);
        assertEquals(0, agent.currents);
        service.pollOnce();

        assertEquals(Instant.parse(TIMESTAMP), writer.values.get(PATH + "Speed").getTimestamp());
        assertQuality("Speed", TagQualityState.UNAVAILABLE);
        assertNull(writer.values.get(PATH + "Speed").getValue());
        assertQuality("Execution", TagQualityState.UNAVAILABLE);
        assertQuality("Load", TagQualityState.INVALID_VALUE);
        assertQuality("System", TagQualityState.BAD);
        assertEquals("FAULT A: Fault\nWARNING B: Warn", writer.values.get(PATH + "System").getValue());
        assertEquals(4, service.status().lastObservedTagCount());
    }

    @Test
    void marksMissingObservationsStaleAndRecoversAfterAnInvalidResponse() {
        service.start();
        service.pollOnce();
        assertQuality("Speed", TagQualityState.GOOD);
        assertEquals(40.0, writer.values.get(PATH + "Speed").getValue());

        agent.observations = "";
        service.pollOnce();
        assertQuality("Speed", TagQualityState.STALE);
        assertEquals(40.0, writer.values.get(PATH + "Speed").getValue());
        assertEquals(0, service.status().lastObservedTagCount());

        agent.currentOverride = "<html><body>Proxy login</body></html>";
        service.pollOnce();
        assertFalse(service.status().connected());
        assertEquals(1, service.status().failureCount());
        assertQuality("Speed", TagQualityState.NOT_CONNECTED);
        assertEquals(Instant.parse(TIMESTAMP), writer.values.get(PATH + "Speed").getTimestamp());
        service.pollOnce();
        assertEquals(3, agent.currents);

        clock.advance(2_000);
        agent.currentOverride = null;
        agent.observations = samples("speed", "80");
        service.pollOnce();
        assertEquals(2, agent.probes);
        assertTrue(service.status().connected());
        assertEquals(0, service.status().failureCount());
        assertEquals(0.0, writer.values.get("[" + PROVIDER + "]/_status/Machine/FailureCount").getValue());
        assertEquals(80.0, writer.values.get(PATH + "Speed").getValue());
    }

    @Test
    void reconcilesModelChangesAndAgentRestarts() {
        service.start();
        service.pollOnce();
        agent.revision = "2026-01-02T00:00:00Z";
        agent.items = SPEED + LOAD;
        agent.observations = samples("load", "75");
        service.pollOnce();
        assertEquals(2, agent.probes);
        assertQuality("Speed", TagQualityState.STALE);
        assertEquals(75.0, writer.values.get(PATH + "Load").getValue());
        assertEquals(1, writer.configures.get(PATH + "Speed"));

        agent.instance++;
        agent.items = LOAD;
        service.pollOnce();
        assertEquals(3, agent.probes);
        assertFalse(writer.definitions.containsKey(PATH + "Speed"));
        assertEquals(1, service.status().totalTagCount());
    }

    @Test
    void refreshesLegacyModelForAnUnknownItemAndReportsUnmappedObservations() {
        agent.revision = null;
        service.start();
        service.pollOnce();
        agent.items = SPEED + LOAD;
        agent.observations = samples("load", "75");
        service.pollOnce();
        assertEquals(1, agent.probes);
        assertTrue(service.status().lastError().contains("no matching data item"));

        clock.advance(5_000);
        service.pollOnce();
        assertEquals(2, agent.probes);
        assertNull(service.status().lastError());
        assertQuality("Load", TagQualityState.GOOD);

        agent.items = LOAD;
        clock.advance(60_000);
        service.pollOnce();
        assertFalse(writer.definitions.containsKey(PATH + "Speed"));
    }

    @Test
    void preservesDisjointPathsInSharedProviderAndBlocksConflictingPaths() {
        service.start();
        service.pollOnce();
        Agent otherAgent = new Agent();
        otherAgent.device = "Other";
        otherAgent.observations = samples("speed", "77");
        MtconnectPollingService other = service("Other", otherAgent);
        other.start();
        other.pollOnce();
        assertEquals(77.0, writer.values.get("[" + PROVIDER + "]/Other/Speed").getValue());

        otherAgent.device = "machine";
        otherAgent.instance++;
        other.pollOnce();
        assertFalse(other.status().connected());
        assertTrue(other.status().lastError().contains("Tag path collision"));
        assertEquals(40.0, writer.values.get(PATH + "Speed").getValue());
        assertQuality("Speed", TagQualityState.GOOD);

        other.stop();
        provider.removeConnection("Other");
        assertFalse(writer.definitions.containsKey("[" + PROVIDER + "]/Other/Speed"));
        assertTrue(writer.definitions.containsKey(PATH + "Speed"));
    }

    @Test
    void blocksAmbiguousPathsWithinOneModel() {
        agent.items = SPEED + item("second", "speed", "SAMPLE");
        service.start();
        service.pollOnce();
        assertTrue(service.status().lastError().contains("Tag path collision"));
        assertFalse(writer.definitions.containsKey(PATH + "Speed"));

        var collidingStatus = service("Machine A", new Agent());
        collidingStatus.start();
        assertThrows(IllegalArgumentException.class, () -> service("Machine_A", new Agent()).start());
    }

    @Test
    void retriesAPartiallyConfiguredTagWithoutGivingItsPathToAnotherConnection() {
        writer.failAfterConfigure = PATH + "Speed";
        service.start();
        service.pollOnce();
        assertFalse(service.status().connected());
        assertNull(writer.values.get(PATH + "Speed"));

        var other = service("Other", new Agent());
        other.start();
        other.pollOnce();
        assertTrue(other.status().lastError().contains("Tag path collision"));
        assertNull(writer.values.get(PATH + "Speed"));

        clock.advance(2_000);
        service.pollOnce();
        assertTrue(service.status().connected());
        assertEquals(2, writer.configures.get(PATH + "Speed"));
        assertQuality("Speed", TagQualityState.GOOD);
    }

    @Test
    void preservesTagPathWhenModelChangesOnlyItsCase() {
        service.start();
        service.pollOnce();
        agent.items = item("speed", "speed", "SAMPLE");
        agent.revision = "2026-01-02T00:00:00Z";
        agent.observations = samples("speed", "55");
        service.pollOnce();
        assertEquals(1, writer.configures.get(PATH + "Speed"));
        assertEquals(55.0, writer.values.get(PATH + "Speed").getValue());
    }

    @Test
    void stoppedPollCannotPublishOverItsReplacement() throws InterruptedException {
        service.start();
        service.pollOnce();
        agent.observations = samples("speed", "55");
        agent.requestEntered = new CountDownLatch(1);
        agent.requestReleased = new CountDownLatch(1);
        Thread oldPoll = new Thread(service::pollOnce);
        oldPoll.start();
        try {
            assertTrue(agent.requestEntered.await(5, TimeUnit.SECONDS));
            service.stop();
            Agent replacementAgent = new Agent();
            replacementAgent.observations = samples("speed", "88");
            var replacement = service("Machine", replacementAgent);
            replacement.start();
            replacement.pollOnce();
        } finally {
            agent.requestReleased.countDown();
            oldPoll.join(5_000);
        }
        assertFalse(oldPoll.isAlive());
        assertEquals(88.0, writer.values.get(PATH + "Speed").getValue());
        assertEquals(1, writer.configures.get(PATH + "Speed"));
    }

    private MtconnectPollingService service(String name, Agent source) {
        var config = new MtconnectConnectionResource("http://localhost:5000", null, 1000, PROVIDER);
        return new MtconnectPollingService(name, config, source, provider.open(name), clock);
    }

    private void assertQuality(String name, TagQualityState quality) {
        assertEquals(quality, writer.values.get(PATH + name).getQualityState());
    }

    private static String item(String id, String name, String category) {
        return "<DataItem id=\"%s\" name=\"%s\" type=\"%s\" category=\"%s\"/>"
                .formatted(id, name, name, category);
    }

    private static String observation(String id, String value) {
        return "<Value dataItemId=\"%s\" timestamp=\"%s\">%s</Value>".formatted(id, TIMESTAMP, value);
    }

    private static String samples(String id, String value) {
        return "<Samples>" + observation(id, value) + "</Samples>";
    }

    private static final class RecordingWriter implements ManagedTagWriter {
        private final Map<String, TagDefinition> definitions = new HashMap<>();
        private final Map<String, TagUpdate> values = new HashMap<>();
        private final Map<String, Integer> configures = new HashMap<>();
        private String failAfterConfigure;

        @Override
        public void configureTag(TagDefinition tag) {
            definitions.put(tag.getPath(), tag);
            configures.merge(tag.getPath(), 1, Integer::sum);
            if (tag.getPath().equals(failAfterConfigure)) {
                failAfterConfigure = null;
                throw new IllegalStateException("Tag configure interrupted");
            }
        }

        @Override
        public void updateTags(List<TagUpdate> updates) {
            updates.forEach(update -> {
                assertTrue(definitions.containsKey(update.getPath()), update.getPath());
                values.put(update.getPath(), update);
            });
        }

        @Override
        public void removeTag(String path) {
            definitions.remove(path);
            values.remove(path);
        }
    }

    private static final class Agent implements MtconnectClient {
        private final MtconnectXmlParser parser = new MtconnectXmlParser();
        private String device = "Machine";
        private String items = SPEED;
        private String observations = samples("speed", "40");
        private String currentOverride;
        private String revision = "2026-01-01T00:00:00Z";
        private int instance = 1;
        private int probes;
        private int currents;
        private CountDownLatch requestEntered;
        private CountDownLatch requestReleased;

        @Override
        public MtconnectDevices probe(String deviceName) {
            probes++;
            return parser.parseDevices("""
                    <MTConnectDevices>%s<Devices>
                      <Device id="device" name="%s"><DataItems>%s</DataItems></Device>
                    </Devices></MTConnectDevices>
                    """.formatted(header(), device, items));
        }

        @Override
        public MtconnectStreams current(String deviceName, Long at) {
            currents++;
            if (requestEntered != null) {
                requestEntered.countDown();
                try {
                    assertTrue(requestReleased.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
            return parser.parseStreams(currentOverride == null ? """
                    <MTConnectStreams>%s<Streams>
                      <DeviceStream name="%s"><ComponentStream componentId="device">%s</ComponentStream></DeviceStream>
                    </Streams></MTConnectStreams>
                    """.formatted(header(), device, observations) : currentOverride);
        }

        private String header() {
            String modelTime = revision == null ? "" : " deviceModelChangeTime=\"" + revision + "\"";
            return "<Header instanceId=\"" + instance + "\"" + modelTime + "/>";
        }

        @Override
        public MtconnectStreams sample(String deviceName, Long from, Integer count) {
            throw new AssertionError("Snapshot polling should not call /sample");
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T03:00:00Z");

        private void advance(long millis) {
            now = now.plusMillis(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
