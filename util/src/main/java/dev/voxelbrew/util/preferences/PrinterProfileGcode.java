package dev.voxelbrew.util.preferences;

import dev.voxelbrew.api.userconfig.UserConfigService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.NonNull;

/** User-owned movement commands keyed by printer profile ID, including bundled profiles. */
public record PrinterProfileGcode(
        @NonNull String before, @NonNull String after) {
    public static final String ARTIFACT_KEY = "printer_gcode_sha256";
    private static final String PROJECT_PREFIX = "print.gcode.";

    public static PrinterProfileGcode load(UserConfigService configuration, String profileId) {
        return forProfile(configuration.readUserConfig(), profileId);
    }

    public static Optional<PrinterProfileGcode> projectOverride(Map<String, String> settings) {
        return settings.containsKey(PROJECT_PREFIX + "before")
                ? Optional.of(read(settings, PROJECT_PREFIX))
                : Optional.empty();
    }

    public static PrinterProfileGcode resolve(
            UserConfigService configuration, String profileId, Map<String, String> settings) {
        return projectOverride(settings).orElseGet(() -> load(configuration, profileId));
    }

    public static Map<String, String> withProjectOverride(
            Map<String, String> settings, Optional<PrinterProfileGcode> override) {
        var updated = new LinkedHashMap<>(settings);
        updated.remove(PROJECT_PREFIX + "before");
        updated.remove(PROJECT_PREFIX + "after");
        override.ifPresent(commands -> {
            updated.put(PROJECT_PREFIX + "before", commands.before());
            updated.put(PROJECT_PREFIX + "after", commands.after());
        });
        return updated;
    }

    public static Map<String, String> projectSettings(Map<String, String> settings) {
        var overrides = new java.util.TreeMap<String, String>();
        for (String phase : java.util.List.of("before", "after")) {
            String key = PROJECT_PREFIX + phase;
            if (settings.containsKey(key)) overrides.put(key, settings.get(key));
        }
        return overrides;
    }

    private static PrinterProfileGcode read(Map<String, String> saved, String prefix) {
        return new PrinterProfileGcode(
                saved.getOrDefault(prefix + "before", ""), saved.getOrDefault(prefix + "after", ""));
    }

    private static PrinterProfileGcode forProfile(Map<String, String> saved, String profileId) {
        String prefix = profileKey(profileId);
        return new PrinterProfileGcode(
                saved.getOrDefault(prefix + "before", ""),
                saved.getOrDefault(prefix + "after", profileId.equals("snapmaker-u1") ? "PRINT_END" : ""));
    }

    private static String profileKey(String profileId) {
        return "printer.profile." + profileId + ".gcode.";
    }

    private static String normalize(String value) {
        var normalized = value.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (normalized.length() > 8192 || normalized.chars().anyMatch(c -> c < 32 && c != '\n' && c != '\t')) {
            throw new IllegalArgumentException("Invalid printer profile G-code");
        }
        return normalized;
    }

    public PrinterProfileGcode {
        before = normalize(before);
        after = normalize(after);
    }

    public void save(UserConfigService configuration, String profileId) {
        String prefix = profileKey(profileId);
        configuration.saveUserConfig(Map.of(prefix + "before", before, prefix + "after", after));
    }

    public String fingerprint() {
        if (before.isEmpty() && after.isEmpty()) return "";
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(before.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(after.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public String startup(String defaults) {
        return before.isEmpty() ? defaults : defaults + "\n" + before;
    }

    public String shutdown(String defaults) {
        if (after.isEmpty()
                || (after.equals("PRINT_END")
                        && defaults.lines()
                                .map(line -> line.split(";", 2)[0].strip())
                                .anyMatch("PRINT_END"::equalsIgnoreCase))) {
            return defaults;
        }
        return after + "\n" + defaults;
    }
}
