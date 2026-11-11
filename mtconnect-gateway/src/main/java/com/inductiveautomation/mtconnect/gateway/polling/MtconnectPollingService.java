package com.inductiveautomation.mtconnect.gateway.polling;

import com.inductiveautomation.mtconnect.common.client.MtconnectClient;
import com.inductiveautomation.mtconnect.common.model.MtconnectHeader;
import com.inductiveautomation.mtconnect.common.model.MtconnectStreams;
import com.inductiveautomation.mtconnect.gateway.config.MtconnectConnectionResource;
import com.inductiveautomation.mtconnect.gateway.connection.ConnectionStatus;
import com.inductiveautomation.mtconnect.gateway.tags.MtconnectTagProvider.ConnectionTags;
import com.inductiveautomation.mtconnect.gateway.tags.TagDefinition;
import com.inductiveautomation.mtconnect.gateway.tags.TagMapper;
import com.inductiveautomation.mtconnect.gateway.tags.TagPathBuilder;
import com.inductiveautomation.mtconnect.gateway.tags.TagQualityState;
import com.inductiveautomation.mtconnect.gateway.tags.TagUpdate;
import com.inductiveautomation.mtconnect.gateway.tags.TagValueType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MtconnectPollingService {
    private static final int MAX_BACKOFF_MS = 60_000;
    private static final int MODEL_REFRESH_MS = 60_000;
    private static final int UNKNOWN_ITEM_REFRESH_MS = 5_000;
    private static final Map<String, TagValueType> STATUS_TYPES = Map.of(
            "LastPollTime", TagValueType.STRING,
            "LastError", TagValueType.STRING,
            "Connected", TagValueType.BOOLEAN,
            "UptimeSeconds", TagValueType.FLOAT,
            "FailureCount", TagValueType.FLOAT,
            "BackoffRemainingSeconds", TagValueType.FLOAT,
            "BackoffUntilEpochMs", TagValueType.FLOAT,
            "LastSuccessTime", TagValueType.STRING
    );

    private final Logger logger = LoggerFactory.getLogger(MtconnectPollingService.class);
    private final String name;
    private final MtconnectConnectionResource config;
    private final MtconnectClient client;
    private final ConnectionTags tags;
    private final Clock clock;
    private final TagPathBuilder pathBuilder = new TagPathBuilder();
    private final String statusRoot;
    private final List<TagDefinition> statusDefinitions;
    private final AtomicBoolean polling = new AtomicBoolean();
    private volatile boolean running;
    private Model model;
    private String lastPollTime;
    private String lastError;
    private String lastSuccessTime;
    private Instant connectedSince;
    private long backoffUntil;
    private int failureCount;
    private int observedCount;

    public MtconnectPollingService(String name, MtconnectConnectionResource config,
            MtconnectClient client, ConnectionTags tags) {
        this(name, config, client, tags, Clock.systemUTC());
    }

    MtconnectPollingService(String name, MtconnectConnectionResource config,
            MtconnectClient client, ConnectionTags tags, Clock clock) {
        this.name = name;
        this.config = config;
        this.client = client;
        this.tags = tags;
        this.clock = clock;
        statusRoot = name.replaceAll("[^a-zA-Z0-9_-]", "_");
        statusDefinitions = STATUS_TYPES.entrySet().stream()
                .map(entry -> new TagDefinition(statusPath(entry.getKey()), entry.getValue(), null, null, null))
                .toList();
    }

    public synchronized void start() {
        tags.initialize(statusDefinitions);
        running = true;
    }

    public synchronized void stop() {
        if (running) {
            running = false;
            connectedSince = null;
            observedCount = 0;
            tags.disconnected(statusUpdates());
        }
    }

    public synchronized ConnectionStatus status() {
        return new ConnectionStatus(name, config.agentUrl(), config.deviceName(), config.pollIntervalMs(),
                lastPollTime, lastError, running, connectedSince != null, uptimeSeconds(),
                backoffUntil, backoffRemainingSeconds(), failureCount, lastSuccessTime,
                model == null ? 0 : model.definitions().size(), observedCount);
    }

    public void pollOnce() {
        if (!running || !polling.compareAndSet(false, true)) {
            return;
        }
        try {
            boolean recovering;
            synchronized (this) {
                if (!running) {
                    return;
                }
                if (clock.millis() < backoffUntil) {
                    tags.publish(List.of(), List.of(), List.of(
                            statusUpdate("BackoffRemainingSeconds", (double) backoffRemainingSeconds())));
                    return;
                }
                lastPollTime = clock.instant().toString();
                recovering = connectedSince == null;
            }

            MtconnectStreams streams = client.current(config.deviceName(), null);
            if (!running) {
                return;
            }
            Model previous = model;
            Model next = previous;
            if (recovering || needsProbe(previous, streams)) {
                next = probe(streams);
            }
            TagMapper.UpdateBatch batch = next.mapper().buildUpdates(streams);
            if (batch.unknownCount() > 0 && next == previous
                    && clock.millis() - previous.probedAt() >= UNKNOWN_ITEM_REFRESH_MS && running) {
                next = probe(streams);
                batch = next.mapper().buildUpdates(streams);
            }
            publish(next, batch);
        } catch (Exception ex) {
            pollFailed(ex);
        } finally {
            polling.set(false);
        }
    }

    private boolean needsProbe(Model previous, MtconnectStreams streams) {
        return previous == null || modelChanged(previous.header(), streams.getHeader())
                || clock.millis() - previous.probedAt() >= MODEL_REFRESH_MS;
    }

    private Model probe(MtconnectStreams streams) {
        var devices = client.probe(config.deviceName());
        if (modelChanged(streams.getHeader(), devices.getHeader())) {
            throw new IllegalStateException("Agent model changed during polling");
        }
        TagMapper mapper = new TagMapper(pathBuilder, config.tagProviderName());
        return new Model(mapper, mapper.buildDefinitions(devices), streams.getHeader(), clock.millis());
    }

    private static boolean modelChanged(MtconnectHeader previous, MtconnectHeader current) {
        return changed(previous.getInstanceId(), current.getInstanceId())
                || changed(previous.getDeviceModelChangeTime(), current.getDeviceModelChangeTime());
    }

    private static boolean changed(Object previous, Object current) {
        return previous != null && current != null && !previous.equals(current);
    }

    private synchronized void publish(Model next, TagMapper.UpdateBatch batch) {
        if (!running) {
            return;
        }
        if (next != model) {
            List<TagDefinition> definitions = new ArrayList<>(statusDefinitions);
            definitions.addAll(next.definitions());
            tags.reconcile(definitions);
            model = next;
        }

        Instant now = clock.instant();
        if (connectedSince == null) {
            connectedSince = now;
        }
        String previousSuccess = lastSuccessTime;
        lastSuccessTime = now.toString();
        lastError = batch.unknownCount() == 0 ? null
                : batch.unknownCount() + " observations have no matching data item in /probe";
        observedCount = batch.updates().size();
        try {
            tags.publish(batch.updates(), model.definitions(), statusUpdates(0, 0));
        } catch (RuntimeException ex) {
            lastSuccessTime = previousSuccess;
            throw ex;
        }
        failureCount = 0;
        backoffUntil = 0;
    }

    private synchronized void pollFailed(Exception ex) {
        if (!running) {
            return;
        }
        String message = ex.getMessage();
        lastError = message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
        connectedSince = null;
        observedCount = 0;
        failureCount = Math.min(failureCount + 1, 8);
        long delay = config.pollIntervalMs() * (1L << Math.min(failureCount, 6));
        backoffUntil = clock.millis() + Math.min(delay, MAX_BACKOFF_MS);
        try {
            tags.disconnected(statusUpdates());
        } catch (RuntimeException updateError) {
            logger.warn("Could not update failed MTConnect connection {} status", name, updateError);
        }
        logger.debug("MTConnect poll failed for {}", name, ex);
    }

    private List<TagUpdate> statusUpdates() {
        return statusUpdates(failureCount, backoffUntil);
    }

    private List<TagUpdate> statusUpdates(int failures, long retryAt) {
        return List.of(
                statusUpdate("LastPollTime", lastPollTime),
                statusUpdate("LastSuccessTime", lastSuccessTime),
                statusUpdate("LastError", lastError),
                statusUpdate("Connected", connectedSince != null),
                statusUpdate("UptimeSeconds", (double) uptimeSeconds()),
                statusUpdate("FailureCount", (double) failures),
                statusUpdate("BackoffRemainingSeconds", (double) remainingSeconds(retryAt)),
                statusUpdate("BackoffUntilEpochMs", (double) retryAt)
        );
    }

    private TagUpdate statusUpdate(String name, Object value) {
        return new TagUpdate(statusPath(name), value, null, TagQualityState.GOOD);
    }

    private String statusPath(String leaf) {
        return pathBuilder.buildPath(config.tagProviderName(), List.of("_status", statusRoot, leaf));
    }

    private long uptimeSeconds() {
        return connectedSince == null ? 0 : Math.max(0, Duration.between(connectedSince, clock.instant()).toSeconds());
    }

    private long backoffRemainingSeconds() {
        return remainingSeconds(backoffUntil);
    }

    private long remainingSeconds(long retryAt) {
        return Math.max(0, (retryAt - clock.millis() + 999) / 1000);
    }

    private record Model(TagMapper mapper, List<TagDefinition> definitions, MtconnectHeader header, long probedAt) {}
}
