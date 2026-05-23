/*
 * Copyright (c) 2021 L3Harris Technologies
 */
package com.harris.cinnato.outputs;

import com.typesafe.config.Config;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes incoming packets to a dashboard JSONL file for the Streamlit station time series.
 */
public class DashboardJsonlOutput extends Output {
    public static final Path DEFAULT_OUTPUT_PATH = Paths.get("dashboard-data", "packets.jsonl");

    private static final Logger logger = LoggerFactory.getLogger(DashboardJsonlOutput.class);
    private static final List<String> JSON_STATION_KEYS = List.of(
            "station", "stationId", "station_id", "id", "ICAO", "icao", "site", "siteId", "site_id", "wfo"
    );
    private static final List<String> KEY_VALUE_STATION_KEYS = List.of(
            "station", "stationId", "station_id", "ICAO", "icao", "site"
    );
    private static final List<String> OBSERVED_TIME_KEYS = List.of(
            "observed_time_utc", "observedTime", "observation_time", "observationTime",
            "event_time", "eventTime", "valid_time", "validTime", "time", "timestamp"
    );
    private static final List<String> PACKET_TYPE_KEYS = List.of("packet_type", "packetType", "type", "message_type");
    private static final List<String> KNOWN_PACKET_TYPES = List.of(
            "METAR", "SPECI", "TAF", "SIGMET", "AIRMET", "PIREP", "AMDAR", "SYNOP"
    );
    private static final Pattern KEY_VALUE_PATTERN = Pattern.compile(
            "\\b([A-Za-z][A-Za-z0-9_\\-.]*)\\s*(?:=|:)\\s*(\"[^\"]*\"|'[^']*'|[^\\s,;]+)"
    );
    private static final Pattern METAR_PREFIX_PATTERN = Pattern.compile(
            "\\b(METAR|SPECI)\\s+([A-Z]{4})\\b", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern METAR_LINE_PATTERN = Pattern.compile(
            "^\\s*([A-Z]{4})\\s+\\d{6}Z\\b", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern METAR_TIME_PATTERN = Pattern.compile(
            "\\b(\\d{2})(\\d{2})(\\d{2})Z\\b"
    );
    private static final Pattern TAF_PATTERN = Pattern.compile(
            "\\bTAF\\s+([A-Z]{4})\\b", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern STATION_PATTERN = Pattern.compile("[A-Z0-9][A-Z0-9_-]{2,9}");
    private static final Pattern PACKET_TYPE_PATTERN = Pattern.compile("[A-Z][A-Z0-9_-]{1,24}");

    private final Path outputPath;

    public DashboardJsonlOutput(Config config) {
        super(config);
        this.outputPath = outputPathFromConfiguration(config);
        try {
            Path parent = this.outputPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            logger.error("Failed to create dashboard JSONL parent directory {}", this.outputPath, e);
        }
    }

    @Override
    public void output(String message, String header) {
        String converted = this.convert(message);
        String rawMessage = this.config.getBoolean("headers") ? header + converted : converted;
        Map<String, Object> row = normalizePacket(rawMessage, Instant.now());

        try (BufferedWriter writer = Files.newBufferedWriter(
                this.outputPath,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
        )) {
            writer.write(new JSONObject(row).toString());
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            logger.error("Failed to write dashboard JSONL packet to {}", this.outputPath, e);
        }
    }

    public static Path outputPathFromConfiguration(Config config) {
        String configured = System.getProperty("dashboard.output.file");
        if ((configured == null || configured.isBlank()) && config.hasPath("dashboardJsonlPath")) {
            configured = config.getString("dashboardJsonlPath");
        }
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("PACKETS_JSONL");
        }
        if (configured == null || configured.isBlank()) {
            return DEFAULT_OUTPUT_PATH;
        }
        return Paths.get(configured);
    }

    public static Map<String, Object> normalizePacket(String rawMessage, Instant ingestTime) {
        String raw = rawMessage == null ? "" : rawMessage;
        Optional<Map<String, Object>> jsonFields = parseJsonObject(raw);
        Map<String, String> keyValueFields = parseKeyValueFields(raw);
        Map<String, Object> parsed = new LinkedHashMap<>();
        jsonFields.ifPresent(parsed::putAll);
        keyValueFields.forEach(parsed::putIfAbsent);

        Map<String, Object> row = new LinkedHashMap<>();
        Instant ingest = ingestTime == null ? Instant.now() : ingestTime;
        row.put("ingest_time_utc", ingest.toString());
        row.put("station", extractStation(raw, jsonFields.orElseGet(Map::of), keyValueFields));
        row.put("observed_time_utc", extractObservedTime(raw, jsonFields.orElseGet(Map::of), keyValueFields, ingest).orElse(null));
        row.put("packet_type", extractPacketType(raw, jsonFields.orElseGet(Map::of), keyValueFields).orElse(null));
        row.put("raw_message", raw);
        row.put("parsed", parsed);
        return row;
    }

    private static Optional<Map<String, Object>> parseJsonObject(String raw) {
        try {
            return Optional.of(jsonObjectToMap(new JSONObject(raw)));
        } catch (JSONException e) {
            return Optional.empty();
        }
    }

    private static Map<String, Object> jsonObjectToMap(JSONObject object) {
        Map<String, Object> result = new LinkedHashMap<>();
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = object.get(key);
            if (value == JSONObject.NULL) {
                result.put(key, null);
            } else if (value instanceof JSONObject child) {
                result.put(key, jsonObjectToMap(child));
            } else {
                result.put(key, value);
            }
        }
        return result;
    }

    private static Map<String, String> parseKeyValueFields(String raw) {
        Map<String, String> fields = new LinkedHashMap<>();
        Matcher matcher = KEY_VALUE_PATTERN.matcher(raw);
        while (matcher.find()) {
            fields.put(matcher.group(1), stripQuotes(matcher.group(2)));
        }
        return fields;
    }

    private static String extractStation(String raw, Map<String, Object> jsonFields, Map<String, String> keyValueFields) {
        Optional<String> jsonStation = findField(jsonFields, JSON_STATION_KEYS).flatMap(DashboardJsonlOutput::stationValue);
        if (jsonStation.isPresent()) {
            return jsonStation.get();
        }

        Optional<String> keyValueStation = findField(keyValueFields, KEY_VALUE_STATION_KEYS)
                .flatMap(DashboardJsonlOutput::stationValue);
        if (keyValueStation.isPresent()) {
            return keyValueStation.get();
        }

        return extractMetarStation(raw).orElse("UNKNOWN");
    }

    private static Optional<String> extractObservedTime(
            String raw,
            Map<String, Object> jsonFields,
            Map<String, String> keyValueFields,
            Instant ingestTime
    ) {
        return findField(jsonFields, OBSERVED_TIME_KEYS)
                .or(() -> findField(keyValueFields, OBSERVED_TIME_KEYS))
                .flatMap(DashboardJsonlOutput::timestampValue)
                .or(() -> extractMetarObservedTime(raw, ingestTime));
    }

    private static Optional<String> extractPacketType(
            String raw,
            Map<String, Object> jsonFields,
            Map<String, String> keyValueFields
    ) {
        Optional<String> explicit = findField(jsonFields, PACKET_TYPE_KEYS)
                .or(() -> findField(keyValueFields, PACKET_TYPE_KEYS))
                .flatMap(DashboardJsonlOutput::packetTypeValue);
        if (explicit.isPresent()) {
            return explicit;
        }
        Optional<String> weatherType = extractWeatherPacketType(raw);
        if (weatherType.isPresent()) {
            return weatherType;
        }
        return Optional.empty();
    }

    private static Optional<Object> findField(Map<?, ?> fields, List<String> preferredKeys) {
        for (String key : preferredKeys) {
            if (fields.containsKey(key)) {
                return Optional.ofNullable(fields.get(key));
            }
        }

        Map<String, Object> flattened = new LinkedHashMap<>();
        flatten("", fields, flattened);
        for (String preferredKey : preferredKeys) {
            String preferredLower = preferredKey.toLowerCase(Locale.ROOT);
            for (Map.Entry<String, Object> entry : flattened.entrySet()) {
                String fieldKey = entry.getKey();
                String shortKey = fieldKey.substring(fieldKey.lastIndexOf('.') + 1);
                if (fieldKey.equalsIgnoreCase(preferredKey) || shortKey.toLowerCase(Locale.ROOT).equals(preferredLower)) {
                    return Optional.ofNullable(entry.getValue());
                }
            }
        }
        return Optional.empty();
    }

    private static void flatten(String prefix, Map<?, ?> source, Map<String, Object> target) {
        source.forEach((key, value) -> {
            String fieldName = prefix.isEmpty() ? String.valueOf(key) : prefix + "." + key;
            if (value instanceof Map<?, ?> child) {
                flatten(fieldName, child, target);
            } else {
                target.put(fieldName, value);
            }
        });
    }

    private static Optional<String> stationValue(Object value) {
        if (value == null) {
            return Optional.empty();
        }
        String station = stripQuotes(value.toString()).trim().toUpperCase(Locale.ROOT);
        if (!STATION_PATTERN.matcher(station).matches()) {
            return Optional.empty();
        }
        return Optional.of(station);
    }

    private static Optional<String> timestampValue(Object value) {
        if (value instanceof Number number) {
            double numeric = number.doubleValue();
            double seconds = numeric > 10_000_000_000L ? numeric / 1000.0 : numeric;
            try {
                return Optional.of(Instant.ofEpochMilli(Math.round(seconds * 1000.0)).toString());
            } catch (DateTimeException ignored) {
                return Optional.empty();
            }
        }

        String timestamp = stripQuotes(String.valueOf(value)).trim();
        if (timestamp.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(timestamp).toString());
        } catch (DateTimeParseException ignored) {
            try {
                return Optional.of(OffsetDateTime.parse(timestamp).toInstant().toString());
            } catch (DateTimeParseException ignoredAgain) {
                return Optional.empty();
            }
        }
    }

    private static Optional<String> packetTypeValue(Object value) {
        if (value == null) {
            return Optional.empty();
        }
        String packetType = stripQuotes(value.toString()).trim().toUpperCase(Locale.ROOT);
        if (!PACKET_TYPE_PATTERN.matcher(packetType).matches()) {
            return Optional.empty();
        }
        return Optional.of(packetType);
    }

    private static Optional<String> extractMetarStation(String raw) {
        Matcher prefixMatcher = METAR_PREFIX_PATTERN.matcher(raw);
        if (prefixMatcher.find()) {
            return Optional.of(prefixMatcher.group(2).toUpperCase(Locale.ROOT));
        }

        Matcher lineMatcher = METAR_LINE_PATTERN.matcher(raw);
        if (lineMatcher.find()) {
            return Optional.of(lineMatcher.group(1).toUpperCase(Locale.ROOT));
        }

        Matcher tafMatcher = TAF_PATTERN.matcher(raw);
        if (tafMatcher.find()) {
            return Optional.of(tafMatcher.group(1).toUpperCase(Locale.ROOT));
        }
        return Optional.empty();
    }

    private static Optional<String> extractWeatherPacketType(String raw) {
        Matcher metarMatcher = METAR_PREFIX_PATTERN.matcher(raw);
        if (metarMatcher.find()) {
            return Optional.of(metarMatcher.group(1).toUpperCase(Locale.ROOT));
        }
        if (METAR_LINE_PATTERN.matcher(raw).find()) {
            return Optional.of("METAR");
        }
        Matcher tafMatcher = TAF_PATTERN.matcher(raw);
        if (tafMatcher.find()) {
            return Optional.of("TAF");
        }
        String upperRaw = raw.toUpperCase(Locale.ROOT);
        for (String packetType : KNOWN_PACKET_TYPES) {
            if (Pattern.compile("\\b" + packetType + "\\b").matcher(upperRaw).find()) {
                return Optional.of(packetType);
            }
        }
        return Optional.empty();
    }

    private static Optional<String> extractMetarObservedTime(String raw, Instant ingestTime) {
        if (!hasMetarLikeTimeContext(raw)) {
            return Optional.empty();
        }

        Matcher matcher = METAR_TIME_PATTERN.matcher(raw);
        if (!matcher.find()) {
            return Optional.empty();
        }

        int day = Integer.parseInt(matcher.group(1));
        int hour = Integer.parseInt(matcher.group(2));
        int minute = Integer.parseInt(matcher.group(3));
        if (hour > 23 || minute > 59) {
            return Optional.empty();
        }

        YearMonth ingestMonth = YearMonth.from(ingestTime.atZone(ZoneOffset.UTC));
        return List.of(ingestMonth.minusMonths(1), ingestMonth, ingestMonth.plusMonths(1)).stream()
                .flatMap(month -> observedTimeCandidate(month, day, hour, minute).stream())
                .min((first, second) -> Long.compare(
                        Math.abs(first.toEpochMilli() - ingestTime.toEpochMilli()),
                        Math.abs(second.toEpochMilli() - ingestTime.toEpochMilli())
                ))
                .map(Instant::toString);
    }

    private static boolean hasMetarLikeTimeContext(String raw) {
        return METAR_PREFIX_PATTERN.matcher(raw).find()
                || METAR_LINE_PATTERN.matcher(raw).find()
                || TAF_PATTERN.matcher(raw).find();
    }

    private static Optional<Instant> observedTimeCandidate(YearMonth month, int day, int hour, int minute) {
        if (day < 1 || day > month.lengthOfMonth()) {
            return Optional.empty();
        }
        return Optional.of(LocalDateTime.of(month.getYear(), month.getMonth(), day, hour, minute)
                .toInstant(ZoneOffset.UTC));
    }

    private static String stripQuotes(String value) {
        String trimmed = value.trim();
        if (trimmed.length() >= 2
                && ((trimmed.startsWith("\"") && trimmed.endsWith("\""))
                || (trimmed.startsWith("'") && trimmed.endsWith("'")))) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }
}
