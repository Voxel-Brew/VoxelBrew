package dev.voxelbrew.engine.printing;

import dev.voxelbrew.api.model.printing.PrintSetup;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Project-owned process overrides stored in the release document's settings map. */
public record SliceProcessOptions(InfillPattern pattern, Integer topLayers, Integer bottomLayers) {
    private static final String PATTERN = "process.infill-pattern";
    private static final String TOP = "process.top-layers";
    private static final String BOTTOM = "process.bottom-layers";

    public enum InfillPattern {
        DEFAULT("", true, true),
        LINES("rectilinear", true, true),
        ALIGNED_RECTILINEAR("alignedrectilinear", false, true),
        GRID("grid", true, false),
        TRIANGLES("triangles", true, false),
        STARS("stars", false, false),
        CUBIC("cubic", false, false),
        LINE("line", false, false),
        CONCENTRIC("concentric", true, true),
        HONEYCOMB("honeycomb", false, false),
        HONEYCOMB_3D("3dhoneycomb", false, false),
        GYROID("gyroid", true, false),
        HILBERT_CURVE("hilbertcurve", false, true),
        ARCHIMEDEAN_CHORDS("archimedeanchords", false, true),
        OCTAGRAM_SPIRAL("octagramspiral", false, true),
        ADAPTIVE_CUBIC("adaptivecubic", false, false),
        SUPPORT_CUBIC("supportcubic", false, false),
        LIGHTNING("lightning", false, false);

        private final String prusaId;
        private final boolean shared;
        private final boolean solid;

        public static List<InfillPattern> availableFor(String backendId) {
            return Arrays.stream(values())
                    .filter(pattern -> pattern.supports(backendId))
                    .toList();
        }

        public static InfillPattern parse(String input) {
            String name = input.strip().replace('-', '_').toUpperCase(Locale.ROOT);
            return Arrays.stream(values())
                    .filter(pattern -> pattern.name().equals(name) || pattern.prusaId.equalsIgnoreCase(name))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown infill pattern: " + input));
        }

        InfillPattern(String prusaId, boolean shared, boolean solid) {
            this.prusaId = prusaId;
            this.shared = shared;
            this.solid = solid;
        }

        public boolean supports(String backendId) {
            return shared || "prusa-slicer".equals(backendId);
        }

        public String prusaId() {
            return prusaId;
        }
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
        // PrusaSlicer accepts only solid fill patterns at full density.
        return percent == 100 && !pattern.solid ? InfillPattern.LINES : pattern;
    }

    public SliceProcessOptions forBackend(String backendId) {
        return pattern.supports(backendId)
                ? this
                : new SliceProcessOptions(InfillPattern.DEFAULT, topLayers, bottomLayers);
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
