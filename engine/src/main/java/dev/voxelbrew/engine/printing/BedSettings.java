package dev.voxelbrew.engine.printing;

import dev.voxelbrew.api.model.BodyStyle;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.printing.ManufacturingModel;
import dev.voxelbrew.api.model.printing.PrintProfile;
import dev.voxelbrew.api.model.printing.PrintSetup;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import lombok.NonNull;

/** Applied physical build surface and optional all-layer bed target for a print setup. */
public record BedSettings(@NonNull Surface surface, Integer overrideCelsius) {
    private static final String SURFACE = "process.build-surface";
    private static final String TEMPERATURE = "process.bed-temperature";

    public enum Surface {
        GENERIC("generic"),
        SMOOTH_PEI("smooth-pei"),
        TEXTURED_PEI("textured-pei"),
        SUPERTACK("supertack");

        private final String id;

        public static Surface parse(String value) {
            return Arrays.stream(values())
                    .filter(surface -> surface.id.equalsIgnoreCase(value.strip()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown build surface: " + value));
        }

        Surface(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    public enum Issue {
        NO_PRESET,
        CONFLICTING_PRESETS,
        OUTSIDE_PRINTER_RANGE
    }

    public record Target(int celsius, Issue issue, int maximumCelsius) {
        public int requireCelsius() {
            if (issue != null) throw new IllegalArgumentException(problem());
            return celsius;
        }

        public String problem() {
            return switch (issue) {
                case null -> "";
                case NO_PRESET ->
                    "No bed temperature preset for the selected printer, surface and filament. Enter a manual temperature.";
                case CONFLICTING_PRESETS ->
                    "Filaments have different bed temperature presets. Enter one manual temperature.";
                case OUTSIDE_PRINTER_RANGE -> "Bed temperature must be between 0 and " + maximumCelsius + " °C.";
            };
        }
    }

    public static BedSettings read(PrintSetup setup) {
        var settings = setup.workspaceSettings();
        return new BedSettings(
                Surface.parse(settings.getOrDefault(SURFACE, Surface.GENERIC.id())),
                settings.containsKey(TEMPERATURE) ? parseCelsius(settings.get(TEMPERATURE)) : null);
    }

    public static int parseCelsius(String text) {
        try {
            return Integer.parseInt(text.strip());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Enter a whole number in °C for the bed temperature.", invalid);
        }
    }

    public static int maximumCelsius(String printerId) {
        return switch (printerId) {
            case "bambu-lab-a1-mini" -> 80;
            case "bambu-lab-a1", "bambu-lab-p1s", "snapmaker-u1" -> 100;
            default -> 150;
        };
    }

    private static Integer preset(Surface surface, String printerId, String material) {
        boolean bambu = printerId.startsWith("bambu-lab-");
        String id = material.toUpperCase(Locale.ROOT);
        return switch (id) {
            case "PLA" ->
                switch (surface) {
                    case GENERIC, SMOOTH_PEI -> 60;
                    case TEXTURED_PEI -> bambu ? 65 : 60;
                    case SUPERTACK -> bambu ? 45 : null;
                };
            case "PETG" ->
                switch (surface) {
                    case GENERIC -> 80;
                    case SMOOTH_PEI -> bambu ? 70 : null;
                    case TEXTURED_PEI -> bambu ? 70 : 85;
                    case SUPERTACK -> null;
                };
            case "ABS", "ASA" -> surface == Surface.SUPERTACK ? null : engineeringBed(printerId, id);
            case "TPU" -> surface == Surface.SUPERTACK ? null : flexibleBed(printerId);
            default -> null;
        };
    }

    private static int engineeringBed(String printerId, String material) {
        if (printerId.equals("bambu-lab-p1s") && material.equals("ABS")) return 90;
        if (printerId.startsWith("bambu-lab-") || printerId.equals("snapmaker-u1")) return 100;
        return standardBed(material);
    }

    private static int flexibleBed(String printerId) {
        return switch (printerId) {
            case "bambu-lab-a1-mini" -> 30;
            case "bambu-lab-a1" -> 45;
            case "bambu-lab-p1s" -> 35;
            default -> standardBed("TPU");
        };
    }

    private static int standardBed(String material) {
        return (int) PrintProfile.materialPreset(material).orElseThrow().bedTemperature();
    }

    private static Target checked(int celsius, int max) {
        return new Target(celsius, celsius < 0 || celsius > max ? Issue.OUTSIDE_PRINTER_RANGE : null, max);
    }

    public Map<String, String> applyTo(Map<String, String> settings) {
        var result = new TreeMap<>(settings);
        if (surface == Surface.GENERIC) result.remove(SURFACE);
        else result.put(SURFACE, surface.id());
        if (overrideCelsius == null) result.remove(TEMPERATURE);
        else result.put(TEMPERATURE, overrideCelsius.toString());
        return result;
    }

    public PrintSetup apply(PrintSetup setup) {
        return setup.withWorkspaceSettings(applyTo(setup.workspaceSettings()));
    }

    public Target target(CadDocument document) {
        var setup = document.printSetup();
        var materials = setup.plates().stream()
                .flatMap(plate -> plate.instances().stream())
                .map(instance -> document.bodyStyle(instance.bodyId()).material())
                .toList();
        return target(setup, materials);
    }

    public int requireCelsius(ManufacturingModel model) {
        var setup = model.setup();
        var materials = PlateFilaments.read(setup.workspaceSettings()).slots().stream()
                .map(BodyStyle::material)
                .toList();
        return target(setup, materials).requireCelsius();
    }

    public Target target(PrintSetup setup, List<String> materials) {
        int max = maximumCelsius(setup.printerId());
        if (overrideCelsius != null) return checked(overrideCelsius, max);

        var candidates = (materials.isEmpty() ? List.of(setup.materialId()) : materials)
                .stream()
                        .map(material -> material.isBlank() ? setup.materialId() : material)
                        .map(material -> preset(surface, setup.printerId(), material))
                        .distinct()
                        .toList();
        if (candidates.contains(null)) return new Target(0, Issue.NO_PRESET, max);
        if (candidates.size() > 1) return new Target(0, Issue.CONFLICTING_PRESETS, max);
        return checked(candidates.getFirst(), max);
    }
}
