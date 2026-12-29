package dev.voxelbrew.exporter;

import com.google.gson.Gson;
import dev.voxelbrew.api.model.BodyStyle;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.printing.PlateFilaments;
import dev.voxelbrew.engine.printing.SliceProcessOptions;
import dev.voxelbrew.util.preferences.PrinterProfileGcode;
import java.util.*;

final class OrcaProjectSettings {
    static String json(PrintSetup setup, PrintProfile profile, PlateFilaments palette) {
        var settings = new LinkedHashMap<String, Object>();
        var process = profile.process();
        settings.put("version", "2.5.0");
        settings.put("layer_height", Double.toString(process.layerHeight()));
        settings.put("initial_layer_print_height", Double.toString(process.layerHeight()));
        settings.put("wall_loops", Integer.toString(process.walls()));
        settings.put("sparse_infill_density", process.infillPercent() + "%");
        var options = SliceProcessOptions.read(setup);
        var pattern = options.pattern();
        if (pattern != SliceProcessOptions.InfillPattern.DEFAULT) {
            settings.put("sparse_infill_pattern", pattern.prusaId());
        }
        if (options.topLayers() != null) {
            settings.put("top_shell_layers", options.topLayers().toString());
            settings.put("top_shell_thickness", "0");
        }
        if (options.bottomLayers() != null) {
            settings.put("bottom_shell_layers", options.bottomLayers().toString());
            settings.put("bottom_shell_thickness", "0");
        }
        boolean enforcers = !setup.supportsDisabled()
                && setup.plates().stream()
                        .flatMap(plate -> plate.supports().stream())
                        .anyMatch(support -> support.role() == SupportVolume.Role.ENFORCER);
        settings.put("enable_support", flag(process.automaticSupports() || enforcers));
        settings.put("support_type", process.automaticSupports() ? "normal(auto)" : "normal(manual)");
        settings.put("support_on_build_plate_only", flag(process.supportsOnBedOnly()));
        settings.put("support_threshold_angle", Double.toString(process.supportThreshold()));
        settings.put("support_top_z_distance", Double.toString(process.supportContactGap()));
        settings.put("support_bottom_z_distance", Double.toString(process.supportContactGap()));
        settings.put("support_interface_top_layers", Integer.toString(process.interfaceLayers()));
        settings.put("support_interface_bottom_layers", Integer.toString(process.interfaceLayers()));
        settings.put("brim_width", Double.toString(process.brimWidth()));
        settings.put("brim_type", process.brimWidth() > 0 ? "outer_only" : "no_brim");
        settings.put("raft_layers", Integer.toString(process.raftLayers()));

        var printer = profile.printer();
        settings.put("printer_model", printer.id());
        settings.put("printable_area", polygon(printer.bed()));
        // Orca treats an absent value and its default 0x0 sentinel as different beds.
        // Write the sentinel explicitly so it does not move objects when it reloads the project.
        settings.put(
                "bed_exclude_area",
                printer.excludedZones().isEmpty()
                        ? List.of("0x0")
                        : printer.excludedZones().stream()
                                .flatMap(zone -> polygon(zone).stream())
                                .toList());
        settings.put("printable_height", Double.toString(printer.usableHeight()));
        settings.put("nozzle_diameter", List.of(Double.toString(printer.nozzleMm())));
        settings.put("gcode_flavor", printer.firmware().equals("vendor") ? "marlin2" : printer.firmware());
        PrinterProfileGcode.projectOverride(setup.workspaceSettings()).ifPresent(commands -> {
            settings.put("machine_start_gcode", commands.before());
            settings.put("machine_end_gcode", commands.after());
        });
        addFilaments(settings, setup, profile, palette);
        return new Gson().toJson(settings);
    }

    private static void addFilaments(
            Map<String, Object> settings, PrintSetup setup, PrintProfile profile, PlateFilaments palette) {
        var materials = palette.slots().isEmpty()
                ? List.of(profile.material())
                : palette.slots().stream()
                        .map(slot ->
                                PrintProfile.materialPreset(slot.material()).orElse(profile.material()))
                        .toList();
        settings.put(
                "filament_type",
                materials.stream().map(PrintProfile.Material::id).toList());
        settings.put(
                "filament_diameter",
                Collections.nCopies(
                        materials.size(), Double.toString(profile.material().filamentDiameter())));
        if (!palette.slots().isEmpty()) {
            settings.put(
                    "filament_colour",
                    palette.slots().stream().map(BodyStyle::color).toList());
        }
        var nozzle = NozzleTemperature.read(setup);
        var temperatures = materials.stream()
                .map(material -> Long.toString(Math.round(nozzle.target(material.nozzleTemperature()))))
                .toList();
        settings.put("nozzle_temperature", temperatures);
        settings.put("nozzle_temperature_initial_layer", temperatures);
        var bed = BedSettings.read(setup);
        var surface = switch (bed.surface()) {
            case TEXTURED_PEI, CUSTOM -> "Textured PEI Plate";
            case SMOOTH_PEI, HIGH_TEMP, BAMBU_3D_EFFECT, GRAPHIC_EFFECT -> "High Temp Plate";
            case SUPERTACK -> "Supertack Plate";
        };
        var bedKey = switch (bed.surface()) {
            case TEXTURED_PEI, CUSTOM -> "textured_plate_temp";
            case SMOOTH_PEI, HIGH_TEMP, BAMBU_3D_EFFECT, GRAPHIC_EFFECT -> "hot_plate_temp";
            case SUPERTACK -> "supertack_plate_temp";
        };
        settings.put("curr_bed_type", surface);
        var bedTemperatures = materials.stream()
                .map(material -> Integer.toString(
                        bed.target(setup, List.of(material.id())).requireCelsius()))
                .toList();
        settings.put(bedKey, bedTemperatures);
        settings.put(bedKey + "_initial_layer", bedTemperatures);
    }

    private static List<String> polygon(List<PrintProfile.Point> points) {
        return points.stream().map(point -> point.x() + "x" + point.y()).toList();
    }

    private static String flag(boolean enabled) {
        return enabled ? "1" : "0";
    }

    private OrcaProjectSettings() {}
}
