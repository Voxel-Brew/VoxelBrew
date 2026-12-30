package dev.voxelbrew.exporter.printing;

import dev.voxelbrew.api.model.printing.ManufacturingModel;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import lombok.experimental.UtilityClass;

/** Resolve machine scripts and hardware settings from vendor or user presets. */
@UtilityClass
class PrusaMachinePreset {
    // Snapmaker Luban DefinitionManager.addMachineStartGcode / addMachineEndGcode for stock single extrusion.
    private static final String LUBAN_START = String.join(
            "\\n",
            "G28",
            "M104 S[first_layer_temperature]",
            "M140 S[first_layer_bed_temperature]",
            "M109 S[first_layer_temperature]",
            "M190 S[first_layer_bed_temperature]",
            "G90",
            "M83",
            "G0 X-10 Y-10 F3000",
            "G0 Z0 F1800",
            "G92 E0",
            "G1 E20 F200",
            "G0 X0 Y0 F3000",
            "G0 Z1 F1800",
            "G92 E0");
    private static final String LUBAN_END = String.join(
            "\\n",
            "M104 S0",
            "M140 S0",
            "G90",
            "M83",
            "G92 E0",
            "G1 E-1 F300",
            "G1 Z{max_print_height} E-1 F3000",
            "G1 X0 F3000",
            "G1 Y{print_bed_max[1]} F3000");

    private static String section(String id) {
        return switch (id) {
            case "prusa-mk2s" -> "Original Prusa i3 MK2S";
            case "prusa-mk2-5" -> "Original Prusa i3 MK2.5";
            case "prusa-mk2-5s" -> "Original Prusa i3 MK2.5S";
            case "prusa-mk3" -> "Original Prusa i3 MK3";
            case "prusa-mk3s", "prusa-mk3s-plus" -> "Original Prusa i3 MK3S & MK3S+";
            case "prusa-mini", "prusa-mini-plus" -> "Original Prusa MINI & MINI+";
            case "prusa-mk3-5", "prusa-mk3-5s" -> "Original Prusa MK3.5 0.4 nozzle";
            case "prusa-mk3-9" -> "Original Prusa MK3.9 0.4 nozzle";
            case "prusa-mk4" -> "Original Prusa MK4 0.4 nozzle";
            case "prusa-xl-1-tool" -> "Original Prusa XL 0.4 nozzle";
            case "prusa-xl-2-tool" -> "Original Prusa XL - 2T 0.4 nozzle";
            case "prusa-xl-5-tool" -> "Original Prusa XL - 5T 0.4 nozzle";
            case "snapmaker-j1", "snapmaker-j1s" -> "Snapmaker J1 (0.4 nozzle)";
            case "snapmaker-2-0-a250", "snapmaker-2-0-a250t", "snapmaker-2-0-f250" -> "Snapmaker A250 (0.4 nozzle)";
            case "snapmaker-2-0-a350", "snapmaker-2-0-a350t", "snapmaker-2-0-f350" -> "Snapmaker A350 (0.4 nozzle)";
            default -> "";
        };
    }

    private static Path catalog(Path executable, String id) throws IOException {
        String file = id.startsWith("prusa-") ? "PrusaResearch.ini" : "Snapmaker.ini";
        var bin = executable.toAbsolutePath().getParent();
        if (bin == null) throw new IOException("Invalid PrusaSlicer executable");
        var locations = List.of(
                "resources/profiles",
                "../Resources/profiles",
                "share/PrusaSlicer/profiles",
                "usr/share/PrusaSlicer/profiles",
                "usr/share/prusa-slicer/profiles",
                "usr/bin/resources/profiles",
                "../share/PrusaSlicer/profiles",
                "../share/prusa-slicer/profiles");
        for (String location : locations) {
            Path candidate = bin.resolve(location).resolve(file).normalize();
            if (Files.isRegularFile(candidate)) return candidate;
        }
        if (executable.getParent() == null) {
            for (String root : List.of("/usr/share/PrusaSlicer/profiles", "/usr/share/prusa-slicer/profiles")) {
                var candidate = Path.of(root, file);
                if (Files.isRegularFile(candidate)) return candidate;
            }
        }
        throw new IOException("Missing " + file + " for " + id
                + ". Install the complete PrusaSlicer distribution or configure a printer INI.");
    }

    private static Map<String, String> read(Path file, String name) throws IOException {
        return parse(Files.readAllLines(file), name);
    }

    private static Map<String, String> parse(List<String> lines, String name) throws IOException {
        var sections = new HashMap<String, Map<String, String>>();
        Map<String, String> current = new HashMap<>();
        sections.put("", current);
        for (String raw : lines) {
            String line = raw.strip();
            if (line.startsWith("[") && line.endsWith("]")) {
                current = null;
                if (line.startsWith("[printer:")) {
                    current = new HashMap<>();
                    sections.put(line.substring(9, line.length() - 1), current);
                }
            } else if (current != null && !line.startsWith("#") && !line.startsWith(";")) {
                int at = line.indexOf('=');
                if (at > 0) {
                    current.put(
                            line.substring(0, at).strip(),
                            line.substring(at + 1).strip());
                }
            }
        }
        if (name.equals("Original Prusa MK3.5 0.4 nozzle")
                && sections.containsKey("Original Prusa MK3.5 & MK3.5S 0.4 nozzle")) {
            name = "Original Prusa MK3.5 & MK3.5S 0.4 nozzle";
        }
        var result = new HashMap<String, String>();
        inherit(sections, name, new HashSet<>(), result);
        return result;
    }

    private static void inherit(
            Map<String, Map<String, String>> sections, String name, Set<String> stack, Map<String, String> target)
            throws IOException {
        var values = sections.get(name);
        if (values == null || !stack.add(name)) {
            throw new IOException("Missing or cyclic PrusaSlicer printer preset: " + name);
        }
        for (String parent : values.getOrDefault("inherits", "").split(";")) {
            if (!parent.isBlank()) inherit(sections, parent.strip(), stack, target);
        }
        stack.remove(name);
        target.putAll(values);
    }

    private static Map<String, String> bundled(String id) throws IOException {
        try (var input = PrusaMachinePreset.class.getResourceAsStream("prusa-machines.ini")) {
            if (input == null) throw new IOException("Missing Prusa machine catalog");
            var lines = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList();
            if (!lines.contains("[printer:" + id + "]")) {
                throw new IOException("No matching PrusaSlicer machine preset for " + id
                        + ". Configure a full printer INI with printer_settings_id = " + id);
            }
            return parse(lines, id);
        }
    }

    private static Map<String, String> resolve(Path executable, Path custom, String id) throws IOException {
        if (custom != null) return read(custom, "");
        if (id.equals("snapmaker-original") || id.equals("snapmaker-2-0-a150")) {
            return Map.of(
                    "printer_model",
                    id,
                    "nozzle_diameter",
                    "0.4",
                    "gcode_flavor",
                    "marlin",
                    "use_relative_e_distances",
                    "1",
                    "layer_gcode",
                    "G92 E0",
                    "start_gcode",
                    LUBAN_START,
                    "end_gcode",
                    LUBAN_END);
        }
        String name = section(id);
        return name.isEmpty() ? bundled(id) : read(catalog(executable, id), name);
    }

    static void apply(ManufacturingModel model, Map<String, String> settings, Path executable, Path custom)
            throws IOException {
        var printer = model.profile().printer();
        String id = printer.id();
        if (id.startsWith("bambu-lab-")) {
            if (id.equals("bambu-lab-h3c")) throw new IOException("Select Bambu Studio for " + id);
            throw new IOException("Select OrcaSlicer with a matching Bambu Lab machine preset for " + id);
        }
        if (custom == null) validateBed(model);
        var machine = resolve(executable, custom, id);
        if (custom != null && !id.equals(machine.get("printer_settings_id"))) {
            throw new IOException("PrusaSlicer profile must specify printer_settings_id = " + id);
        }
        for (String key : List.of("printer_model", "gcode_flavor", "start_gcode", "end_gcode", "nozzle_diameter")) {
            if (machine.getOrDefault(key, "").isBlank()) throw new IOException("Missing " + key + " for " + id);
        }

        if (machine.get("printer_model").equalsIgnoreCase("Generic Marlin")
                || machine.get("start_gcode").equals(settings.get("start_gcode"))) {
            throw new IOException("Generic Marlin startup is not a machine preset for " + id);
        }
        validateHardware(model, machine, settings);
        copyMachineSettings(machine, settings);
        if (custom == null && id.equals("prusa-pro-ht90")) {
            String material = settings.get("filament_type");
            for (String key : List.of(
                    "start_filament_gcode",
                    "end_filament_gcode",
                    "chamber_minimal_temperature",
                    "chamber_temperature")) {
                String value = machine.get(material + "." + key);
                if (value == null) throw new IOException("Missing HT90 settings for " + material);
                settings.put(key, value);
            }
        }
    }

    private static void validateBed(ManufacturingModel model) throws IOException {
        var printer = model.profile().printer();
        if (printer.id().equals("prusa-i3-3mm")
                && (Math.abs(model.profile().material().filamentDiameter() - 2.9) > 0.0001
                        || printer.bed().stream().anyMatch(point -> point.y() < 3))) {
            throw new IOException("Refresh the prusa-i3-3mm profile for 2.9 mm filament and the offset bed");
        }
        if (printer.id().equals("prusa-pro-ht90") && printer.bed().stream().noneMatch(point -> point.x() < 0)) {
            throw new IOException("Refresh the prusa-pro-ht90 printer profile to use a centered bed");
        }
    }

    private static void validateHardware(
            ManufacturingModel model, Map<String, String> machine, Map<String, String> settings) throws IOException {
        var printer = model.profile().printer();
        String id = printer.id();
        var diameters = machine.get("nozzle_diameter").split(",", -1);
        if (machine.containsKey("max_print_height")) {
            try {
                double height = Double.parseDouble(machine.get("max_print_height"));
                if (!(height >= printer.usableHeight())) {
                    throw new IOException(
                            "Build height exceeds the machine preset for " + id + ". Refresh the printer profile.");
                }
            } catch (NumberFormatException invalid) {
                throw new IOException("Invalid build height for " + id, invalid);
            }
        }
        var hardware = model.setup().printerSnapshot();
        if (hardware == null
                || hardware.toolCount() != diameters.length
                || hardware.filamentDiameter() != model.profile().material().filamentDiameter()
                || settings.get("nozzle_diameter").split(",").length > diameters.length) {
            throw new IOException("PrusaSlicer tool count or filament diameter mismatch for " + id);
        }
        for (String diameter : diameters) {
            try {
                if (Double.parseDouble(diameter) != printer.nozzleMm()) {
                    throw new IOException("Nozzle mismatch for " + id);
                }
            } catch (NumberFormatException invalid) {
                throw new IOException("Invalid nozzle diameter for " + id, invalid);
            }
        }
    }

    private static void copyMachineSettings(Map<String, String> machine, Map<String, String> settings) {
        for (String key : List.of(
                "printer_variant",
                "nozzle_high_flow",
                "travel_ramping_lift",
                "travel_max_lift",
                "travel_slope",
                "travel_lift_before_obstacle",
                "multimaterial_purging",
                "retract_restart_extra_toolchange",
                "retract_before_travel",
                "retract_before_wipe",
                "retract_layer_change",
                "single_extruder_multi_material",
                "printer_model",
                "gcode_flavor",
                "start_gcode",
                "end_gcode",
                "nozzle_diameter",
                "toolchange_gcode",
                "before_layer_gcode",
                "layer_gcode",
                "autoemit_temperature_commands",
                "use_relative_e_distances",
                "extruder_offset",
                "retract_length",
                "retract_lift",
                "retract_speed",
                "deretract_speed",
                "retract_length_toolchange",
                "wipe")) {
            if (machine.containsKey(key)) settings.put(key, machine.get(key));
        }
        machine.forEach((key, value) -> {
            if (key.startsWith("machine_max_") && settings.containsKey(key)) settings.put(key, value);
        });
    }
}
