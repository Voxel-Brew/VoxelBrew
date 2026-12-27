package dev.voxelbrew.cli;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.BodyInstance;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.util.di.ApplicationModule;
import dev.voxelbrew.util.i18n.TranslationCatalogs;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class WorkspaceCommandsTest {
    @TempDir
    Path directory;

    @Test
    void bedTemperatureReportsOverrideAndResetsToTheSurfacePreset() {
        var document = new AtomicReference<>(CadDocument.empty());
        var saves = new ArrayList<CadDocument>();
        assertThat(parser(document, saves)
                        .execute(
                                "--document",
                                "virtual.vxb",
                                "slicer",
                                "process",
                                "set",
                                "--build-surface",
                                "textured-pei",
                                "--bed-temperature",
                                "52"))
                .isZero();
        document.set(saves.getLast());
        var output = new StringWriter();
        assertThat(parser(document, saves)
                        .setOut(new PrintWriter(output))
                        .execute("--document", "virtual.vxb", "slicer", "process", "set", "--show-bed-temperature"))
                .isZero();
        assertThat(output.toString()).contains("surface=textured-pei bed_temperature=52 source=manual");
        assertThat(saves).hasSize(1);
        assertThat(parser(document, saves)
                        .execute(
                                "--document", "virtual.vxb", "slicer", "process", "set", "--bed-temperature", "preset"))
                .isZero();
        var reset = saves.getLast();
        var bed = BedSettings.read(reset.printSetup());
        assertThat(bed.overrideCelsius()).isNull();
        assertThat(bed.target(reset).requireCelsius()).isEqualTo(60);
    }

    @Test
    void customBedTemperatureCannotBypassTheInstalledSurfaceLimit() {
        var defaults = CadDocument.empty();
        var surface = BedSettings.Surface.GRAPHIC_EFFECT;
        var printed =
                new CadDocument(defaults.id(), List.of(), 0, new BedSettings(surface, 60).apply(defaults.printSetup()));
        var document = new AtomicReference<>(printed);
        var saves = new ArrayList<CadDocument>();
        var errors = new StringWriter();
        assertThat(parser(document, saves)
                        .setErr(new PrintWriter(errors))
                        .execute(
                                "--document",
                                "virtual.vxb",
                                "slicer",
                                "process",
                                "set",
                                "--build-surface",
                                "custom",
                                "--bed-temperature",
                                "80"))
                .isNotZero();
        assertThat(errors.toString()).contains("79");
        assertThat(saves).isEmpty();
        assertThat(parser(document, saves)
                        .execute(
                                "--document",
                                "virtual.vxb",
                                "slicer",
                                "process",
                                "set",
                                "--build-surface",
                                "custom",
                                "--bed-temperature",
                                "79"))
                .isZero();
        assertThat(BedSettings.read(saves.getLast().printSetup())).isEqualTo(new BedSettings(surface, 79));
    }

    @Test
    void ribRequiresAnEntitySelectionWhenASketchHasMultipleOpenChains() {
        var first = SketchGeometry.entity("first", SketchGeometry.Kind.LINE, false, 0, 0, 0, 2);
        var second = SketchGeometry.entity("second", SketchGeometry.Kind.LINE, false, 2, 0, 2, 2);
        var geometry = new SketchGeometry(List.of(first, second), List.of(), List.of());
        var sketch =
                new Feature.Sketch("section", "profile", Feature.Plane.origin("XY"), new Feature.Constrained(geometry));
        var initial = new CadDocument("rib-doc", List.of(sketch), 1);
        var document = new AtomicReference<>(initial);
        var saves = new ArrayList<CadDocument>();
        var errors = new StringWriter();
        int exitCode = parser(document, saves)
                .setErr(new PrintWriter(errors))
                .execute(
                        "designer",
                        "solid",
                        "rib",
                        "virtual.vxb",
                        "--id",
                        "rib",
                        "--sketch",
                        "section",
                        "--body-feature",
                        "target",
                        "--thickness",
                        "2");
        assertThat(exitCode).isNotZero();
        assertThat(errors.toString()).contains("Select an open chain with --profile-entity");
        assertThat(saves).isEmpty();
    }

    @Test
    void embossRejectsUnversionedFaceSelectionsWithoutSaving() {
        var initial = CadDocument.empty();
        var document = new AtomicReference<>(initial);
        var saves = new ArrayList<CadDocument>();
        var errors = new StringWriter();
        var cli = parser(document, saves);
        cli.setErr(new PrintWriter(errors));
        assertThat(cli.execute(
                        "--document",
                        "virtual.vxb",
                        "designer",
                        "solid",
                        "emboss",
                        "--sketch",
                        "relief",
                        "--body-feature",
                        "base",
                        "--face",
                        "0",
                        "--depth",
                        "1"))
                .isNotZero();
        assertThat(errors.toString()).contains("--revision");
        assertThat(saves).isEmpty();
        assertThat(document.get()).isEqualTo(initial);
    }

    @Test
    void disablingSupportsRetainsDefinitionsAndMovingAnInstanceMovesItsAttachments() {
        var owner =
                new dev.voxelbrew.api.model.BodyInstance("first", "body", dev.voxelbrew.api.model.Transform.IDENTITY);
        var support = new dev.voxelbrew.api.model.printing.SupportVolume(
                "support",
                "first",
                dev.voxelbrew.api.model.printing.SupportVolume.Role.SOLID_SUPPORT,
                0,
                0,
                0,
                5,
                5,
                5);
        var setup = dev.voxelbrew.api.model.printing.PrintSetup.empty()
                .withInstances(List.of(owner))
                .withSupports(List.of(support));
        var document = new AtomicReference<>(
                new CadDocument("doc", List.of(), 0, setup).withGcode(Map.of("plate-1", List.of("G1 X1"))));
        var saves = new ArrayList<CadDocument>();
        assertThat(parser(document, saves).execute("--document", "virtual.vxb", "slicer", "supports", "disable"))
                .isEqualTo(0);
        assertThat(document.get().printSetup().supportsDisabled()).isTrue();
        assertThat(document.get().printSetup().supports()).isEqualTo(List.of(support));
        assertThat(document.get().gcode().isEmpty()).isTrue();
        assertThat(parser(document, saves)
                        .execute("--document", "virtual.vxb", "slicer", "plate", "add", "--plate", "second"))
                .isEqualTo(0);
        assertThat(parser(document, saves)
                        .execute("--document", "virtual.vxb", "slicer", "plate", "select", "--plate", "plate-1"))
                .isEqualTo(0);
        assertThat(parser(document, saves)
                        .execute(
                                "--document",
                                "virtual.vxb",
                                "slicer",
                                "placement",
                                "move-to-plate",
                                "--instance",
                                "first",
                                "--plate",
                                "second"))
                .isEqualTo(0);
        assertThat(document.get().printSetup().instances().isEmpty()).isTrue();
        assertThat(document.get().printSetup().supports().isEmpty()).isTrue();
        var destination = document.get().printSetup().selectPlate("second");
        assertThat(destination.instances()).isEqualTo(List.of(owner));
        assertThat(destination.supports()).isEqualTo(List.of(support));
    }

    @Test
    void sessionMovesPlacementFromAnotherPlateToTheActivePlate() throws Exception {
        var instance = new BodyInstance("block-1", "block.body", Transform.translation(35, 35, 0));
        var setup = PrintSetup.empty().addPlate("second").withInstances(List.of(instance));
        var document = new AtomicReference<>(new CadDocument("doc", List.of(), 0, setup));
        var saves = new ArrayList<CadDocument>();

        assertThat(script(document, saves, """
                [["slicer","plate","select","--plate=plate-1"],
                 ["slicer","placement","move-to-plate","--instance=block-1","--plate=plate-1"],
                 ["document","save"]]
                """)).isZero();

        var updated = document.get().printSetup();
        assertThat(updated.activePlateId()).isEqualTo("plate-1");
        assertThat(updated.instances()).containsExactly(instance);
        assertThat(updated.selectPlate("second").instances()).isEmpty();
    }

    @Test
    void movingAnUnknownPlacementToTheActivePlateFailsWithoutSaving() {
        var initial = CadDocument.empty();
        var document = new AtomicReference<>(initial);
        var saves = new ArrayList<CadDocument>();
        var errors = new StringWriter();

        assertThat(parser(document, saves)
                        .setErr(new PrintWriter(errors))
                        .execute(
                                "--document",
                                "virtual.vxb",
                                "slicer",
                                "placement",
                                "move-to-plate",
                                "--instance=missing",
                                "--plate=plate-1"))
                .isNotZero();

        assertThat(errors.toString()).contains("Unknown instance missing");
        assertThat(saves).isEmpty();
        assertThat(document.get()).isEqualTo(initial);
    }

    private int script(AtomicReference<CadDocument> document, List<CadDocument> saves, String json) throws Exception {
        Path script = directory.resolve("script.json");
        Files.writeString(script, json);
        return parser(document, saves).execute("--document", "session.vxb", "session", "--script", script.toString());
    }

    @Test
    void sketchFinishCreatesOneDocumentUndoStepAndCancelDiscardsLocalUndoRedo() throws Exception {
        var document = new AtomicReference<>(CadDocument.empty());
        var saves = new ArrayList<CadDocument>();
        assertThat(script(document, saves, """
                [["designer","sketch","begin"],
                 ["designer","sketch","new","--id","a"],
                 ["designer","sketch","new","--id","b"],
                 ["designer","sketch","finish"],["undo"],["document","save"]]
                """)).isEqualTo(0);
        assertThat(document.get().features().isEmpty()).isTrue();
        assertThat(saves.size()).isEqualTo(1);
        saves.clear();
        assertThat(script(document, saves, """
                [["designer","sketch","begin"],["designer","sketch","new","--id","a"],
                 ["undo"],["redo"],["designer","sketch","cancel"],["document","save"]]
                """)).isEqualTo(0);
        assertThat(document.get().features().isEmpty()).isTrue();
        assertThat(saves.size()).isEqualTo(1);
    }

    @Test
    void openDraftRejectsDocumentAndSolidOperationsWithoutPublishing() throws Exception {
        for (String command : List.of("[\"document\",\"save\"]", "[\"slicer\",\"supports\",\"disable\"]")) {
            var initial = CadDocument.empty();
            var document = new AtomicReference<>(initial);
            var saves = new ArrayList<CadDocument>();
            assertThat(script(document, saves, "[[\"designer\",\"sketch\",\"begin\"]," + command + "]"))
                    .isEqualTo(1);
            assertThat(saves.isEmpty()).isTrue();
            assertThat(document.get()).isEqualTo(initial);
        }
    }

    @Test
    void cursorChangesAreNotUndoEntriesAndUndoNeverRewindsIdsOrRestoresStaleJobs() throws Exception {
        var model = new dev.voxelbrew.engine.model.ModelSession(CadDocument.empty());
        model.add(new dev.voxelbrew.api.model.Feature.Sketch(
                "outline",
                "profile",
                dev.voxelbrew.api.model.Feature.Plane.origin("XY"),
                new dev.voxelbrew.api.model.Feature.Rectangle(0, 0, 10, 10)));
        var initial = model.document().withGcode(Map.of("plate-1", List.of("G1 X1")));
        long ids = initial.uuidGenerator().nextValue();
        var document = new AtomicReference<>(initial);
        var saves = new ArrayList<CadDocument>();
        assertThat(script(document, saves, """
                [["designer","parameter","set","--name","width","--unit","mm","--expression","10"],
                 ["designer","history","cursor","--position","0"],["undo"],["document","save"]]
                """)).isEqualTo(0);
        assertThat(document.get().cursor()).isEqualTo(0);
        assertThat(document.get().parameters().parameters().isEmpty()).isTrue();
        assertThat(document.get().gcode().isEmpty()).isTrue();
        assertThat(document.get().uuidGenerator().nextValue() > ids).isTrue();
    }

    @Test
    void redoIsDiscardedByANewEditAndFailedBatchDoesNotSave() throws Exception {
        var initial = CadDocument.empty();
        var document = new AtomicReference<>(initial);
        var saves = new ArrayList<CadDocument>();
        assertThat(script(document, saves, """
                [["slicer","plate","add","--plate","a"],["undo"],
                 ["slicer","plate","add","--plate","b"],["redo"],["document","save"]]
                """)).isEqualTo(1);
        assertThat(saves.isEmpty()).isTrue();
        assertThat(document.get()).isEqualTo(initial);
    }

    @Test
    void jsonOutputHasAStableEnvelopeAndFlatCommandsStayUnavailable() {
        var cli = parser(new AtomicReference<>(CadDocument.empty()), new ArrayList<>());
        var output = new StringWriter();
        cli.setOut(new PrintWriter(output));
        assertThat(cli.execute("--output-format", "json", "--document", "virtual.vxb", "slicer", "plate", "list"))
                .isEqualTo(0);
        var result = com.google.gson.JsonParser.parseString(output.toString()).getAsJsonObject();
        assertThat(result.get("exitCode").getAsInt()).isEqualTo(0);
        assertThat(result.getAsJsonArray("output").get(0).getAsString().contains("plate-1"))
                .isTrue();
    }

    private CommandLine parser(AtomicReference<CadDocument> document, List<CadDocument> saves) {
        var files = new FileIoModule(
                path -> document.get(),
                (next, path, overwrite) -> {
                    document.set(next);
                    saves.add(next);
                },
                path -> {
                    throw new IOException("No job");
                });
        var configuration = new dev.voxelbrew.util.preferences.UserConfigServiceImpl(directory, "config.properties");
        return CliComponent.factory()
                .create(
                        new ApplicationModule(
                                configuration,
                                () -> {
                                    throw new AssertionError("No update lookup");
                                },
                                TranslationCatalogs.forLocale(Locale.ENGLISH, directory)),
                        files)
                .commandLine()
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(new StringWriter()));
    }

    @Test
    void workspaceTreeRejectsFlatCommandsAndEveryLeafHasUsableHelp() {
        var cli = parser(new AtomicReference<>(CadDocument.empty()), new ArrayList<>());
        assertThat(cli.getSubcommands().keySet())
                .isEqualTo(Set.of("document", "designer", "slicer", "printer", "settings", "session"));
        assertThat(cli.execute("new", "obsolete.vxb")).isEqualTo(2);
        assertThat(cli.execute("designer", "inspect")).isEqualTo(2);
        verifyHelp(cli, new ArrayList<>());
    }

    private void verifyHelp(CommandLine command, List<String> path) {
        if (command.getSubcommands().isEmpty()) {
            var args = new ArrayList<>(path);
            args.add("--help");
            assertThat(parser(new AtomicReference<>(CadDocument.empty()), new ArrayList<>())
                            .execute(args.toArray(String[]::new)))
                    .as(path.toString())
                    .isEqualTo(0);
        } else {
            command.getSubcommands().forEach((name, child) -> {
                var next = new ArrayList<>(path);
                next.add(name);
                verifyHelp(child, next);
            });
        }
    }

    @Test
    void documentOptionAndPlateMutationsPreserveUnrelatedSetupAndProtectLastPlate() {
        var document = new AtomicReference<>(CadDocument.empty());
        var saves = new ArrayList<CadDocument>();
        assertThat(parser(document, saves)
                        .execute("--document", "part with spaces.vxb", "slicer", "plate", "add", "--plate", "second"))
                .isEqualTo(0);
        assertThat(document.get().printSetup().plates().size()).isEqualTo(2);
        assertThat(parser(document, saves)
                        .execute(
                                "--document",
                                "part with spaces.vxb",
                                "slicer",
                                "plate",
                                "rename",
                                "--plate",
                                "second",
                                "--name",
                                "Second plate"))
                .isEqualTo(0);
        assertThat(document.get().printSetup().activePlate().name()).isEqualTo("Second plate");
        assertThat(parser(document, saves)
                        .execute("slicer", "plate", "remove", "part with spaces.vxb", "--plate", "second"))
                .isEqualTo(0);
        var before = document.get();
        assertThat(parser(document, saves)
                        .execute(
                                "--document",
                                "part with spaces.vxb",
                                "slicer",
                                "plate",
                                "remove",
                                "--plate",
                                "plate-1"))
                .isEqualTo(1);
        assertThat(document.get()).isEqualTo(before);
        assertThat(parser(document, saves).execute("--document", "a.vxb", "document", "new", "b.vxb"))
                .isEqualTo(2);
    }

    @Test
    void batchSessionOnlyPublishesOnSaveAndUndoRestoresThePreviousDocument() throws Exception {
        var initial = CadDocument.empty();
        var document = new AtomicReference<>(initial);
        var saves = new ArrayList<CadDocument>();
        Path script = directory.resolve("session.json");
        Files.writeString(
                script, "[[\"slicer\",\"plate\",\"add\",\"--plate\",\"second\"],[\"undo\"],[\"document\",\"save\"]]");
        assertThat(parser(document, saves)
                        .execute("--document", "session.vxb", "session", "--script", script.toString()))
                .isEqualTo(0);
        assertThat(saves).isEqualTo(List.of(initial));
        saves.clear();
        Files.writeString(script, "[[\"document\",\"new\"],[\"unknown\"],[\"document\",\"save\"]]");
        assertThat(parser(document, saves)
                        .execute("--document", "session.vxb", "session", "--script", script.toString()))
                .isEqualTo(2);
        assertThat(saves.isEmpty()).isTrue();
    }
}
