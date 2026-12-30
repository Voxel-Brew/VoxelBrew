package dev.voxelbrew.slicer.cura;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.util.preferences.PrinterProfileGcode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CuraSlicerBackendTest {
    @TempDir
    Path directory;

    @Test
    void vendorRequiresMatchingMachineAndKeepsItsDialectAndCommands() throws Exception {
        var catalog = new dev.voxelbrew.printer.DefaultPrinterProfileCatalog(directory).load();
        var setup = PrintSetup.empty()
                .withPrinter(dev.voxelbrew.printer.ProfileHardware.resolve(catalog.require("snapmaker-j1")));
        var model = new ManufacturingModel("document", "revision", setup, PrintProfile.resolve(setup), Map.of());
        var file = directory.resolve("machine.properties");
        var backend = (CuraSlicerBackend) new CuraSlicerBackend().configure(Map.of("settings", file.toString()));
        String profile =
                "voxelbrew.printer_id=snapmaker-j1\nmachine_gcode_flavor=Marlin\nmachine_start_gcode=T0\nmachine_end_gcode=M107\n";
        for (String invalid :
                List.of("", profile.replace("snapmaker-j1", "snapmaker-j1s"), profile.replace("T0", ""))) {
            Files.writeString(file, invalid);
            assertThatThrownBy(() -> backend.settings(model))
                    .isInstanceOf(dev.voxelbrew.api.slicer.SlicerException.Configuration.class);
        }
        Files.writeString(file, profile);
        assertThat(backend.settings(model))
                .containsEntry("machine_start_gcode", "T0")
                .containsEntry("machine_end_gcode", "M107")
                .containsEntry("machine_gcode_flavor", "Marlin")
                .containsEntry("machine_extruder_count", "2")
                .doesNotContainKey("voxelbrew.printer_id");
    }

    @Test
    void curaSettingsRespectDocumentAndRejectUnsupportedInstructions() throws Exception {
        var setup = PrintSetup.empty();
        var model = new ManufacturingModel("document", "revision", setup, PrintProfile.resolve(setup), Map.of());
        Path file = directory.resolve("cura settings.properties");
        Files.writeString(file, "speed_print=35\nlayer_height=9\nsupport_enable=true\n");
        var backend = (CuraSlicerBackend) new CuraSlicerBackend().configure(Map.of("settings", file.toString()));
        var settings = backend.settings(model);
        assertThat(settings).containsEntry("infill_pattern", "lines").containsEntry("infill_line_distance", "2.0");
        assertThat(settings.get("speed_print")).isEqualTo("35");
        assertThat(settings.get("layer_height")).isEqualTo("0.2");
        assertThat(settings.get("support_enable")).isEqualTo("false");
        assertThat(settings.get("center_object")).isEqualTo("false");
        assertThatThrownBy(() -> settings.put("layer_height", "1")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> backend.slice(new dev.voxelbrew.slicer.internal.ProcessSlicer.Request(
                        model,
                        file,
                        Path.of("unused"),
                        new dev.voxelbrew.slicer.internal.ProcessSlicer.Probe("test", java.util.Set.of()),
                        directory,
                        directory.resolve("out.gcode"),
                        new PrinterProfileGcode("", ""),
                        new Cancellation(),
                        line -> {})))
                .isInstanceOf(dev.voxelbrew.api.slicer.SlicerException.Configuration.class);
    }

    @Test
    void curaAppliesPatternSpacingAndSolidLayerCounts() throws Exception {
        var options = new SliceProcessOptions(SliceProcessOptions.InfillPattern.TRIANGLES, 6, 0);
        var setup = new BedSettings(BedSettings.Surface.SMOOTH_PEI, 52)
                .apply(PrintSetup.empty().withWorkspaceSettings(options.applyTo(Map.of())));
        var model = new ManufacturingModel("document", "revision", setup, PrintProfile.resolve(setup), Map.of());
        assertThat(new CuraSlicerBackend().settings(model))
                .containsEntry("material_bed_temperature", "52")
                .containsEntry("material_bed_temperature_layer_0", "52")
                .containsEntry(
                        "material_print_temperature",
                        Double.toString(model.profile().material().nozzleTemperature()))
                .containsEntry("infill_pattern", "triangles")
                .containsEntry("infill_line_distance", "6.0")
                .containsEntry("top_layers", "6")
                .containsEntry("bottom_layers", "0")
                .containsEntry("initial_bottom_layers", "0");
    }

    @Test
    void curaOverridesTheNozzleTemperatureForAllLayers() throws Exception {
        var setup = new NozzleTemperature(225).apply(PrintSetup.empty());
        var model = new ManufacturingModel("document", "revision", setup, PrintProfile.resolve(setup), Map.of());
        assertThat(new CuraSlicerBackend().settings(model))
                .containsEntry("material_print_temperature", "225.0")
                .containsEntry("material_print_temperature_layer_0", "225.0");
    }

    @ParameterizedTest
    @CsvSource({"ABS, 255.0, 100", "ASA, 260.0, 105", "TPU, 235.0, 60"})
    void curaUsesTheSelectedFilamentPreset(String material, String nozzle, String bed) throws Exception {
        var defaults = PrintSetup.empty();
        var setup = defaults.withProfile("cura", defaults.printerId(), material, defaults.process());
        var model = new ManufacturingModel("document", "revision", setup, PrintProfile.resolve(setup), Map.of());
        assertThat(new CuraSlicerBackend().settings(model))
                .containsEntry("material_type", material)
                .containsEntry("material_print_temperature", nozzle)
                .containsEntry("material_print_temperature_layer_0", nozzle)
                .containsEntry("material_bed_temperature", bed);
    }
}
