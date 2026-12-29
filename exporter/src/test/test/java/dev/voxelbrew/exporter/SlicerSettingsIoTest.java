package dev.voxelbrew.exporter;

import static org.assertj.core.api.Assertions.*;

import com.google.gson.JsonParser;
import dev.voxelbrew.api.exporter.*;
import dev.voxelbrew.api.importer.ServiceLoaderImporterProviderRegistry;
import dev.voxelbrew.api.model.*;
import dev.voxelbrew.api.model.mesh.*;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.model.*;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.exporter.printing.PrusaConfiguration;
import dev.voxelbrew.importer.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SlicerSettingsIoTest {
    @TempDir
    Path directory;

    private static String contents(ZipFile zip, String path) throws Exception {
        try (var input = zip.getInputStream(zip.getEntry(path))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private PrintSetup setup() {
        return PrintSetup.empty()
                .withProfile(
                        "prusa-slicer",
                        "generic-marlin-200-0.4",
                        "PETG",
                        new ProcessSettings(0.25, 4, 35, true, true, 55, 0.3, 4, 6, 2))
                .withInstances(List.of(new BodyInstance("part", "body", Transform.translation(20, 30, 0))))
                .withSupports(List.of(new SupportVolume("block", "part", SupportVolume.Role.BLOCKER, 1, 2, 3, 4, 5, 6)))
                .renamePlate("plate-1", "Main")
                .addPlate("spare")
                .selectPlate("plate-1")
                .withWorkspaceSettings(Map.of(
                        "print-output",
                        "custom.gcode",
                        "print-overwrite",
                        "true",
                        "print-walls",
                        "5",
                        "print-support-width",
                        "2 + 3",
                        "print-rotation-space",
                        "LOCAL"));
    }

    @Test
    void bothDocumentProviderPairsPreserveAllAppliedSettingsAndDraftsWithoutModifyingInput() throws Exception {
        var defaults = setup();
        var options = new SliceProcessOptions(SliceProcessOptions.InfillPattern.GYROID, 6, 0);
        var bed = new BedSettings(BedSettings.Surface.TEXTURED_PEI, 72);
        var expected = new NozzleTemperature(230)
                .apply(bed.apply(defaults.withWorkspaceSettings(options.applyTo(defaults.workspaceSettings()))));
        var document = new CadDocument("settings", List.of(), 0, expected);
        assertThat(DocumentCodec.fingerprint(document))
                .isNotEqualTo(DocumentCodec.fingerprint(new CadDocument("settings", List.of(), 0, defaults)));
        try (var exporters = new dev.voxelbrew.api.exporter.ServiceLoaderExporterProviderRegistry(directory);
                var importers = new ServiceLoaderImporterProviderRegistry(directory)) {
            for (String format : List.of("vxb", "json")) {
                Path file = directory.resolve("settings." + format);
                exporters
                        .require(format)
                        .create()
                        .export(document, dev.voxelbrew.util.testing.FileExportWindows.destination(file, false));
                byte[] before = Files.readAllBytes(file);
                var imported = importers
                        .require(format)
                        .create()
                        .importFrom(dev.voxelbrew.util.testing.FileImportWindows.source(file))
                        .orElseThrow();
                assertThat(imported.printSetup()).isEqualTo(expected);
                assertThat(Files.readAllBytes(file)).containsExactly(before);
                Path copy = directory.resolve("copy-" + format + ".vxb");
                exporters
                        .require("vxb")
                        .create()
                        .export(imported, dev.voxelbrew.util.testing.FileExportWindows.destination(copy, false));
                assertThat(DocumentReader.load(copy).printSetup()).isEqualTo(expected);
            }
        }
    }

    @Test
    void prusaUsesTheOverrideForAllFilamentsAndLayers() throws Exception {
        var palette = new PlateFilaments(
                List.of(new BodyStyle("PLA", "#FF0000"), new BodyStyle("PETG", "#00FF00")), Map.of());
        var setup = PrintSetup.empty();
        setup = new BedSettings(BedSettings.Surface.TEXTURED_PEI, 60)
                .apply(setup.withWorkspaceSettings(palette.metadata()));
        var profile = PrintProfile.resolve(setup);
        var preset = new ManufacturingModel("settings", "revision", setup, profile, Map.of());
        assertThat(PrusaConfiguration.settings(preset))
                .containsEntry("temperature", "210,240")
                .containsEntry("first_layer_temperature", "210,240");
        var manual = new ManufacturingModel(
                "settings", "revision", new NozzleTemperature(230).apply(setup), profile, Map.of());
        assertThat(PrusaConfiguration.settings(manual))
                .containsEntry("temperature", "230,230")
                .containsEntry("first_layer_temperature", "230,230");
    }

    @Test
    void prusaUsesDocumentOverridesAndKeepsPinnedDefaultsForOlderDocuments() throws Exception {
        var defaults = PrintSetup.empty();
        var baseline =
                new ManufacturingModel("settings", "revision", defaults, PrintProfile.resolve(defaults), Map.of());
        assertThat(PrusaConfiguration.settings(baseline))
                .containsEntry("fill_pattern", "rectilinear")
                .containsEntry("top_solid_layers", "4")
                .containsEntry("bottom_solid_layers", "4");

        var options = new SliceProcessOptions(SliceProcessOptions.InfillPattern.GYROID, 6, 0);
        var setup = defaults.withWorkspaceSettings(options.applyTo(defaults.workspaceSettings()));
        var model = new ManufacturingModel("settings", "revision", setup, PrintProfile.resolve(setup), Map.of());
        assertThat(PrusaConfiguration.settings(model))
                .containsEntry("fill_pattern", "gyroid")
                .containsEntry("top_solid_layers", "6")
                .containsEntry("bottom_solid_layers", "0");
    }

    @Test
    void prusaUsesAllItsSparseInfillIdsAndResolvesFullDensityPatterns() throws Exception {
        var defaults = PrintSetup.empty();
        var profile = PrintProfile.resolve(defaults);
        var patterns = SliceProcessOptions.InfillPattern.availableFor(defaults.backendId());
        assertThat(patterns.stream().map(SliceProcessOptions.InfillPattern::prusaId))
                .containsExactly(
                        "",
                        "rectilinear",
                        "alignedrectilinear",
                        "grid",
                        "triangles",
                        "stars",
                        "cubic",
                        "line",
                        "concentric",
                        "honeycomb",
                        "3dhoneycomb",
                        "gyroid",
                        "hilbertcurve",
                        "archimedeanchords",
                        "octagramspiral",
                        "adaptivecubic",
                        "supportcubic",
                        "lightning");
        for (var pattern : patterns) {
            if (pattern == SliceProcessOptions.InfillPattern.DEFAULT) continue;
            var options = new SliceProcessOptions(pattern, null, null);
            var setup = defaults.withWorkspaceSettings(options.applyTo(defaults.workspaceSettings()));
            var model = new ManufacturingModel("settings", "revision", setup, profile, Map.of());
            assertThat(PrusaConfiguration.settings(model)).containsEntry("fill_pattern", pattern.prusaId());
        }
        assertThat(new SliceProcessOptions(SliceProcessOptions.InfillPattern.HONEYCOMB, 6, 0).patternAtDensity(100))
                .isEqualTo(SliceProcessOptions.InfillPattern.LINES);
        assertThat(new SliceProcessOptions(SliceProcessOptions.InfillPattern.HILBERT_CURVE, 6, 0).patternAtDensity(100))
                .isEqualTo(SliceProcessOptions.InfillPattern.HILBERT_CURVE);
        assertThat(SliceProcessOptions.InfillPattern.availableFor("cura"))
                .doesNotContain(SliceProcessOptions.InfillPattern.HONEYCOMB);
    }

    @Test
    void slicerProjectKeepsEmptyPlatesPlacementAndSettingsRegardlessOfSelection() throws Exception {
        var defaults = setup().selectPlate("spare")
                .renamePlate("spare", "Second & final")
                .withInstances(List.of(new BodyInstance("second", "other", Transform.translation(35, 40, 2))))
                .addPlate("empty");
        var options = new SliceProcessOptions(SliceProcessOptions.InfillPattern.GYROID, 6, 0);
        var setup = new NozzleTemperature(230)
                .apply(new BedSettings(BedSettings.Surface.TEXTURED_PEI, 72)
                        .apply(defaults.withWorkspaceSettings(options.applyTo(defaults.workspaceSettings()))));
        var mesh = MeshGeometry.box(
                new SupportVolume("box", "part", SupportVolume.Role.SOLID_SUPPORT, 0, 0, 0, 10, 10, 10));
        var entries = List.of("3D/3dmodel.model", "Metadata/model_settings.config", "Metadata/project_settings.config");
        var expected = new ArrayList<String>();
        for (String active : List.of("plate-1", "spare", "empty")) {
            var file = directory.resolve(active + ".3mf");
            try (var output = Files.newOutputStream(file)) {
                SlicerProjectExporter.write(
                        new CadDocument("settings", List.of(), 0, setup.selectPlate(active)),
                        Map.of("body", mesh, "other", mesh),
                        output);
            }
            try (var zip = new ZipFile(file.toFile())) {
                var actual = new ArrayList<String>();
                for (String entry : entries) actual.add(contents(zip, entry));
                if (expected.isEmpty()) expected.addAll(actual);
                else assertThat(actual).containsExactlyElementsOf(expected);
            }
        }
        assertThat(expected.get(0)).contains("20.0 30.0 0.0", "275.0 40.0 2.0");
        assertThat(expected.get(1))
                .contains(
                        "Second &amp; final",
                        "subtype=\"support_blocker\"",
                        "key=\"plater_id\" value=\"3\"",
                        "key=\"locked\" value=\"false\"/></plate>");
        var settings = JsonParser.parseString(expected.get(2)).getAsJsonObject();
        assertThat(settings.get("wall_loops").getAsInt()).isEqualTo(4);
        assertThat(settings.get("sparse_infill_density").getAsString()).isEqualTo("35.0%");
        assertThat(settings.get("sparse_infill_pattern").getAsString()).isEqualTo("gyroid");
        assertThat(settings.get("layer_height").getAsDouble()).isEqualTo(0.25);
        assertThat(settings.get("bottom_shell_layers").getAsInt()).isZero();
        assertThat(settings.getAsJsonArray("bed_exclude_area").get(0).getAsString())
                .isEqualTo("0x0");
        assertThat(settings.getAsJsonArray("nozzle_temperature").get(0).getAsInt())
                .isEqualTo(230);
        assertThat(settings.getAsJsonArray("textured_plate_temp").get(0).getAsInt())
                .isEqualTo(72);
    }

    @Test
    void directThreeMfFileWriterKeepsManufacturingMetadata() throws Exception {
        var setup = setup();
        var mesh = MeshGeometry.box(
                new SupportVolume("box", "part", SupportVolume.Role.SOLID_SUPPORT, 0, 0, 0, 10, 10, 10));
        var model = new ManufacturingModel(
                "settings", "revision", setup, PrintProfile.resolve(setup), Map.of("body", mesh));
        Path file = directory.resolve("direct.3mf");
        new ThreeMfExporter()
                .writeFile(
                        ModelViews.from(model),
                        new MeshExportDialog.Settings(
                                new ExportSelection(
                                        ExportSelection.Space.BUILD_PLATE, ExportSelection.Contents.MODEL, null, null),
                                MeshOptions.DEFAULT,
                                Map.of(),
                                new FileExportDialog.Destination(file, false)));
        try (var zip = new ZipFile(file.toFile());
                var input = zip.getInputStream(zip.getEntry("3D/3dmodel.model"))) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            var xml = factory.newDocumentBuilder().parse(input);
            var metadata = xml.getElementsByTagNameNS("*", "metadata");
            assertThat(metadata.getLength()).isEqualTo(1);
            var saved = DocumentProto.PrintSetup.newBuilder();
            com.google.protobuf.util.JsonFormat.parser().merge(metadata.item(0).getTextContent(), saved);
            assertThat(saved.getWorkspaceSettingsMap()).isEqualTo(setup.workspaceSettings());
            assertThat(saved.getProcess().getWalls()).isEqualTo(4);
            assertThat(saved.getPlatesCount()).isEqualTo(2);
            assertThat(saved.getActivePlateId()).isEqualTo("plate-1");
        }
    }
}
