package dev.voxelbrew.exporter.printing;

import static dev.voxelbrew.api.model.units.Measurements.*;

import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.printing.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/** Pinned, fully resolved base profile plus explicit document-owned overrides. */
public final class PrusaConfiguration {
    // Snapmaker U1 (0.4 nozzle) Orca sequence adapted to PrusaSlicer placeholders.
    // Use the firmware's full mesh and default plate offset.
    private static final String U1_START = """
            SET_PRINT_AUTO_BED_LEVELING ENABLE=1
            PRINT_START
            M140 S[first_layer_bed_temperature]
            M104 T[initial_tool] S140
            G28 X Y
            T[initial_tool]
            G90
            SM_PRINT_AUTO_FEED EXTRUDER=[initial_tool]
            M109 T[initial_tool] S{first_layer_temperature[initial_tool]}
            SM_PRINT_PREEXTRUDE_FILAMENT INDEX=[initial_tool]
            M106 S255
            MOVE_TO_DISCARD_FILAMENT_POSITION
            M109 S{first_layer_temperature[initial_tool] - 90}
            ROUGHLY_CLEAN_NOZZLE_WITH_DISCARD
            MOVE_TO_XY_IDLE_POSITION_EXTRUDER
            M107
            G28 Z I140 J140
            DETECT_BED_PLATE
            M106 S255
            G90
            G0 Z5 F10000
            MOVE_TO_DISCARD_FILAMENT_POSITION
            M109 S{first_layer_temperature[initial_tool] - 50}
            ROUGHLY_CLEAN_NOZZLE
            MOVE_TO_XY_IDLE_POSITION_EXTRUDER
            FINELY_CLEAN_NOZZLE_STAGE_1
            M104 S{first_layer_temperature[initial_tool] - 90}
            G0 Z5 F10000
            MOVE_TO_DISCARD_FILAMENT_POSITION
            ROUGHLY_CLEAN_NOZZLE
            MOVE_TO_XY_IDLE_POSITION_EXTRUDER
            FINELY_CLEAN_NOZZLE_STAGE_2
            M109 S{first_layer_temperature[initial_tool] - 90}
            M190 S[first_layer_bed_temperature]
            M107
            G90
            G0 Z5 F10000
            G28 Z
            BED_MESH_CALIBRATE ADAPTIVE=0
            G90
            G1 Z1.5
            G0 X85 Y1 Z2 F18000
            M109 S{first_layer_temperature[initial_tool]}
            G1 Z0.2
            M83
            G1 X185 E15 F360
            G1 Z1.5
            G92 E0
            """.strip().replace("\n", "\\n");

    private static String amount(javax.measure.Quantity<?> quantity, javax.measure.Unit<?> unit) {
        return Double.toString(value(quantity, unit));
    }

    private static SortedMap<String, String> readBaseSettings() throws IOException {
        var result = new TreeMap<String, String>();
        try (var input = Objects.requireNonNull(PrusaConfiguration.class.getResourceAsStream("prusa-2.9.8.ini"));
                var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith("#") || line.startsWith(";") || !line.contains("=")) continue;
                int at = line.indexOf('=');
                result.put(line.substring(0, at).strip(), line.substring(at + 1).strip());
            }
        }
        return result;
    }

    private static void addProcessOptions(Map<String, String> result, ManufacturingModel model) {
        var options = SliceProcessOptions.read(model.setup());
        var pattern = options.patternAtDensity(model.profile().process().infillPercent());
        if (pattern != SliceProcessOptions.InfillPattern.DEFAULT) {
            result.put("fill_pattern", pattern.prusaId());
        }
        if (options.topLayers() != null) {
            result.put("top_solid_layers", options.topLayers().toString());
        }
        if (options.bottomLayers() != null) {
            result.put("bottom_solid_layers", options.bottomLayers().toString());
        }
    }

    private static String density(String material) {
        return switch (material) {
            case "PETG" -> "1.27";
            case "ABS" -> "1.04";
            case "ASA" -> "1.07";
            case "TPU" -> "1.22";
            default -> "1.24";
        };
    }

    public static SortedMap<String, String> settings(ManufacturingModel model) throws IOException {
        String path = System.getProperty("voxelbrew.slicer", System.getenv("VOXELBREW_SLICER"));
        return settings(model, Path.of(path == null || path.isBlank() ? "prusa-slicer" : path), null);
    }

    public static SortedMap<String, String> settings(ManufacturingModel model, Path executable, Path custom)
            throws IOException {
        var result = readBaseSettings();
        var profile = model.profile();
        var p = profile.process();
        var material = profile.material();
        var nozzle = NozzleTemperature.read(model.setup());
        var filaments = PlateFilaments.read(model.setup().workspaceSettings());
        String bedTemperature =
                Integer.toString(filaments.bedTarget(model.setup()).requireCelsius());
        result.put(
                "bed_shape",
                profile.printer().bed().stream().map(v -> v.x() + "x" + v.y()).collect(Collectors.joining(",")));
        result.put("max_print_height", amount(profile.printer().usableHeightQuantity(), MILLIMETRE));
        result.put("nozzle_diameter", amount(profile.printer().nozzleDiameterQuantity(), MILLIMETRE));
        if (profile.printer().id().equals("snapmaker-u1")) {
            result.put("printer_model", "Snapmaker U1");
            result.put("gcode_flavor", "klipper");
            result.put("autoemit_temperature_commands", "0");
            result.put("start_gcode", U1_START);
        } else {
            String firmware = profile.printer().firmware();
            result.put("gcode_flavor", firmware.equals("vendor") ? "marlin2" : firmware);
        }
        for (var key : List.of(
                "extrusion_width",
                "first_layer_extrusion_width",
                "infill_extrusion_width",
                "perimeter_extrusion_width",
                "solid_infill_extrusion_width",
                "top_infill_extrusion_width")) {
            result.put(key, Double.toString(profile.printer().nozzleMm() * 1.125));
        }
        result.put(
                "support_material_extrusion_width",
                Double.toString(profile.printer().nozzleMm()));
        result.put("filament_type", material.id());
        result.put("filament_diameter", amount(material.filamentDiameterQuantity(), MILLIMETRE));
        result.put("filament_density", density(material.id()));
        for (var key : List.of("temperature", "first_layer_temperature")) {
            result.put(key, Double.toString(nozzle.target(material.nozzleTemperature())));
        }
        for (var key : List.of("bed_temperature", "first_layer_bed_temperature")) {
            result.put(key, bedTemperature);
        }
        result.put("layer_height", amount(p.layerHeightQuantity(), MILLIMETRE));
        result.put("first_layer_height", amount(p.layerHeightQuantity(), MILLIMETRE));
        result.put("perimeters", Integer.toString(p.walls()));
        result.put("fill_density", amount(p.infillQuantity(), PERCENT) + "%");
        addProcessOptions(result, model);
        boolean enforce = model.setup().supports().stream().anyMatch(s -> s.role() == SupportVolume.Role.ENFORCER);
        result.put("support_material", p.automaticSupports() || enforce ? "1" : "0");
        result.put("support_material_auto", p.automaticSupports() ? "1" : "0");
        result.put("support_material_buildplate_only", p.supportsOnBedOnly() ? "1" : "0");
        result.put("support_material_threshold", amount(p.supportThresholdQuantity(), DEGREE));
        result.put("support_material_contact_distance", amount(p.supportContactGapQuantity(), MILLIMETRE));
        result.put("support_material_bottom_contact_distance", amount(p.supportContactGapQuantity(), MILLIMETRE));
        result.put("support_material_interface_layers", Integer.toString(p.interfaceLayers()));
        result.put("support_material_bottom_interface_layers", Integer.toString(p.interfaceLayers()));
        result.put("brim_width", amount(p.brimWidthQuantity(), MILLIMETRE));
        result.put("raft_layers", Integer.toString(p.raftLayers()));
        result.put("printer_settings_id", profile.printer().id());
        result.put("filament_settings_id", material.id());
        result.put("print_settings_id", "VoxelBrew-explicit-process");
        var slots = filaments.slots();
        if (!slots.isEmpty()) {
            var materials = slots.stream()
                    .map(slot -> PrintProfile.resolve(model.setup()
                                    .withProfile(
                                            model.setup().backendId(),
                                            model.setup().printerId(),
                                            slot.material(),
                                            p))
                            .material())
                    .toList();
            String types = materials.stream().map(PrintProfile.Material::id).collect(Collectors.joining(";"));
            result.put("filament_type", types);
            result.put("filament_settings_id", types);
            result.put(
                    "filament_colour",
                    slots.stream().map(dev.voxelbrew.api.model.BodyStyle::color).collect(Collectors.joining(";")));
            result.put(
                    "nozzle_diameter",
                    String.join(",", Collections.nCopies(slots.size(), result.get("nozzle_diameter"))));
            result.put(
                    "filament_density",
                    materials.stream().map(filament -> density(filament.id())).collect(Collectors.joining(",")));
            for (String key : List.of("temperature", "first_layer_temperature")) {
                result.put(
                        key,
                        materials.stream()
                                .map(m -> Integer.toString((int) nozzle.target(m.nozzleTemperature())))
                                .collect(Collectors.joining(",")));
            }
            for (String key : List.of("bed_temperature", "first_layer_bed_temperature")) {
                result.put(key, String.join(",", Collections.nCopies(slots.size(), bedTemperature)));
            }
        }
        if (requiresMachinePreset(model)) PrusaMachinePreset.apply(model, result, executable, custom);
        return Collections.unmodifiableSortedMap(result);
    }

    public static boolean requiresMachinePreset(ManufacturingModel model) {
        var snapshot = model.setup().printerSnapshot();
        return !model.profile().printer().id().equals("snapmaker-u1")
                && (model.profile().printer().firmware().equals("vendor")
                        || (snapshot != null && !snapshot.genericGcode()));
    }

    public static String ini(ManufacturingModel model) throws IOException {
        return ini(settings(model));
    }

    public static String ini(SortedMap<String, String> settings) {
        var out = new StringBuilder("# VoxelBrew / PrusaSlicer 2.9.8 / millimeters\n");
        for (var entry : settings.entrySet()) {
            out.append(entry.getKey()).append(" = ").append(entry.getValue()).append('\n');
        }
        return out.toString();
    }

    private PrusaConfiguration() {}
}
