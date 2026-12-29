package dev.voxelbrew.slicer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.Cancellation;
import dev.voxelbrew.engine.printing.ManufacturingModels;
import dev.voxelbrew.printer.DefaultPrinterProfileCatalog;
import dev.voxelbrew.printer.ProfileHardware;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BundledSlicerIntegrationTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({"prusa-slicer, gcode", "orca, gcode.3mf"})
    void slicesUsingTheReadOnlyInstallationWithoutAnExecutableSetting(String providerId, String format)
            throws Exception {
        var store = new SlicerInstallationStore(
                new dev.voxelbrew.util.preferences.UserConfigServiceImpl(directory, "config.properties"));
        var download = dev.voxelbrew.slicer.internal.SlicerDownload.find(providerId);
        if (download.isPresent() && store.load().isEmpty()) {
            var asset = download.get();
            var cached = Path.of(System.getProperty("voxelbrew.test.slicerCache"))
                    .resolve(Path.of(asset.url().getPath()).getFileName());
            assumeTrue(java.nio.file.Files.isRegularFile(cached), "Pinned vendor fixture unavailable");
            var local = new dev.voxelbrew.slicer.internal.SlicerDownload(
                    providerId, cached.toUri(), asset.sha256(), asset.size(), asset.executable());
            var home = new dev.voxelbrew.util.preferences.UserConfigServiceImpl(directory, "config.properties");
            local.install(home.slicersFolder(), new Cancellation(), ignored -> {});
            assertThat(store.load()).extracting(SlicerInstallation::providerId).containsExactly(providerId);
            // Reopening and slicing must work without contacting the download source.
        }
        var installed = store.load();
        assumeTrue(!installed.isEmpty(), "This is a thin build");
        assertThat(installed).isNotEmpty().allMatch(SlicerInstallation::bundled);
        var installation = installed.stream()
                .filter(entry -> entry.providerId().equals(providerId))
                .findFirst()
                .orElseThrow();
        assertThat(store.require(installation.id().toString())).isEqualTo(installation);
        if (providerId.equals("prusa-slicer")) {
            assertThat(installation.version()).isEqualTo("2.9.8");
        }
        var session = PrintingTest.reference();
        var setup = session.document().printSetup();
        var catalog = new DefaultPrinterProfileCatalog(directory.resolve("profiles")).load();
        setup = setup.withPrinter(
                ProfileHardware.resolve(catalog.require(providerId.equals("orca") ? "bambu-lab-a1" : "prusa-mk3-5s")));
        var surface = providerId.equals("orca") ? BedSettings.Surface.SUPERTACK : BedSettings.Surface.TEXTURED_PEI;
        var bed = new BedSettings(surface, 48);
        session.setPrintSetup(
                bed.apply(setup.withProfile(providerId, setup.printerId(), setup.materialId(), setup.process())));
        var model = ManufacturingModels.evaluate(session.document(), MeshOptions.DEFAULT);
        try (var registry = new SlicerRegistry().withDirectory(directory.resolve("plugins"))) {
            var result = SliceService.slice(
                            registry.require(providerId),
                            model,
                            installation.executionWindow(Map.of()),
                            new Cancellation(),
                            System.out::println)
                    .orElseThrow();
            assertThat(result.artifact().format()).isEqualTo(format);
            assertThat(result.artifact().metadata().get("backend_version")).contains(installation.version());
            assertThat(result.job().modelLayers()).isNotEmpty();
            PrintingTest.assertBedTarget(result.job().lines(), 48);
        }
    }
}
