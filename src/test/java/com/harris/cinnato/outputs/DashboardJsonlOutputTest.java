/*
 * Copyright (c) 2021 L3Harris Technologies
 */
package com.harris.cinnato.outputs;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DashboardJsonlOutputTest {
    private static final Instant INGEST_TIME = Instant.parse("2026-05-23T21:15:00Z");

    @org.junit.Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void extractsStationFromPreferredJsonFields() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "{\"stationId\":\"KMIA\",\"observed_time_utc\":\"2026-05-23T21:14:00Z\","
                        + "\"packet_type\":\"METAR\",\"temperature_c\":28.4}",
                INGEST_TIME
        );

        assertEquals("2026-05-23T21:15:00Z", row.get("ingest_time_utc"));
        assertEquals("KMIA", row.get("station"));
        assertEquals("2026-05-23T21:14:00Z", row.get("observed_time_utc"));
        assertEquals("METAR", row.get("packet_type"));
        assertEquals(28.4, ((Map<?, ?>) row.get("parsed")).get("temperature_c"));
    }

    @Test
    public void extractsStationFromKeyValueFieldsBeforeMetarFallback() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "station=KJFK METAR KMIA 232115Z AUTO 09012KT 10SM CLR",
                INGEST_TIME
        );

        assertEquals("KJFK", row.get("station"));
        assertEquals("METAR", row.get("packet_type"));
        assertEquals("KJFK", ((Map<?, ?>) row.get("parsed")).get("station"));
    }

    @Test
    public void extractsStationFromMetarLikeToken() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "METAR KLGA 232115Z AUTO 18008KT 10SM FEW045 20/13 A3007",
                INGEST_TIME
        );

        assertEquals("KLGA", row.get("station"));
        assertEquals("2026-05-23T21:15:00Z", row.get("observed_time_utc"));
        assertEquals("METAR", row.get("packet_type"));
        assertTrue(((Map<?, ?>) row.get("parsed")).isEmpty());
    }

    @Test
    public void extractsSpeciPacketTypeAndObservedTime() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "SPECI KHPN 232113Z AUTO 22012KT 7SM -RA BKN021 19/17 A2991",
                INGEST_TIME
        );

        assertEquals("KHPN", row.get("station"));
        assertEquals("SPECI", row.get("packet_type"));
        assertEquals("2026-05-23T21:13:00Z", row.get("observed_time_utc"));
    }

    @Test
    public void parsesEpochObservedTime() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "{\"station\":\"KBOS\",\"timestamp\":1779571140000,\"packet_type\":\"METAR\"}",
                INGEST_TIME
        );

        assertEquals("KBOS", row.get("station"));
        assertEquals("2026-05-23T21:19:00Z", row.get("observed_time_utc"));
    }

    @Test
    public void rejectsOverlyBroadStationFields() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "{\"id\":\"not a station name\",\"station\":\"KORD\"}",
                INGEST_TIME
        );

        assertEquals("KORD", row.get("station"));
    }

    @Test
    public void extractsStationFromJsonIdField() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "{\"id\":\"KORD\",\"packet_type\":\"METAR\"}",
                INGEST_TIME
        );

        assertEquals("KORD", row.get("station"));
    }

    @Test
    public void fallsBackForUnknownPacketFormat() {
        Map<String, Object> row = DashboardJsonlOutput.normalizePacket(
                "unstructured packet that should still be written",
                INGEST_TIME
        );

        assertEquals("UNKNOWN", row.get("station"));
        assertNull(row.get("observed_time_utc"));
        assertNull(row.get("packet_type"));
        assertEquals("unstructured packet that should still be written", row.get("raw_message"));
        assertFalse(((Map<?, ?>) row.get("parsed")).containsKey("station"));
    }

    @Test
    public void appendsJsonlRowsWithConfiguredOutputPath() throws Exception {
        Path outputPath = temporaryFolder.newFile("packets.jsonl").toPath();
        Config config = ConfigFactory.parseString(
                "json=false\nheaders=false\ndashboardJsonlPath=\"" + outputPath.toString().replace("\\", "\\\\") + "\""
        );
        DashboardJsonlOutput output = new DashboardJsonlOutput(config);

        output.output("{\"station\":\"KMIA\",\"packet_type\":\"JSON\"}", "");
        output.output("site=KJFK type=TEXT temperature_c=19.2", "");

        List<String> lines = Files.readAllLines(outputPath, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());

        JSONObject first = new JSONObject(lines.get(0));
        JSONObject second = new JSONObject(lines.get(1));
        assertEquals("KMIA", first.getString("station"));
        assertEquals("JSON", first.getString("packet_type"));
        assertEquals("KJFK", second.getString("station"));
        assertEquals("19.2", second.getJSONObject("parsed").getString("temperature_c"));
    }
}
