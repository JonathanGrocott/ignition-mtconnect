package com.inductiveautomation.mtconnect.gateway.tags;

import com.inductiveautomation.mtconnect.common.model.MtconnectComponent;
import com.inductiveautomation.mtconnect.common.model.MtconnectDataItem;
import com.inductiveautomation.mtconnect.common.model.MtconnectDataItemCategory;
import com.inductiveautomation.mtconnect.common.model.MtconnectDevice;
import com.inductiveautomation.mtconnect.common.model.MtconnectDevices;
import com.inductiveautomation.mtconnect.common.model.MtconnectObservation;
import com.inductiveautomation.mtconnect.common.model.MtconnectStreams;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class TagMapper {
    private final TagPathBuilder pathBuilder;
    private final String providerName;
    private final Map<String, TagDefinition> dataItemIndex = new HashMap<>();

    public TagMapper(TagPathBuilder pathBuilder, String providerName) {
        this.pathBuilder = pathBuilder == null ? new TagPathBuilder() : pathBuilder;
        this.providerName = providerName;
    }

    public List<TagDefinition> buildDefinitions(MtconnectDevices devices) {
        dataItemIndex.clear();
        List<TagDefinition> definitions = new ArrayList<>();
        if (devices == null || devices.getDevices().isEmpty()) {
            return definitions;
        }
        for (MtconnectDevice device : devices.getDevices()) {
            List<String> basePath = new ArrayList<>();
            basePath.add(device.getName() == null ? "Device" : device.getName());
            addDataItems(definitions, basePath, device.getDataItems(), device.getDescription());
            for (MtconnectComponent component : device.getComponents()) {
                addComponent(definitions, basePath, component);
            }
        }
        return definitions;
    }

    public UpdateBatch buildUpdates(MtconnectStreams streams) {
        Map<TagDefinition, List<MtconnectObservation>> byTag = new LinkedHashMap<>();
        int unknown = 0;
        for (var device : streams.getDeviceStreams()) {
            for (var component : device.getComponentStreams()) {
                for (var observation : component.getObservations()) {
                    TagDefinition definition = dataItemIndex.get(observation.getDataItemId());
                    if (definition == null) {
                        unknown++;
                    } else {
                        byTag.computeIfAbsent(definition, ignored -> new ArrayList<>()).add(observation);
                    }
                }
            }
        }

        List<TagUpdate> updates = new ArrayList<>(byTag.size());
        byTag.forEach((definition, observations) -> updates.add(toUpdate(definition, observations)));
        return new UpdateBatch(updates, unknown);
    }

    public record UpdateBatch(List<TagUpdate> updates, int unknownCount) {}

    private TagUpdate toUpdate(TagDefinition definition, List<MtconnectObservation> observations) {
        MtconnectObservation latest = observations.stream()
                .max(Comparator.comparing(MtconnectObservation::getSequence,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElseThrow();
        Object value;
        TagQualityState quality;
        if (latest.getCategory() == MtconnectDataItemCategory.CONDITION) {
            List<MtconnectObservation> active = observations.stream()
                    .filter(item -> conditionRank(item) >= 2)
                    .sorted(Comparator.comparingInt(TagMapper::conditionRank).reversed()
                            .thenComparing(TagMapper::conditionMessage))
                    .toList();
            if (active.isEmpty()) {
                value = latest.getValue();
                quality = switch (conditionRank(latest)) {
                    case 1 -> TagQualityState.GOOD;
                    case 0 -> TagQualityState.UNAVAILABLE;
                    default -> TagQualityState.UNCERTAIN;
                };
            } else {
                value = active.size() == 1 && active.get(0).getValue() != null
                        ? active.get(0).getValue()
                        : String.join("\n", active.stream().map(TagMapper::conditionMessage).toList());
                quality = conditionRank(active.get(0)) == 3 ? TagQualityState.BAD : TagQualityState.UNCERTAIN;
            }
        } else if ("UNAVAILABLE".equalsIgnoreCase(latest.getValue())) {
            value = null;
            quality = TagQualityState.UNAVAILABLE;
        } else {
            value = coerceValue(definition.getValueType(), latest.getValue());
            quality = value == null ? TagQualityState.INVALID_VALUE : TagQualityState.GOOD;
        }

        Instant timestamp = null;
        try {
            if (latest.getTimestamp() != null) {
                timestamp = Instant.parse(latest.getTimestamp());
                // Ignition stores tag timestamps at millisecond precision.
                timestamp.toEpochMilli();
            }
        } catch (DateTimeParseException | ArithmeticException ex) {
            quality = TagQualityState.INVALID_VALUE;
            timestamp = null;
        }
        return new TagUpdate(definition.getPath(), value, timestamp, quality);
    }

    private static int conditionRank(MtconnectObservation observation) {
        if (observation.getConditionLevel() == null) {
            return -1;
        }
        return switch (observation.getConditionLevel()) {
            case UNAVAILABLE -> 0;
            case NORMAL -> 1;
            case WARNING -> 2;
            case FAULT -> 3;
        };
    }

    private static String conditionMessage(MtconnectObservation observation) {
        String message = observation.getConditionLevel().name();
        if (observation.getNativeCode() != null) {
            message += " " + observation.getNativeCode();
        }
        if (observation.getValue() != null) {
            message += ": " + observation.getValue();
        }
        return message;
    }

    private void addComponent(
            List<TagDefinition> definitions,
            List<String> parentPath,
            MtconnectComponent component
    ) {
        List<String> path = new ArrayList<>(parentPath);
        String componentName = component.getName();
        if (componentName == null || componentName.isBlank()) {
            componentName = component.getType();
        }
        path.add(componentName == null ? "Component" : componentName);
        addDataItems(definitions, path, component.getDataItems(), null);
        for (MtconnectComponent child : component.getComponents()) {
            addComponent(definitions, path, child);
        }
    }

    private void addDataItems(
            List<TagDefinition> definitions,
            List<String> parentPath,
            List<MtconnectDataItem> dataItems,
            String description
    ) {
        for (MtconnectDataItem dataItem : dataItems) {
            if (dataItem.getId() == null || dataItem.getId().isBlank()) {
                throw new IllegalArgumentException("MTConnect data item is missing an ID");
            }
            List<String> path = new ArrayList<>(parentPath);
            String itemName = dataItem.getName();
            if (itemName == null || itemName.isBlank()) {
                itemName = dataItem.getType();
            }
            if (dataItem.getSubType() != null && !dataItem.getSubType().isBlank()) {
                itemName = itemName + " " + dataItem.getSubType();
            }
            path.add(itemName == null ? "DataItem" : itemName);
            String tagPath = pathBuilder.buildPath(providerName, path);
            TagValueType type = mapValueType(dataItem.getCategory());
            TagDefinition definition = new TagDefinition(
                    tagPath,
                    type,
                    dataItem.getUnits(),
                    description,
                    dataItem.getId()
            );
            definitions.add(definition);
            if (dataItemIndex.putIfAbsent(dataItem.getId(), definition) != null) {
                throw new IllegalArgumentException("Duplicate MTConnect data item ID: " + dataItem.getId());
            }
        }
    }

    private TagValueType mapValueType(MtconnectDataItemCategory category) {
        if (category == null) {
            return TagValueType.STRING;
        }
        return switch (category) {
            case SAMPLE -> TagValueType.FLOAT;
            case EVENT, CONDITION -> TagValueType.STRING;
        };
    }

    private Object coerceValue(TagValueType valueType, String value) {
        if (value == null) {
            return null;
        }
        if (valueType == TagValueType.FLOAT) {
            try {
                double numeric = Double.parseDouble(value);
                return Double.isFinite(numeric) ? numeric : null;
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        if (valueType == TagValueType.BOOLEAN) {
            return Boolean.parseBoolean(value);
        }
        return value;
    }
}
