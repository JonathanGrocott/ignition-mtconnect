package com.inductiveautomation.mtconnect.gateway.connection;

import com.inductiveautomation.ignition.gateway.config.DecodedResource;
import com.inductiveautomation.ignition.gateway.config.NamedResourceHandler;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.inductiveautomation.mtconnect.common.client.HttpMtconnectClient;
import com.inductiveautomation.mtconnect.gateway.config.MtconnectConnectionResource;
import com.inductiveautomation.mtconnect.gateway.polling.MtconnectPollingService;
import com.inductiveautomation.mtconnect.common.model.MtconnectDevices;
import com.inductiveautomation.mtconnect.common.model.MtconnectDevice;
import com.inductiveautomation.ignition.common.resourcecollection.PushException;
import java.time.Instant;
import java.util.ArrayList;
import com.inductiveautomation.mtconnect.gateway.tags.IgnitionManagedTagWriter;
import com.inductiveautomation.mtconnect.gateway.tags.MtconnectTagProvider;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MtconnectConnectionManager {
    private static final String TASK_OWNER = MtconnectConnectionManager.class.getName();
    private static final String TASK_NAME = "mtconnect-connection-sync";
    private static final String POLL_TASK_PREFIX = "mtconnect-poll-";
    private static final int SYNC_INTERVAL_MS = 5000;

    private final Logger logger = LoggerFactory.getLogger(MtconnectConnectionManager.class);
    private final GatewayContext context;
    private final NamedResourceHandler<MtconnectConnectionResource> handler;
    private final Map<String, MtconnectPollingService> services = new HashMap<>();
    private final Map<String, Provider> providers = new HashMap<>();
    private final Map<String, Provider> assignments = new HashMap<>();
    private final Map<String, String> startupErrors = new HashMap<>();
    private Map<String, MtconnectConnectionResource> configs = Map.of();
    private boolean running;

    public MtconnectConnectionManager(
            GatewayContext context,
            NamedResourceHandler<MtconnectConnectionResource> handler
    ) {
        this.context = context;
        this.handler = handler;
    }

    public synchronized void startup() {
        running = true;
        syncResources();
        context.getExecutionManager().register(TASK_OWNER, TASK_NAME, this::syncResources, SYNC_INTERVAL_MS);
    }

    public synchronized void shutdown() {
        running = false;
        context.getExecutionManager().unRegister(TASK_OWNER, TASK_NAME);
        for (String name : List.copyOf(services.keySet())) {
            stopService(name);
        }
        providers.values().forEach(provider -> {
            try {
                provider.writer().shutdown(false);
            } catch (Exception ex) {
                logger.warn("Failed to shut down MTConnect tag provider {}", provider.name(), ex);
            }
        });
        providers.clear();
        assignments.clear();
        startupErrors.clear();
        configs = Map.of();
    }

    public synchronized List<ConnectionStatus> getStatusSnapshot() {
        List<ConnectionStatus> snapshot = new ArrayList<>();
        configs.forEach((name, config) -> {
            MtconnectPollingService service = services.get(name);
            snapshot.add(service == null
                    ? new ConnectionStatus(name, config.agentUrl(), config.deviceName(), config.pollIntervalMs(),
                            null, startupErrors.getOrDefault(name, "Not running"), false, false,
                            0, 0, 0, 0, null, 0, 0)
                    : service.status());
        });
        return snapshot;
    }

    public List<ConnectionConfigSnapshot> listConnectionConfigs() {
        List<ConnectionConfigSnapshot> snapshot = new ArrayList<>();
        for (DecodedResource<MtconnectConnectionResource> resource : handler.getResources()) {
            String name = resource.name();
            MtconnectConnectionResource config = resource.config();
            if (name == null || name.isBlank() || config == null) {
                continue;
            }
            snapshot.add(new ConnectionConfigSnapshot(
                    name,
                    config.agentUrl(),
                    config.deviceName(),
                    config.pollIntervalMs(),
                    config.tagProviderName()
            ));
        }
        return snapshot;
    }

    public ConnectionTestResult testConnection(String name) {
        if (name == null || name.isBlank()) {
            return new ConnectionTestResult(null, false, "Missing connection name", Instant.now().toString());
        }
        MtconnectConnectionResource config = handler.findResource(name).map(DecodedResource::config).orElse(null);
        if (config == null) {
            return new ConnectionTestResult(name, false, "Connection not found", Instant.now().toString());
        }
        try {
            HttpMtconnectClient client = new HttpMtconnectClient(config.agentUrl());
            client.probe(config.deviceName());
            return new ConnectionTestResult(name, true, "Probe succeeded", Instant.now().toString());
        } catch (Exception ex) {
            String message = ex.getMessage();
            if (message == null || message.isBlank()) {
                message = ex.getClass().getSimpleName();
            }
            return new ConnectionTestResult(name, false, message, Instant.now().toString());
        }
    }

    public ConnectionDevicesResult probeDevices(String name) {
        if (name == null || name.isBlank()) {
            return new ConnectionDevicesResult(null, false, "Missing connection name", Instant.now().toString(), List.of());
        }
        MtconnectConnectionResource config = handler.findResource(name).map(DecodedResource::config).orElse(null);
        if (config == null) {
            return new ConnectionDevicesResult(name, false, "Connection not found", Instant.now().toString(), List.of());
        }
        try {
            HttpMtconnectClient client = new HttpMtconnectClient(config.agentUrl());
            MtconnectDevices devices = client.probe(null);
            List<ConnectionDeviceInfo> deviceInfo = new ArrayList<>();
            for (MtconnectDevice device : devices.getDevices()) {
                deviceInfo.add(new ConnectionDeviceInfo(
                        device.getId(),
                        device.getName(),
                        device.getUuid(),
                        device.getDescription()
                ));
            }
            return new ConnectionDevicesResult(name, true, "Probe succeeded", Instant.now().toString(), deviceInfo);
        } catch (Exception ex) {
            String message = ex.getMessage();
            if (message == null || message.isBlank()) {
                message = ex.getClass().getSimpleName();
            }
            return new ConnectionDevicesResult(name, false, message, Instant.now().toString(), List.of());
        }
    }

    public synchronized ConnectionUpdateResult updateDeviceName(String name, String deviceName) {
        if (name == null || name.isBlank()) {
            return new ConnectionUpdateResult(null, false, "Missing connection name", Instant.now().toString());
        }
        MtconnectConnectionResource config = handler.findResource(name).map(DecodedResource::config).orElse(null);
        if (config == null) {
            return new ConnectionUpdateResult(name, false, "Connection not found", Instant.now().toString());
        }
        String sanitizedDevice = (deviceName == null || deviceName.isBlank()) ? null : deviceName;
        MtconnectConnectionResource updated = new MtconnectConnectionResource(
                config.agentUrl(),
                sanitizedDevice,
                config.pollIntervalMs(),
                config.tagProviderName()
        );
        try {
            handler.modify(name, updated).join();
            syncResources();
            return new ConnectionUpdateResult(name, true, "Device updated", Instant.now().toString());
        } catch (Exception ex) {
            Throwable cause = ex instanceof PushException ? ex : ex.getCause();
            String message = cause == null ? ex.getMessage() : cause.getMessage();
            if (message == null || message.isBlank()) {
                message = ex.getClass().getSimpleName();
            }
            return new ConnectionUpdateResult(name, false, message, Instant.now().toString());
        }
    }

    public synchronized ConnectionUpdateResult createConnection(String name, MtconnectConnectionResource config) {
        if (name == null || name.isBlank()) {
            return new ConnectionUpdateResult(null, false, "Missing connection name", Instant.now().toString());
        }
        if (config == null) {
            return new ConnectionUpdateResult(name, false, "Missing configuration", Instant.now().toString());
        }
        try {
            handler.create(name, config).join();
            syncResources();
            return new ConnectionUpdateResult(name, true, "Connection created", Instant.now().toString());
        } catch (Exception ex) {
            return buildUpdateError(name, ex);
        }
    }

    public synchronized ConnectionUpdateResult updateConnection(String name, MtconnectConnectionResource config) {
        if (name == null || name.isBlank()) {
            return new ConnectionUpdateResult(null, false, "Missing connection name", Instant.now().toString());
        }
        if (config == null) {
            return new ConnectionUpdateResult(name, false, "Missing configuration", Instant.now().toString());
        }
        try {
            handler.modify(name, config).join();
            syncResources();
            return new ConnectionUpdateResult(name, true, "Connection updated", Instant.now().toString());
        } catch (Exception ex) {
            return buildUpdateError(name, ex);
        }
    }

    public synchronized ConnectionUpdateResult deleteConnection(String name) {
        if (name == null || name.isBlank()) {
            return new ConnectionUpdateResult(null, false, "Missing connection name", Instant.now().toString());
        }
        try {
            handler.delete(name).join();
            syncResources();
            return new ConnectionUpdateResult(name, true, "Connection deleted", Instant.now().toString());
        } catch (Exception ex) {
            return buildUpdateError(name, ex);
        }
    }

    private ConnectionUpdateResult buildUpdateError(String name, Exception ex) {
        Throwable cause = ex instanceof PushException ? ex : ex.getCause();
        String message = cause == null ? ex.getMessage() : cause.getMessage();
        if (message == null || message.isBlank()) {
            message = ex.getClass().getSimpleName();
        }
        return new ConnectionUpdateResult(name, false, message, Instant.now().toString());
    }

    private synchronized void syncResources() {
        if (!running) {
            return;
        }
        Map<String, MtconnectConnectionResource> desired = new LinkedHashMap<>();
        for (DecodedResource<MtconnectConnectionResource> resource : handler.getResources()) {
            if (resource.name() != null && !resource.name().isBlank() && resource.config() != null) {
                desired.put(resource.name(), resource.config());
            }
        }

        for (String name : List.copyOf(services.keySet())) {
            if (!configs.get(name).equals(desired.get(name))) {
                stopService(name);
            }
        }
        configs = desired;
        startupErrors.keySet().retainAll(desired.keySet());

        for (String name : List.copyOf(assignments.keySet())) {
            MtconnectConnectionResource config = desired.get(name);
            Provider provider = assignments.get(name);
            if (config == null || !provider.name().equalsIgnoreCase(config.tagProviderName())) {
                try {
                    provider.tags().removeConnection(name);
                    assignments.remove(name);
                } catch (Exception ex) {
                    logger.warn("Failed to remove MTConnect tags for {}", name, ex);
                }
            }
        }
        providers.entrySet().removeIf(entry -> closeIfUnused(entry.getValue()));
        desired.forEach((name, config) -> {
            if (!services.containsKey(name)) {
                startService(name, config);
            }
        });
    }

    private boolean closeIfUnused(Provider provider) {
        if (!provider.tags().isUnused()) {
            return false;
        }
        try {
            provider.writer().shutdown(false);
            return true;
        } catch (Exception ex) {
            logger.warn("Failed to shut down MTConnect tag provider {}", provider.name(), ex);
            return false;
        }
    }

    private void startService(String name, MtconnectConnectionResource config) {
        MtconnectPollingService service = null;
        try {
            HttpMtconnectClient client = new HttpMtconnectClient(config.agentUrl());
            String providerName = config.tagProviderName();
            if (!MtconnectConnectionResource.isValidProviderName(providerName)) {
                throw new IllegalArgumentException("Invalid tag provider name");
            }
            if (config.pollIntervalMs() < 200) {
                throw new IllegalArgumentException("Poll interval must be at least 200 ms");
            }
            Provider provider = assignments.get(name);
            if (provider != null && !provider.name().equalsIgnoreCase(providerName)) {
                throw new IllegalStateException("Waiting for cleanup of provider " + provider.name());
            }
            if (provider == null) {
                provider = providers.computeIfAbsent(providerName.toLowerCase(Locale.ROOT),
                        ignored -> createProvider(providerName));
                assignments.put(name, provider);
            }

            service = new MtconnectPollingService(name, config, client, provider.tags().open(name));
            service.start();
            context.getExecutionManager().registerWithInitialDelay(
                    TASK_OWNER, POLL_TASK_PREFIX + name, service::pollOnce, config.pollIntervalMs(), 0);
            services.put(name, service);
            startupErrors.remove(name);
            logger.info("Started MTConnect connection {}", name);
        } catch (Exception ex) {
            if (service != null) {
                try {
                    service.stop();
                } catch (Exception stopError) {
                    ex.addSuppressed(stopError);
                }
            }
            String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (!message.equals(startupErrors.put(name, message))) {
                logger.warn("Failed to start MTConnect connection {}", name, ex);
            }
        }
    }

    private Provider createProvider(String name) {
        boolean alreadyExists = context.getTagManager().getTagProviderNames().stream()
                .anyMatch(name::equalsIgnoreCase);
        if (alreadyExists) {
            throw new IllegalArgumentException("Tag provider already exists and is not owned by MTConnect: " + name);
        }
        IgnitionManagedTagWriter writer = new IgnitionManagedTagWriter(context, name);
        return new Provider(name, writer, new MtconnectTagProvider(writer));
    }

    private void stopService(String name) {
        MtconnectPollingService service = services.remove(name);
        try {
            service.stop();
            logger.info("Stopped MTConnect connection {}", name);
        } catch (Exception ex) {
            logger.warn("Failed to stop MTConnect connection {}", name, ex);
        } finally {
            context.getExecutionManager().unRegister(TASK_OWNER, POLL_TASK_PREFIX + name, true);
        }
    }

    private record Provider(String name, IgnitionManagedTagWriter writer, MtconnectTagProvider tags) {}
}
