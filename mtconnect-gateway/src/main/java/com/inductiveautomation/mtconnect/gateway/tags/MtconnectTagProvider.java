package com.inductiveautomation.mtconnect.gateway.tags;

import com.inductiveautomation.ignition.common.tags.paths.parser.TagPathParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

public class MtconnectTagProvider {
    private final ManagedTagWriter writer;
    private final Map<String, ConnectionTags> connections = new HashMap<>();

    public MtconnectTagProvider(ManagedTagWriter writer) {
        this.writer = writer;
    }

    public synchronized ConnectionTags open(String name) {
        return connections.computeIfAbsent(name, ConnectionTags::new);
    }

    public synchronized void removeConnection(String name) {
        ConnectionTags tags = connections.get(name);
        if (tags != null) {
            tags.reconcile(List.of());
            connections.remove(name);
        }
    }

    public synchronized boolean isUnused() {
        return connections.isEmpty();
    }

    public final class ConnectionTags {
        private final String name;
        private final Map<String, TagDefinition> definitions = new LinkedHashMap<>();
        private final Set<String> pending = new HashSet<>();
        private final Map<String, TagUpdate> lastValues = new HashMap<>();
        private boolean initialized;

        private ConnectionTags(String name) {
            this.name = name;
        }

        public void initialize(List<TagDefinition> statusTags) {
            synchronized (MtconnectTagProvider.this) {
                if (!initialized) {
                    reconcile(statusTags);
                    initialized = true;
                }
                lastValues.clear();
            }
        }

        public void reconcile(List<TagDefinition> proposed) {
            synchronized (MtconnectTagProvider.this) {
                Map<String, TagDefinition> desired = validatePaths(proposed);
                for (String key : List.copyOf(definitions.keySet())) {
                    if (!desired.containsKey(key)) {
                        writer.removeTag(definitions.get(key).getPath());
                        definitions.remove(key);
                        pending.remove(key);
                        lastValues.remove(key);
                    }
                }
                desired.forEach((key, definition) -> {
                    TagDefinition existing = definitions.get(key);
                    boolean configure = existing == null || existing.getValueType() != definition.getValueType();
                    if (configure || !Objects.equals(existing.getDataItemId(), definition.getDataItemId())) {
                        lastValues.remove(key);
                    }
                    TagDefinition resolved = definition;
                    if (existing != null && !existing.getPath().equals(definition.getPath())) {
                        resolved = new TagDefinition(existing.getPath(), definition.getValueType(),
                                definition.getUnits(), definition.getDescription(), definition.getDataItemId());
                    }
                    definitions.put(key, resolved);
                    if (configure || pending.contains(key)) {
                        // Reserve the path across retries if the writer fails after creating the tag.
                        pending.add(key);
                        writer.configureTag(resolved);
                        pending.remove(key);
                    }
                });
            }
        }

        public void publish(List<TagUpdate> observations, List<TagDefinition> dataTags, List<TagUpdate> status) {
            synchronized (MtconnectTagProvider.this) {
                Map<String, TagUpdate> observed = new LinkedHashMap<>();
                for (TagUpdate observation : observations) {
                    String key = pathKey(observation.getPath());
                    String path = definitions.get(key).getPath();
                    observed.put(key, path.equals(observation.getPath()) ? observation
                            : new TagUpdate(path, observation.getValue(), observation.getTimestamp(),
                                    observation.getQualityState()));
                }
                for (TagDefinition definition : dataTags) {
                    String path = definition.getPath();
                    String key = pathKey(path);
                    if (!observed.containsKey(key)) {
                        observed.put(key, withQuality(key, definitions.get(key).getPath(), TagQualityState.STALE));
                    }
                }
                List<TagUpdate> updates = new ArrayList<>(observed.values());
                updates.addAll(status);
                writer.updateTags(updates);
                lastValues.putAll(observed);
            }
        }

        public void disconnected(List<TagUpdate> status) {
            synchronized (MtconnectTagProvider.this) {
                List<TagUpdate> updates = new ArrayList<>(status);
                definitions.forEach((key, definition) -> {
                    if (definition.getDataItemId() != null && !pending.contains(key)) {
                        updates.add(withQuality(key, definition.getPath(), TagQualityState.NOT_CONNECTED));
                    }
                });
                writer.updateTags(updates);
            }
        }

        private TagUpdate withQuality(String key, String path, TagQualityState quality) {
            TagUpdate previous = lastValues.get(key);
            return new TagUpdate(path, previous == null ? null : previous.getValue(),
                    previous == null ? null : previous.getTimestamp(), quality);
        }

        private Map<String, TagDefinition> validatePaths(List<TagDefinition> proposed) {
            TreeMap<String, String> owners = new TreeMap<>();
            connections.values().forEach(connection -> {
                if (connection != this) {
                    connection.definitions.keySet().forEach(key -> owners.put(key, connection.name));
                }
            });

            Map<String, TagDefinition> desired = new LinkedHashMap<>();
            for (TagDefinition definition : proposed) {
                String path = definition.getPath();
                String key = pathKey(path);
                String conflict = owners.get(key);
                for (int slash = key.lastIndexOf('/'); conflict == null && slash >= 0;
                        slash = key.lastIndexOf('/', slash - 1)) {
                    conflict = owners.get(key.substring(0, slash));
                }
                if (conflict == null) {
                    String child = owners.ceilingKey(key + "/");
                    if (child != null && child.startsWith(key + "/")) {
                        conflict = owners.get(child);
                    }
                }
                if (conflict != null) {
                    throw new IllegalArgumentException("Tag path collision at " + path
                            + " with connection " + conflict);
                }
                owners.put(key, name);
                desired.put(key, definition);
            }
            return desired;
        }
    }

    private static String pathKey(String path) {
        try {
            var parsed = TagPathParser.parse(path);
            if (parsed.getProperty() != null || parsed.getPathLength() == 0) {
                throw new IllegalArgumentException("Invalid managed tag path: " + path);
            }
            List<String> components = new ArrayList<>(parsed.getPathLength());
            for (int index = 0; index < parsed.getPathLength(); index++) {
                components.add(parsed.getPathComponent(index));
            }
            return String.join("/", components).toLowerCase(Locale.ROOT);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid managed tag path: " + path, ex);
        }
    }
}
