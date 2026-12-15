package dev.voxelbrew.engine.printing;

import dev.voxelbrew.api.model.printing.PrintSetup;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Project-owned process overrides stored in the release document's settings map. */
public record SliceProcessOptions(InfillPattern pattern, Integer topLayers, Integer bottomLayers) {
    private static final String PATTERN = "process.infill-pattern";
    private static final String TOP = "process.top-layers";
    private static final String BOTTOM = "process.bottom-layers";

    public enum InfillPattern {
        DEFAULT,
        LINES,
        GRID,
        TRIANGLES,
        GYROID,
        CONCENTRIC
    }

    public static SliceProcessOptions read(PrintSetup setup) {
        var settings = setup.workspaceSettings();
        return new SliceProcessOptions(
                InfillPattern.valueOf(settings.getOrDefault(PATTERN, InfillPattern.DEFAULT.name())),
                layerOverride(settings.get(TOP)),
                layerOverride(settings.get(BOTTOM)));
    }

    public static Integer layerOverride(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("default")) return null;
        try {
            return Integer.valueOf(value.strip());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Expected a non-negative whole number of layers", invalid);
        }
    }

    public SliceProcessOptions {
        Objects.requireNonNull(pattern);
        if ((topLayers != null && topLayers < 0) || (bottomLayers != null && bottomLayers < 0)) {
            throw new IllegalArgumentException("Expected a non-negative whole number of layers");
        }
    }

    public InfillPattern patternAtDensity(double percent) {
        // The intersecting and gyroid patterns are sparse infill patterns.
        return switch (pattern) {
            case GRID, TRIANGLES, GYROID -> percent == 100 ? InfillPattern.LINES : pattern;
            default -> pattern;
        };
    }

    public Map<String, String> applyTo(Map<String, String> settings) {
        var result = new TreeMap<>(settings);
        result.remove(PATTERN);
        result.remove(TOP);
        result.remove(BOTTOM);
        if (pattern != InfillPattern.DEFAULT) result.put(PATTERN, pattern.name());
        if (topLayers != null) result.put(TOP, topLayers.toString());
        if (bottomLayers != null) result.put(BOTTOM, bottomLayers.toString());
        return result;
    }
}
