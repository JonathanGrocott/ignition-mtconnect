package com.inductiveautomation.mtconnect.gateway.tags;

import java.util.List;

public interface ManagedTagWriter {
    void configureTag(TagDefinition definition);

    void updateTags(List<TagUpdate> updates);

    void removeTag(String path);
}
