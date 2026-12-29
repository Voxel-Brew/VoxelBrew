package dev.voxelbrew.exporter.printing;

import dev.voxelbrew.api.model.printing.ManufacturingModel;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import lombok.experimental.UtilityClass;

/** Resolve the printer section from the selected PrusaSlicer installation, without importing print or filament presets. */
@UtilityClass
class PrusaMachinePreset {
    private static String section(String id) {
        return switch (id) {
            case "prusa-mk2s" -> "Original Prusa i3 MK2S";
            case "prusa-mk2-5" -> "Original Prusa i3 MK2.5";
            case "prusa-mk2-5s" -> "Original Prusa i3 MK2.5S";
            case "prusa-mk3" -> "Original Prusa i3 MK3";
            case "prusa-mk3s", "prusa-mk3s-plus" -> "Original Prusa i3 MK3S & MK3S+";
            case "prusa-mini", "prusa-mini-plus" -> "Original Prusa MINI & MINI+";
            case "prusa-mk3-5" -> "Original Prusa MK3.5 0.4 nozzle";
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
        var sections = new HashMap<String, Map<String, String>>();
        Map<String, String> current = new HashMap<>();
        sections.put("", current);
        for (String raw : Files.readAllLines(file)) {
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

    static void apply(ManufacturingModel model, Map<String, String> settings, Path executable, Path custom)
            throws IOException {
        var printer = model.profile().printer();
        String id = printer.id();
        if (id.startsWith("bambu-lab-")) {
            throw new IOException("Select OrcaSlicer with a matching Bambu Lab machine preset for " + id);
        }
        String name = section(id);
        if (custom == null && name.isEmpty()) {
            throw new IOException("No matching PrusaSlicer machine preset for " + id
                    + ". Configure a full printer INI with printer_settings_id = " + id);
        }
        var machine = custom == null ? read(catalog(executable, id), name) : read(custom, "");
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
