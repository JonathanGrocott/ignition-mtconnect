package com.inductiveautomation.mtconnect.gateway.config;

import com.inductiveautomation.ignition.common.resourcecollection.ResourceType;
import com.inductiveautomation.ignition.gateway.config.ResourceTypeMeta;
import com.inductiveautomation.ignition.gateway.config.ValidationErrors;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.DefaultValue;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Description;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.FormCategory;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.FormField;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Label;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Minimum;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Required;
import com.inductiveautomation.ignition.gateway.web.nav.FormFieldType;
import com.inductiveautomation.mtconnect.common.MtconnectConstants;
import com.inductiveautomation.mtconnect.common.client.HttpMtconnectClient;

public record MtconnectConnectionResource(
        @FormCategory("CONNECTION")
        @Label("Agent URL")
        @FormField(FormFieldType.TEXT)
        @DefaultValue("http://localhost:5000")
        @Required
        @Description("Base URL for the MTConnect agent.")
        String agentUrl,

        @FormCategory("CONNECTION")
        @Label("Device Name Filter")
        @FormField(FormFieldType.TEXT)
        @Description("Optional device name for per-device endpoints.")
        String deviceName,

        @FormCategory("POLLING")
        @Label("Poll Interval (ms)")
        @FormField(FormFieldType.NUMBER)
        @DefaultValue("1000")
        @Minimum("200")
        @Description("Polling interval for /current in milliseconds.")
        Integer pollIntervalMs,

        @FormCategory("TAGS")
        @Label("Tag Provider Name")
        @FormField(FormFieldType.TEXT)
        @DefaultValue("MTConnect")
        @Required
        @Description("Managed tag provider name for MTConnect tags.")
        String tagProviderName
) {
    public static final ResourceType RESOURCE_TYPE =
            new ResourceType(MtconnectConstants.MODULE_ID, "mtconnect-connection");

    public static final MtconnectConnectionResource DEFAULT = new MtconnectConnectionResource(
            "http://localhost:5000",
            null,
            1000,
            "MTConnect"
    );

    public static final ResourceTypeMeta<MtconnectConnectionResource> META =
            ResourceTypeMeta.newBuilder(MtconnectConnectionResource.class)
                    .resourceType(RESOURCE_TYPE)
                    .categoryName("MTConnect Connection")
                    .defaultConfig(DEFAULT)
                    .buildValidator((resource, validator) -> {
                        resource.validate(validator);
                    })
                    .build();

    public MtconnectConnectionResource {
        if (agentUrl == null || agentUrl.isBlank()) {
            agentUrl = DEFAULT.agentUrl();
        }
        agentUrl = agentUrl.trim();
        if (pollIntervalMs == null) {
            pollIntervalMs = DEFAULT.pollIntervalMs();
        }
        if (tagProviderName == null || tagProviderName.isBlank()) {
            tagProviderName = DEFAULT.tagProviderName();
        }
    }

    void validate(ValidationErrors.Builder errors) {
        boolean validUrl = true;
        try {
            HttpMtconnectClient.parseBaseUri(agentUrl);
        } catch (IllegalArgumentException ex) {
            validUrl = false;
        }
        errors.checkField(validUrl, "agentUrl",
                "Use an HTTP(S) base URL with a host and without credentials, a query or a fragment");
        errors.checkField(pollIntervalMs != null && pollIntervalMs >= 200,
                "pollIntervalMs",
                "Poll interval must be at least 200 ms");
        errors.checkField(isValidProviderName(tagProviderName),
                "tagProviderName",
                "Tag provider name must not contain brackets, slashes or control characters");
    }

    public static boolean isValidProviderName(String name) {
        return !name.isBlank() && name.chars().noneMatch(c ->
                c == '[' || c == ']' || c == '/' || c == '\\' || Character.isISOControl(c));
    }
}
