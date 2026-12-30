package dev.voxelbrew.slicer;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.printer.DefaultPrinterProfileCatalog;
import dev.voxelbrew.printer.ProfileHardware;
import dev.voxelbrew.slicer.internal.BundledSlicers;
import dev.voxelbrew.slicer.orca.OrcaSlicerProvider;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@EnabledIfEnvironmentVariable(named = "VOXELBREW_ORCA_TEST", matches = ".+")
class OrcaSlicerIntegrationTest {
    @TempDir
    Path directory;

    @Test
    @EnabledIfEnvironmentVariable(named = "VOXELBREW_BAMBU_TEST", matches = ".+")
    void bambuStudioSlicesH3C() throws Exception {
        var session = PrintingTest.reference();
        var catalog = new DefaultPrinterProfileCatalog(directory.resolve("profiles")).load();
        var setup =
                session.document().printSetup().withPrinter(ProfileHardware.resolve(catalog.require("bambu-lab-h3c")));
        session.setPrintSetup(setup.withProfile("bambu-studio", "bambu-lab-h3c", "PLA", setup.process()));
        var model = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        var result = SliceService.slice(
                        new dev.voxelbrew.slicer.orca.BambuStudioProvider(),
                        model,
                        PlateFilaments.from(session.document(), model),
                        SlicerTestSupport.window(Map.of("executable", System.getenv("VOXELBREW_BAMBU_TEST"))),
                        new Cancellation(),
                        System.out::println)
                .orElseThrow();
        assertThat(result.job().modelLayers()).isNotEmpty();
        assertThat(result.artifact().format()).isEqualTo("gcode.3mf");
        assertThat(result.artifact().metadata()).containsEntry("model", "Bambu Lab H3C");
    }

    @ParameterizedTest
    @CsvSource({
        "prusa-core-one-plus, PLA, 60",
        "prusa-core-one-plus-gen2, PLA, 60",
        "prusa-core-one-l-plus, PLA, 60",
        "snapmaker-u1, PLA, 60",
        "snapmaker-u1, PETG, 85",
        "snapmaker-artisan-premium, PLA, 60",
        "prusa-core-one, PLA, 60",
        "prusa-core-one-l, PLA, 60",
        "prusa-mk4s, PLA, 60",
        "snapmaker-artisan, PLA, 60",
        "bambu-lab-p1s, ABS, 90",
        "bambu-lab-p1s, ASA, 100",
        "bambu-lab-a1-mini, TPU, 30",
        "bambu-lab-h2d, PLA, 65",
        "bambu-lab-a2l, PLA, 65",
        "bambu-lab-h2c, PLA, 65",
        "bambu-lab-h2d-pro, PLA, 65",
        "bambu-lab-h2s, PLA, 65",
        "bambu-lab-p1p, PLA, 65",
        "bambu-lab-p2s, PLA, 65",
        "bambu-lab-x1, PLA, 65",
        "bambu-lab-x1-carbon, PLA, 65",
        "bambu-lab-x1e, PLA, 65",
        "bambu-lab-x2d, PLA, 65",
        "bambu-lab-a1, PLA, 65"
    })
    void bundledCatalogSlicesNewFilamentPresets(String printer, String material, int bed) throws Exception {
        Path executable = Path.of(System.getenv("VOXELBREW_ORCA_TEST"), "orca", "orca-slicer.exe");
        var session = PrintingTest.reference();
        var catalog = new DefaultPrinterProfileCatalog(directory.resolve("profiles")).load();
        var setup = session.document().printSetup().withPrinter(ProfileHardware.resolve(catalog.require(printer)));
        session.setPrintSetup(setup.withProfile("orca", printer, material, setup.process()));
        var model = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        var result = SliceService.slice(
                        new OrcaSlicerProvider(),
                        model,
                        PlateFilaments.from(session.document(), model),
                        BundledSlicers.window(
                                UUID.fromString("f5893e13-b7d8-45bc-92c4-73ff47be535f"), executable.toString()),
                        new Cancellation(),
                        System.out::println)
                .orElseThrow();
        assertThat(result.job().modelLayers()).isNotEmpty();
        assertThat(result.artifact().metadata().get("backend_version")).contains("2.5.5");
        assertThat(result.artifact().format()).isEqualTo(printer.startsWith("bambu-lab-") ? "gcode.3mf" : "gcode");
        if (printer.startsWith("prusa-")) assertThat(result.job().lines()).anyMatch(line -> line.startsWith("G29"));
        if (printer.startsWith("snapmaker-")) assertThat(result.job().lines()).anyMatch(line -> line.startsWith("T0"));
        if (printer.equals("snapmaker-u1")) {
            assertThat(result.job().lines().stream().map(String::strip))
                    .containsSubsequence(
                            "SET_PRINT_AUTO_BED_LEVELING ENABLE=1", "PRINT_START", "G28 X Y", "T0", "M190 S" + bed)
                    .anyMatch(line -> line.startsWith("BED_MESH_CALIBRATE "));
        }
        assertThat(result.job().lines()).contains("; filament_type = " + material);
        PrintingTest.assertBedTarget(result.job().lines(), bed);
        if (material.equals("TPU")) {
            assertThat(result.job().lines())
                    .anyMatch(line -> line.startsWith("; filament_settings_id = ") && line.contains("Generic TPU"));
        }
    }

    @Test
    void realOrcaPackagePreservesPreviewAndDocumentBytes() throws Exception {
        Path fixtures = Path.of(System.getenv("VOXELBREW_ORCA_TEST"));
        var options = Map.of(
                "executable",
                fixtures.resolve("orca/orca-slicer.exe").toString(),
                "machine",
                fixtures.resolve("machine.json").toString(),
                "process",
                fixtures.resolve("process.json").toString(),
                "filament",
                fixtures.resolve("filament.json").toString());
        var session = PrintingTest.reference();
        var catalog = new DefaultPrinterProfileCatalog(directory.resolve("profiles")).load();
        var setup =
                session.document().printSetup().withPrinter(ProfileHardware.resolve(catalog.require("bambu-lab-a1")));
        var bed = new BedSettings(BedSettings.Surface.SUPERTACK, 48);
        session.setPrintSetup(new NozzleTemperature(215)
                .apply(bed.apply(setup.withProfile("orca", setup.printerId(), setup.materialId(), setup.process()))));
        var model = PrintingTest.twoFilamentModel(session, true);
        session.setBodyStyle("other.body", new dev.voxelbrew.api.model.BodyStyle("PLA", "#55BB22"));
        var palette = PlateFilaments.from(session.document(), model);
        var result = SliceService.slice(
                        new OrcaSlicerProvider(),
                        model,
                        palette,
                        SlicerTestSupport.window(options),
                        new Cancellation(),
                        System.out::println)
                .orElseThrow();
        assertThat(PlateFilaments.read(result.artifact().metadata())).isEqualTo(palette);
        PrintingTest.assertBedTarget(result.job().lines(), 48);
        assertThat(result.job().lines())
                .contains("; nozzle_temperature = 215,215", "; nozzle_temperature_initial_layer = 215,215");
        assertThat(result.job().lines())
                .anyMatch(line ->
                        line.startsWith("; filament_colour") && line.contains("#55BB22") && line.contains("#AA0033"));
        var usage = dev.voxelbrew.importer.FilamentUsage.fromLines(result.job().lines());
        assertThat(usage.filaments())
                .extracting(dev.voxelbrew.importer.FilamentUsage.Filament::slot)
                .containsExactly(1, 2);
        assertThat(result.artifact()).isNotNull();
        assertThat(result.job().modelLayers().isEmpty()).isFalse();
        assertThat(result.artifact().metadata().get("model")).isEqualTo("Bambu Lab A1");
        Path packageFile = directory.resolve("plate.gcode.3mf");
        Files.write(packageFile, result.artifact().bytes());
        try (var zip = new ZipFile(packageFile.toFile())) {
            assertThat(zip.getEntry("Metadata/plate_1.gcode")).isNotNull();
        }
        var document = session.document()
                .withGcode(Map.of(setup.activePlateId(), result.job().lines()))
                .withPrintArtifacts(Map.of(setup.activePlateId(), result.artifact()));
        var reopened = DocumentCodec.decode(DocumentCodec.encode(document));
        assertThat(reopened.printArtifacts().get(setup.activePlateId()).bytes())
                .containsExactly(result.artifact().bytes());
    }
}
