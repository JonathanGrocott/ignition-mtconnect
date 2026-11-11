package com.inductiveautomation.mtconnect.common.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MtconnectXmlParserTest {
    private final MtconnectXmlParser parser = new MtconnectXmlParser();

    @Test
    void rejectsUnexpectedAndIncompleteResponses() {
        assertThrows(MtconnectParseException.class, () -> parser.parseStreams("<html><body>Login</body></html>"));
        assertThrows(MtconnectParseException.class, () -> parser.parseDevices("<MTConnectError/>"));
        assertThrows(MtconnectParseException.class, () -> parser.parseStreams("<MTConnectStreams><Header/></MTConnectStreams>"));
        assertThrows(MtconnectParseException.class, () -> parser.parseDevices("<MTConnectDevices><Devices/></MTConnectDevices>"));
    }

    @Test
    void acceptsNamespacedDocumentsAndReadsModelRevision() {
        var streams = parser.parseStreams("""
                <m:MTConnectStreams xmlns:m="urn:mtconnect.org:MTConnectStreams:2.2">
                  <m:Header instanceId="10" deviceModelChangeTime="2026-01-01T00:00:00Z"/>
                  <m:Streams/>
                </m:MTConnectStreams>
                """);
        assertEquals(10L, streams.getHeader().getInstanceId());
        assertEquals("2026-01-01T00:00:00Z", streams.getHeader().getDeviceModelChangeTime());
        assertTrue(streams.getDeviceStreams().isEmpty());
    }
}
