package dev.voxelbrew.slicer;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.exporter.printing.PrusaConfiguration;
import dev.voxelbrew.printer.ProfileHardware;
import dev.voxelbrew.util.preferences.PrinterProfileGcode;
import dev.voxelbrew.util.preferences.UserConfigServiceImpl;
import dev.voxelbrew.util.services.Services;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PrinterPresetSlicingTest {
    @TempDir
    Path directory;

    @Test
    void appliesExtraStartAndEndCommandsOnlyToTheSelectedPrinterProfile() throws Exception {
        var catalog = new dev.voxelbrew.printer.DefaultPrinterProfileCatalog(directory).load();
        var config = new UserConfigServiceImpl(directory.resolve("preferences"), "settings.properties");
        var movement = new PrinterProfileGcode("M117 profile-start\r\nG90", "M400\nM117 profile-end");
        movement.save(config, "snapmaker-u1");
        assertThat(PrinterProfileGcode.load(config, "generic-marlin-200-0.4"))
                .isEqualTo(new PrinterProfileGcode("", ""));
        var provider =
                new dev.voxelbrew.slicer.prusa.PrusaSlicerProvider(Services.load(TranslationService.class), config);
        var session = SlicerAcceptanceTest.cube();
        session.setPrintSetup(
                session.document().printSetup().withPrinter(ProfileHardware.resolve(catalog.require("snapmaker-u1"))));
        var model = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        var result = SliceService.slice(
                        provider, model, SlicerTestSupport.window(Map.of()), new Cancellation(), ignored -> {})
                .orElseThrow();
        var commands = result.job().lines().stream()
                .filter(line -> !line.isBlank() && !line.startsWith(";"))
                .toList();
        assertThat(commands)
                .containsSubsequence(
                        "M190 S60", "M117 profile-start", "G90", "M400", "M117 profile-end", "M104 S0", "M140 S0");
        var override = new PrinterProfileGcode("", "M117 project-end");
        var original = session.document();
        var setup = original.printSetup().withPrintTarget("test-u1");
        session.setPrintSetup(setup.withWorkspaceSettings(
                PrinterProfileGcode.withProjectOverride(setup.workspaceSettings(), Optional.of(override))));
        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(DocumentCodec.fingerprint(reopened)).isNotEqualTo(DocumentCodec.fingerprint(original));
        var projectModel = ManufacturingModels.evaluate(reopened, MeshOptions.DEFAULT);
        var projectJob = SliceService.slice(
                        provider, projectModel, SlicerTestSupport.window(Map.of()), new Cancellation(), ignored -> {})
                .orElseThrow();
        assertThat(projectJob.job().lines())
                .contains("M117 project-end")
                .doesNotContain("M117 profile-start", "M117 profile-end");
        assertThat(projectJob.artifact().metadata())
                .containsEntry(PrinterProfileGcode.ARTIFACT_KEY, override.fingerprint());
        assertThat(PrinterProfileGcode.resolve(config, "snapmaker-u1", setup.workspaceSettings()))
                .isEqualTo(movement);
    }

    @Test
    void snapmakerPetgSlicePreparesBedAndNozzleAndContainsDecodableThumbnails() throws Exception {
        var catalog = new dev.voxelbrew.printer.DefaultPrinterProfileCatalog(directory).load();
        var session = SlicerAcceptanceTest.cube();
        var setup =
                session.document().printSetup().withPrinter(ProfileHardware.resolve(catalog.require("snapmaker-u1")));
        var bed = new BedSettings(BedSettings.Surface.TEXTURED_PEI, 85);
        session.setPrintSetup(
                bed.apply(setup.withProfile(setup.backendId(), setup.printerId(), "PETG", setup.process())));
        var model = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        var target = directory.resolve("snapmaker.gcode");
        var result = SlicerTestSupport.slice(
                new dev.voxelbrew.slicer.prusa.PrusaSlicerProvider(),
                model,
                Map.of(),
                target,
                false,
                new Cancellation(),
                ignored -> {});
        var gcode = Files.readString(target, StandardCharsets.UTF_8);
        var commands = gcode.lines()
                .filter(line -> !line.isBlank() && !line.startsWith(";"))
                .toList();
        assertThat(commands)
                .startsWith("SET_PRINT_AUTO_BED_LEVELING ENABLE=1", "PRINT_START", "M140 S85")
                .containsOnlyOnce("PRINT_START", "BED_MESH_CALIBRATE ADAPTIVE=0", "G1 X185 E15 F360")
                .containsSubsequence(
                        "G28 X Y",
                        "T0",
                        "M109 T0 S240",
                        "G28 Z I140 J140",
                        "FINELY_CLEAN_NOZZLE_STAGE_2",
                        "M190 S85",
                        "G28 Z",
                        "BED_MESH_CALIBRATE ADAPTIVE=0",
                        "G0 X85 Y1 Z2 F18000",
                        "M109 S240",
                        "M83",
                        "G1 X185 E15 F360",
                        "G1 Z1.5",
                        "G92 E0",
                        "PRINT_END");
        assertThat(gcode).contains("; gcode_flavor = klipper", "; printer_model = Snapmaker U1");
        assertThat(gcode.lines().filter(line -> line.equals("PRINT_END")).count())
                .isEqualTo(1);
        var block = Pattern.compile(
                        "(?m)^; thumbnail begin (\\d+)x(\\d+) (\\d+)\\n((?:; [A-Za-z0-9+/=]+\\n)+); thumbnail end$")
                .matcher(gcode);
        for (int size : new int[] {48, 300}) {
            assertThat(block.find()).as("%sx%s PNG thumbnail", size, size).isTrue();
            assertThat(block.group(1)).isEqualTo(Integer.toString(size));
            assertThat(block.group(2)).isEqualTo(Integer.toString(size));
            String data = block.group(4).replace("; ", "").replace("\n", "");
            assertThat(data).hasSize(Integer.parseInt(block.group(3)));
            var image =
                    ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data)));
            assertThat(image).isNotNull();
            assertThat(image.getWidth()).isEqualTo(size);
            assertThat(image.getHeight()).isEqualTo(size);
            assertThat(image.getRGB(0, 0) >>> 24).isZero();
            assertThat(image.getRGB(size / 2, size / 2) >>> 24).isEqualTo(255);
        }
        assertThat(block.find()).isFalse();
        assertThat(SliceService.inspect(model, "prusa-slicer", result.artifact())
                        .job()
                        .modelLayers())
                .isEqualTo(result.job().modelLayers());
    }

    @Test
    void selectedGenericHardwareControlsRealSlice() throws Exception {
        var catalog = new dev.voxelbrew.printer.DefaultPrinterProfileCatalog(directory).load();
        var session = SlicerAcceptanceTest.cube();
        session.setPrintSetup(session.document()
                .printSetup()
                .withPrinter(ProfileHardware.resolve(catalog.require("generic-marlin-200-0.4"))
                        .rectangular(240, 230, 260)));
        var model = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        assertThat(PrusaConfiguration.settings(model).get("bed_shape"))
                .isEqualTo("0.0x0.0,240.0x0.0,240.0x230.0,0.0x230.0");
        assertThat(PrusaConfiguration.settings(model).get("max_print_height")).isEqualTo("260.0");
        var target = directory.resolve("printer.gcode");
        var result = SlicerTestSupport.slice(
                new dev.voxelbrew.slicer.prusa.PrusaSlicerProvider(),
                model,
                Map.of(),
                target,
                false,
                new Cancellation(),
                ignored -> {});
        assertThat(result.job().modelLayers().isEmpty()).isFalse();
        var clearance = Pattern.compile("^G1 Z(\\d+(?:\\.\\d+)?) F600$");
        var move = result.job().lines().stream()
                .map(clearance::matcher)
                .filter(java.util.regex.Matcher::matches)
                .findFirst()
                .orElseThrow();
        assertThat(Double.parseDouble(move.group(1))).isBetween(29.0, 31.0);
        assertThat(result.job().lines()).containsSubsequence("G90", move.group(), "M104 S0", "M140 S0");
        assertThat(target).content().doesNotContain("; thumbnail begin ");
        session.setPrintSetup(session.document()
                .printSetup()
                .withPrinter(ProfileHardware.resolve(catalog.require("generic-marlin-200-0.4"))
                        .rectangular(10, 10, 5)));
        assertThat(PrintValidation.validate(ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT))
                        .diagnostics()
                        .isEmpty())
                .isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "prusa-i3-3mm,M201 X750",
        "prusa-i3-mk1,M92 E161.3",
        "prusa-mk2,G80",
        "prusa-mk3-5s,G29",
        "snapmaker-original,G1 E20",
        "snapmaker-2-0-a150,G1 E20",
        "prusa-mini,G29",
        "prusa-mini-plus,G29",
        "prusa-mk2s,G80",
        "prusa-mk2-5,G80",
        "prusa-mk2-5s,G80",
        "prusa-mk3,G80",
        "prusa-mk3s,G80",
        "prusa-mk3s-plus,G80",
        "prusa-mk3-5,G29",
        "prusa-mk3-9,G29",
        "prusa-mk4,G29",
        "prusa-xl-1-tool,G29",
        "prusa-xl-2-tool,G29",
        "prusa-xl-5-tool,G29",
        "snapmaker-j1,T0",
        "snapmaker-j1s,T0",
        "snapmaker-2-0-a250t,T0",
        "snapmaker-2-0-a350t,T0",
        "snapmaker-2-0-f250,T0",
        "snapmaker-2-0-f350,T0",
        "snapmaker-2-0-a250,T0",
        "snapmaker-2-0-a350,T0",
        "prusa-mk3-9s,G29",
        "prusa-pro-ht90,_START_PRINT_PRE",
        "prusa-xl-plus-1-tool,G29",
        "prusa-xl-plus-2-tool,G29",
        "prusa-xl-plus-5-tool,G29",
        "prusa-core-one-plus-gen2-indx-4-tool,G29",
        "prusa-core-one-plus-gen2-indx-8-tool,G29",
        "prusa-core-one-l-plus-indx-4-tool,G29",
        "prusa-core-one-l-plus-indx-8-tool,G29"
    })
    void vendorMachineStartupRunsBeforeFirstModelLayer(String id, String expected) throws Exception {
        var catalog = new dev.voxelbrew.printer.DefaultPrinterProfileCatalog(directory).load();
        var session = SlicerAcceptanceTest.cube();
        var target = directory.resolve("vendor.gcode");
        session.setPrintSetup(
                session.document().printSetup().withPrinter(ProfileHardware.resolve(catalog.require(id))));
        var vendorModel = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        var settings = PrusaConfiguration.settings(vendorModel);
        assertThat(settings).containsEntry("binary_gcode", "0");
        var presets = Files.createDirectories(Path.of("build", "printing-artifacts", "presets"));
        Files.writeString(presets.resolve(id + ".ini"), PrusaConfiguration.ini(settings));
        assertThat(settings.get("printer_model")).isNotEqualTo("Generic Marlin");
        assertThat(settings.get("printer_settings_id")).isEqualTo(id);
        assertThat(settings.get("max_print_height"))
                .isEqualTo(Double.toString(catalog.require(id).printer().usableHeight()));
        var sliced = SlicerTestSupport.slice(
                new dev.voxelbrew.slicer.prusa.PrusaSlicerProvider(),
                vendorModel,
                Map.of(),
                target,
                true,
                new Cancellation(),
                ignored -> {});
        assertThat(sliced.job().modelLayers().isEmpty()).isFalse();
        assertThat(sliced.job().lines().stream().takeWhile(line -> !line.startsWith(";LAYER_CHANGE")))
                .as(id)
                .anyMatch(line -> line.startsWith(expected));
    }
}
