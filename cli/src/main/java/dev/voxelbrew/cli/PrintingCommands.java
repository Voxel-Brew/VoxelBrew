package dev.voxelbrew.cli;

import dev.voxelbrew.api.model.*;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.api.printer.PrinterProfileCatalog;
import dev.voxelbrew.api.slicer.SlicerProviderRegistry;
import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.engine.model.*;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.importer.DocumentSource;
import dev.voxelbrew.printer.ProfileHardware;
import dev.voxelbrew.slicer.SliceService;
import dev.voxelbrew.slicer.SlicerInstallation;
import dev.voxelbrew.slicer.SlicerInstallationStore;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import picocli.CommandLine;
import picocli.CommandLine.*;

final class PrintingCommands {
    @Command(
            name = "split",
            mixinStandardHelpOptions = true,
            description = "Split an earlier body with a plane; outputs are negative and positive.")
    static final class Split extends VoxelBrew.AddFeature {

        @Option(names = "--body-feature", required = true)
        String body;

        @Option(names = "--body-output", defaultValue = "body")
        String output;

        @Option(names = "--axis", defaultValue = "X", description = "Plane normal: X, Y or Z")
        Axis axis;

        @Option(names = "--offset", required = true, description = "Plane offset in design-space mm")
        double offset;

        enum Axis {
            X,
            Y,
            Z
        }

        Split(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            session.add(new Feature.SplitBody(
                    id,
                    new Feature.BodyRef(body, output),
                    new Feature.SplitPlane(
                            axis == Axis.X ? 1 : 0, axis == Axis.Y ? 1 : 0, axis == Axis.Z ? 1 : 0, offset)));
            return save(session);
        }
    }

    @Command(
            name = "place",
            mixinStandardHelpOptions = true,
            description =
                    "Add or replace a build instance; rigid placement is separate from design coordinates. Units: mm/degrees.")
    static final class Place extends VoxelBrew.FileCommand {

        @Option(names = "--instance", required = true)
        String id;

        @Option(names = "--body", required = true)
        String body;

        @Option(names = "--x", defaultValue = "0")
        double x;

        @Option(names = "--y", defaultValue = "0")
        double y;

        @Option(names = "--z", defaultValue = "0")
        double z;

        @Option(names = "--rotate-x", defaultValue = "0")
        double rx;

        @Option(names = "--rotate-y", defaultValue = "0")
        double ry;

        @Option(names = "--rotate-z", defaultValue = "0")
        double rz;

        Place(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            var instances = new ArrayList<>(setup.instances());
            instances.removeIf(i -> i.id().equals(id));
            instances.add(
                    new BodyInstance(id, body, Transform.translation(x, y, z).compose(Transform.rotation(rx, ry, rz))));
            session.setPrintSetup(setup.withInstances(instances));
            return save(session);
        }
    }

    @Command(
            name = "duplicate",
            mixinStandardHelpOptions = true,
            description = "Duplicate a build instance and its attached support instructions.")
    static final class Duplicate extends VoxelBrew.FileCommand {

        @Option(names = "--instance", required = true)
        String source;

        @Option(names = "--id", required = true)
        String id;

        @Option(names = "--offset-x", defaultValue = "70", description = "Translation relative to source (mm)")
        double x;

        @Option(names = "--offset-y", defaultValue = "0")
        double y;

        @Option(names = "--offset-z", defaultValue = "0")
        double z;

        Duplicate(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            var original = instance(setup, source);
            var instances = new ArrayList<>(setup.instances());
            instances.add(new BodyInstance(
                    id, original.bodyId(), Transform.translation(x, y, z).compose(original.transform())));
            var supports = new ArrayList<>(setup.supports());
            for (var s : setup.supports()) {
                if (s.instanceId().equals(source)) {
                    supports.add(new SupportVolume(
                            "support-" + session.document().uuidGenerator().next(),
                            id,
                            s.role(),
                            s.x(),
                            s.y(),
                            s.z(),
                            s.width(),
                            s.depth(),
                            s.height()));
                }
            }
            session.setPrintSetup(setup.withInstances(instances).withSupports(supports));
            return save(session);
        }
    }

    @Command(
            name = "lay-on-face",
            mixinStandardHelpOptions = true,
            description = "Lay an evaluated planar face on bed Z=0. Face IDs belong only to the current revision.")
    static final class LayOnFace extends VoxelBrew.FileCommand {

        @Option(names = "--instance", required = true)
        String id;

        @Option(names = "--face", required = true)
        int face;

        LayOnFace(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            var selected = instance(setup, id);
            var model = dev.voxelbrew.engine.printing.ManufacturingModels.evaluate(
                    session.document(), MeshOptions.DEFAULT, pluginDirectory);
            var transform = MeshGeometry.layOnFace(model.mesh(selected.bodyId()), face, selected.transform());
            session.setPrintSetup(setup.withInstances(setup.instances().stream()
                    .map(i -> i.id().equals(id) ? new BodyInstance(i.id(), i.bodyId(), transform) : i)
                    .toList()));
            return save(session);
        }
    }

    @Command(
            name = "print-settings",
            mixinStandardHelpOptions = true,
            description = "Edit the persisted printer, material and process. Unspecified values are retained.")
    static final class Settings extends VoxelBrew.FileCommand {

        private final PrinterProfileCatalog printers;

        @Option(names = "--backend")
        String backend;

        @Option(names = "--printer-profile")
        String printer;

        @Option(names = "--material", description = "Filament preset ID, such as PLA, PETG, ABS, ASA or TPU")
        String material;

        @Option(
                names = "--build-surface",
                description =
                        "textured-pei (default), smooth-pei, supertack, high-temp, bambu-3d-effect, graphic-effect or custom")
        String buildSurface;

        @Option(names = "--bed-temperature", description = "Whole degrees Celsius, or preset to reset")
        String bedTemperature;

        @Option(
                names = "--show-bed-temperature",
                description = "Show the resolved build surface and bed target without saving")
        boolean showBedTemperature;

        @Option(names = "--layer-height", description = "First and subsequent layer height (mm)")
        Double height;

        @Option(names = "--walls")
        Integer walls;

        @Option(names = "--infill", description = "Infill percent")
        Double infill;

        @Option(
                names = "--infill-pattern",
                description = "default or a backend pattern such as gyroid or adaptive-cubic")
        String infillPattern;

        @Option(names = "--top-layers", description = "Top solid layers (whole number or default)")
        String topLayers;

        @Option(names = "--bottom-layers", description = "Bottom solid layers (whole number or default)")
        String bottomLayers;

        @Option(names = "--supports", negatable = true)
        Boolean supports;

        @Option(names = "--bed-only", negatable = true)
        Boolean bedOnly;

        @Option(names = "--support-threshold", description = "Overhang threshold in degrees from horizontal")
        Double threshold;

        @Option(names = "--contact-gap", description = "Support contact gap (mm)")
        Double gap;

        @Option(names = "--interface-layers")
        Integer interfaces;

        @Option(names = "--brim", description = "Brim width (mm)")
        Double brim;

        @Option(names = "--raft-layers")
        Integer raft;

        Settings(DocumentSource documents, DocumentSave documentWriter, PrinterProfileCatalog printers) {
            super(documents, documentWriter);
            this.printers = printers;
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            var p = setup.process();
            if (printer != null && setup.workspaceSettings().containsKey(PrintTarget.PRINTER_ID)) {
                throw new IllegalArgumentException(
                        "Clear the physical device target before changing its printer profile");
            }
            var next = new ProcessSettings(
                    or(height, p.layerHeight()),
                    or(walls, p.walls()),
                    or(infill, p.infillPercent()),
                    or(supports, p.automaticSupports()),
                    or(bedOnly, p.supportsOnBedOnly()),
                    or(threshold, p.supportThreshold()),
                    or(gap, p.supportContactGap()),
                    or(interfaces, p.interfaceLayers()),
                    or(brim, p.brimWidth()),
                    or(raft, p.raftLayers()));
            var updated = setup.withProfile(
                    or(backend, setup.backendId()),
                    or(printer, setup.printerId()),
                    material == null
                            ? setup.materialId()
                            : dev.voxelbrew.api.model.printing.PrintProfile.materialPreset(material)
                                    .orElseThrow(() -> new IllegalArgumentException("Unknown material: " + material))
                                    .id(),
                    next);
            if (!updated.backendId().equals(setup.backendId())) {
                var workspace = new HashMap<>(updated.workspaceSettings());
                workspace.remove(SlicerInstallation.SELECTION);
                updated = updated.withWorkspaceSettings(workspace);
            }
            var current = SliceProcessOptions.read(setup);
            var options = new SliceProcessOptions(
                    infillPattern == null
                            ? current.forBackend(updated.backendId()).pattern()
                            : SliceProcessOptions.InfillPattern.parse(infillPattern),
                    topLayers == null ? current.topLayers() : SliceProcessOptions.layerOverride(topLayers),
                    bottomLayers == null ? current.bottomLayers() : SliceProcessOptions.layerOverride(bottomLayers));
            if (!options.pattern().supports(updated.backendId())) {
                throw new IllegalArgumentException(
                        "Infill pattern " + options.pattern() + " is unavailable in " + updated.backendId());
            }
            updated = updated.withWorkspaceSettings(options.applyTo(updated.workspaceSettings()));
            if (printer != null && !printer.startsWith("generic-marlin-rect-")) {
                updated = updated.withPrinter(
                        ProfileHardware.resolve(printers.load().require(printer)));
            }
            return applyBedSettings(session, updated);
        }

        private Integer applyBedSettings(ModelSession session, PrintSetup updated) throws Exception {
            var bed = requestedBedSettings(BedSettings.read(updated));
            updated = bed.apply(updated);
            PrintProfile.resolve(updated);
            session.setPrintSetup(updated);
            if (showBedTemperature) {
                int target = bed.target(session.document()).requireCelsius();
                spec.commandLine()
                        .getOut()
                        .printf(
                                "surface=%s bed_temperature=%d source=%s%n",
                                bed.surface().id(), target, bed.custom() ? "manual" : "preset");
                return 0;
            }
            if (bed.overrideCelsius() != null) bed.target(updated, List.of()).requireCelsius();
            return save(session);
        }

        private BedSettings requestedBedSettings(BedSettings previous) {
            var selected = buildSurface == null ? previous.surface() : BedSettings.Surface.parse(buildSurface);
            var surface = selected == BedSettings.Surface.CUSTOM ? previous.surface() : selected;
            if (bedTemperature != null && bedTemperature.strip().equalsIgnoreCase("preset")) {
                return new BedSettings(
                        surface == BedSettings.Surface.CUSTOM ? BedSettings.Surface.DEFAULT : surface, null);
            }
            Integer temperature = previous.overrideCelsius();
            if (bedTemperature != null) temperature = BedSettings.parseCelsius(bedTemperature);
            boolean custom = selected == BedSettings.Surface.CUSTOM || buildSurface == null && previous.custom();
            return new BedSettings(surface, temperature, custom);
        }
    }

    @Command(
            name = "support",
            mixinStandardHelpOptions = true,
            description =
                    "Add or replace a body-coordinate blocker, enforcer or explicit support pillar attached to a build instance.")
    static final class Support extends VoxelBrew.FileCommand {

        @Option(names = "--id", required = true)
        String id;

        @Option(names = "--instance", required = true)
        String instance;

        @Option(names = "--role", required = true, description = "BLOCKER, ENFORCER or SOLID_SUPPORT")
        SupportVolume.Role role;

        @Option(names = "--x", defaultValue = "0")
        double x;

        @Option(names = "--y", defaultValue = "0")
        double y;

        @Option(names = "--z", defaultValue = "0")
        double z;

        @Option(names = "--width", required = true)
        double width;

        @Option(names = "--depth", required = true)
        double depth;

        @Option(names = "--height", required = true)
        double height;

        Support(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            var volumes = new ArrayList<>(setup.supports());
            volumes.removeIf(s -> s.id().equals(id));
            volumes.add(new SupportVolume(id, instance, role, x, y, z, width, depth, height));
            session.setPrintSetup(setup.withSupports(volumes));
            return save(session);
        }
    }

    @Command(
            name = "remove-instance",
            mixinStandardHelpOptions = true,
            description = "Remove a build instance; keep attached instructions available for repair.")
    static final class RemoveInstance extends VoxelBrew.FileCommand {

        @Option(names = "--instance", required = true)
        String id;

        RemoveInstance(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            instance(setup, id);
            session.setPrintSetup(setup.withInstances(
                    setup.instances().stream().filter(i -> !i.id().equals(id)).toList()));
            return save(session);
        }
    }

    @Command(
            name = "remove-support",
            mixinStandardHelpOptions = true,
            description = "Remove a support instruction or explicit pillar.")
    static final class RemoveSupport extends VoxelBrew.FileCommand {

        @Option(names = "--id", required = true)
        String id;

        RemoveSupport(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var session = session();
            var setup = session.document().printSetup();
            if (setup.supports().stream().noneMatch(s -> s.id().equals(id))) {
                throw new IllegalArgumentException("Unknown support " + id);
            }
            session.setPrintSetup(setup.withSupports(
                    setup.supports().stream().filter(s -> !s.id().equals(id)).toList()));
            return save(session);
        }
    }

    @Command(
            name = "print-setup",
            mixinStandardHelpOptions = true,
            description = "List persisted build placements, profiles and support instructions.")
    static final class Setup extends VoxelBrew.FileCommand {

        Setup(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var setup = session().document().printSetup();
            var out = spec.commandLine().getOut();
            out.println(setup.backendId()
                    + " printer="
                    + setup.printerId()
                    + " material="
                    + setup.materialId()
                    + " process="
                    + setup.process());
            setup.instances().forEach(out::println);
            setup.supports().forEach(out::println);
            return 0;
        }
    }

    @Command(
            name = "validate",
            mixinStandardHelpOptions = true,
            description = "Validate build-space meshes, bed polygon, overlap, height and support attachments.")
    static final class Validate extends VoxelBrew.FileCommand {

        Validate(DocumentSource documents, DocumentSave documentWriter) {
            super(documents, documentWriter);
        }

        @Override
        public Integer call() throws Exception {
            var result = PrintValidation.validate(dev.voxelbrew.engine.printing.ManufacturingModels.evaluate(
                    session().document(), MeshOptions.DEFAULT, pluginDirectory));
            result.meshes().forEach((id, report) -> spec.commandLine().getOut().println(id + " " + report));
            result.diagnostics().forEach(spec.commandLine().getErr()::println);
            spec.commandLine().getOut().println(result.valid() ? "VALID" : "INVALID");
            return result.valid() ? 0 : 1;
        }
    }

    @Command(
            name = "printer-profiles",
            mixinStandardHelpOptions = true,
            description = "List bundled and custom printer hardware presets.")
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class Printers implements Callable<Integer> {
        private final PrinterProfileCatalog printers;

        @Spec
        CommandLine.Model.CommandSpec spec;

        @Override
        public Integer call() {
            var result = printers.load();
            for (var entry : result.entries()) {
                var p = entry.definition();
                spec.commandLine()
                        .getOut()
                        .printf(
                                java.util.Locale.ROOT,
                                "%s\t%s\t%.1f mm height\t%.2f mm nozzle\t%d tools\t%s%n",
                                p.printer().id(),
                                entry.name(),
                                p.printer().usableHeight(),
                                p.printer().nozzleMm(),
                                p.toolCount(),
                                p.genericGcode() ? "generic-gcode" : "layout-only");
            }
            result.diagnostics().forEach(spec.commandLine().getErr()::println);
            return 0;
        }
    }

    @Command(
            name = "install",
            mixinStandardHelpOptions = true,
            description = "Install a slicer for offline use by the GUI and CLI.")
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class InstallSlicer implements Callable<Integer> {
        private final UserConfigService configuration;

        @Parameters(index = "0", description = "prusa-slicer or orca")
        String provider;

        @Spec
        CommandLine.Model.CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            var download = dev.voxelbrew.slicer.internal.SlicerDownload.find(provider)
                    .orElseThrow(
                            () -> new IllegalArgumentException("No download for " + provider + " on this platform"));
            var err = spec.commandLine().getErr();
            err.printf("%s download: %.1f MiB%n", provider, download.size() / 1048576.0);
            new SlicerInstallationStore(configuration)
                    .install(provider, new Cancellation(), percent -> err.printf("%s %d%%%n", provider, percent));
            spec.commandLine().getOut().println(provider + " installed");
            return 0;
        }
    }

    @Command(
            name = "slicers",
            mixinStandardHelpOptions = true,
            description = "List installed slicer providers and their implementation versions.")
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class Slicers implements Callable<Integer> {
        private final Supplier<SlicerProviderRegistry> slicers;

        @Option(names = "--plugin-dir")
        Path plugins = dev.voxelbrew.util.services.Services.load(dev.voxelbrew.api.userconfig.UserConfigService.class)
                .pluginsFolder();

        @Spec
        CommandLine.Model.CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            try (var registry = slicers.get()) {
                registry.withDirectory(plugins);
                registry.descriptors().forEach(spec.commandLine().getOut()::println);
            }
            return 0;
        }
    }

    @Command(
            name = "slice",
            mixinStandardHelpOptions = true,
            description =
                    "Slice the complete persisted build setup with its explicit profiles; publish text G-code atomically.")
    static final class Slice extends VoxelBrew.FileCommand {
        private final Supplier<SlicerProviderRegistry> slicers;

        private final dev.voxelbrew.api.printer.PrinterStore printerStore;

        private final UserConfigService configuration;

        @Option(names = "--output", description = "Optional output file; directory with --all")
        Path output;

        @Option(names = "--slicer", description = "Path to the pinned slicer executable")
        Path executable;

        @Option(names = "--slicer-option", description = "Backend configuration key=value (repeatable)")
        Map<String, String> slicerOptions = new java.util.LinkedHashMap<>();

        @Option(names = "--printer", description = "Saved printer name; omit for profile-only G-code")
        String printerConnection;

        @Option(names = "--plate", description = "Plate ID; defaults to active plate")
        String plate;

        @Option(names = "--all", description = "Slice every nonempty plate")
        boolean all;

        @Option(names = "--background", description = "Run in the background inside an editing session")
        boolean background;

        @Option(names = "--overwrite")
        boolean overwrite;

        private static CadDocument withSetup(CadDocument document, PrintSetup setup) {
            return new CadDocument(
                    document.id(),
                    document.features(),
                    document.cursor(),
                    setup,
                    document.parameters(),
                    document.bodyStyles(),
                    document.bodyNames(),
                    document.featureNames(),
                    document.gcode(),
                    document.printArtifacts(),
                    document.timelineGroups());
        }

        Slice(
                DocumentSource documents,
                DocumentSave documentWriter,
                Supplier<SlicerProviderRegistry> slicers,
                dev.voxelbrew.api.printer.PrinterStore printerStore,
                UserConfigService configuration) {
            super(documents, documentWriter);
            this.slicers = slicers;
            this.printerStore = printerStore;
            this.configuration = configuration;
        }

        private List<String> plateIds(PrintSetup setup) {
            if (!all) return List.of(plate == null ? setup.activePlateId() : plate);
            return setup.plates().stream()
                    .filter(p -> !p.instances().isEmpty())
                    .map(PrintPlate::id)
                    .toList();
        }

        private PrintSetup resolvePrinter(PrintSetup setup) throws java.io.IOException {
            var devices = printerConnection != null || setup.workspaceSettings().containsKey(PrintTarget.PRINTER_ID)
                    ? printerStore.load().devices()
                    : List.<dev.voxelbrew.api.printer.Printer>of();
            if (printerConnection != null) {
                var connection = devices.stream()
                        .filter(p -> p.name().equalsIgnoreCase(printerConnection.strip()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown printer: " + printerConnection));
                setup = setup.withPrinter(ProfileHardware.resolve(connection.profile()))
                        .withPrintTarget(connection.id());
            }
            String target = setup.workspaceSettings().get(PrintTarget.PRINTER_ID);
            var hardware = PrintProfile.resolve(setup).printer();
            if (target != null
                    && devices.stream()
                            .noneMatch(p -> p.id().equals(target)
                                    && p.profile().id().equals(hardware.id())
                                    && Double.compare(p.profile().nozzleDiameter(), hardware.nozzleMm()) == 0)) {
                throw new IllegalArgumentException(
                        "Selected printer connection is unavailable or references another profile");
            }
            return setup;
        }

        private dev.voxelbrew.api.slicer.SlicerWindow executionWindow(
                PrintSetup setup, dev.voxelbrew.api.slicer.SlicerProvider provider) throws java.io.IOException {
            var options = new LinkedHashMap<>(slicerOptions);
            if (executable != null) options.put("executable", executable.toString());
            String installationId = SlicerInstallation.selectedId(setup);
            var store = new SlicerInstallationStore(configuration);
            dev.voxelbrew.api.slicer.SlicerWindow window;
            if (installationId.isBlank()) {
                String providerId = provider.descriptor().id();
                if (options.isEmpty() && store.providerDefaults(providerId).isEmpty()) {
                    var managed = store.load().stream()
                            .filter(entry -> entry.providerId().equals(providerId)
                                    && entry.bundled()
                                    && entry.settings().containsKey("executable"))
                            .findFirst();
                    if (managed.isPresent()) return managed.get().executionWindow(Map.of());
                }
                window = new CliSlicerWindow(store, provider.descriptor().id(), options);
            } else {
                var installation = store.require(installationId);
                if (!installation.operational()
                        || !installation
                                .providerId()
                                .equals(provider.descriptor().id())) {
                    throw new IllegalArgumentException(
                            "Selected slicer installation is unavailable or failed its check");
                }
                window = installation.executionWindow(options);
            }
            return window;
        }

        private Map<Path, PrintArtifact> destinations(Map<String, SliceService.Result> results)
                throws java.io.IOException {
            var outputs = new LinkedHashMap<Path, PrintArtifact>();
            if (output != null) {
                if (all) java.nio.file.Files.createDirectories(output);
                results.forEach((id, result) -> outputs.put(
                        all ? output.resolve(id + "." + result.artifact().format()) : output, result.artifact()));
            }
            for (var destination : outputs.keySet()) {
                if (destination
                                .toAbsolutePath()
                                .normalize()
                                .equals(file.toAbsolutePath().normalize())
                        || java.nio.file.Files.exists(destination)
                                && java.nio.file.Files.exists(file)
                                && java.nio.file.Files.isSameFile(destination, file)) {
                    throw new IllegalArgumentException("Artifact destination is the document file");
                }
            }
            return outputs;
        }

        private void validateRevision(CadDocument original, String revision) throws java.io.IOException {
            var live = documents.load(file);
            if (!revision.equals(dev.voxelbrew.engine.persistence.DocumentCodec.fingerprint(live))
                    || !Objects.equals(
                            original.printSetup().workspaceSettings().get(PrintTarget.PRINTER_ID),
                            live.printSetup().workspaceSettings().get(PrintTarget.PRINTER_ID))
                    || !SlicerInstallation.selectedId(original.printSetup())
                            .equals(SlicerInstallation.selectedId(live.printSetup()))
                    || !original.printArtifacts().equals(live.printArtifacts())
                    || !original.gcode().equals(live.gcode())) {
                throw new SliceService.OutdatedException();
            }
        }

        @Override
        public Integer call() throws Exception {
            if (background) throw new IllegalArgumentException("--background requires an editing session");
            if (all && plate != null) throw new IllegalArgumentException("Choose --plate or --all");
            var original = session().document();
            var ids = plateIds(original.printSetup());
            if (ids.isEmpty()) throw new IllegalArgumentException("No nonempty plates to slice");

            var cancellation = new Cancellation();
            var finished = new CountDownLatch(1);
            var shutdown = new Thread(
                    () -> {
                        cancellation.cancel();
                        try {
                            finished.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    },
                    "voxelbrew-slice-cancel");
            Runtime.getRuntime().addShutdownHook(shutdown);
            try (var registry = slicers.get()) {
                registry.withDirectory(pluginDirectory);
                var setup = resolvePrinter(original.printSetup());
                BedSettings.read(setup).target(withSetup(original, setup)).requireCelsius();
                var provider = registry.require(setup.backendId());
                var window = executionWindow(setup, provider);
                var results = new LinkedHashMap<String, SliceService.Result>();
                var jobs = new LinkedHashMap<>(original.gcode());
                var artifacts = new LinkedHashMap<>(original.printArtifacts());
                for (String id : ids) {
                    cancellation.check();
                    var selected = withSetup(original, setup.selectPlate(id));
                    var model = ManufacturingModels.evaluate(selected, MeshOptions.DEFAULT, pluginDirectory);
                    var result = SliceService.slice(
                            provider,
                            model,
                            dev.voxelbrew.engine.printing.PlateFilaments.from(selected, model),
                            window,
                            cancellation,
                            spec.commandLine().getErr()::println);
                    if (result.isEmpty()) return 0;
                    results.put(id, result.get());
                    jobs.put(id, result.get().job().lines());
                    artifacts.put(id, result.get().artifact());
                }
                var next = withSetup(original, setup).withGcode(jobs).withPrintArtifacts(artifacts);
                var outputs = destinations(results);
                String revision = dev.voxelbrew.engine.persistence.DocumentCodec.fingerprint(original);
                SliceService.publish(
                        outputs,
                        overwrite,
                        cancellation,
                        () -> validateRevision(original, revision),
                        () -> documentWriter.save(next, file, true));
                results.values()
                        .forEach(result ->
                                describe(result.job(), spec.commandLine().getOut()));
                outputs.keySet().forEach(path -> spec.commandLine().getOut().println("Job: " + path));
                return 0;
            } finally {
                finished.countDown();
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdown);
                } catch (IllegalStateException shuttingDown) {
                    /* cancellation hook is running */
                }
            }
        }
    }

    @Command(
            name = "inspect-job",
            mixinStandardHelpOptions = true,
            description = "Independently inspect actual G-code deposition layers, roles, estimates and job provenance.")
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class InspectJob implements Callable<Integer> {
        private final dev.voxelbrew.importer.GcodeSource gcode;
        private final DocumentSource documents;

        @Parameters(index = "0", arity = "0..1", description = "G-code file; omit when using --document")
        Path file;

        @Option(names = "--plate")
        String plate;

        @Option(names = "--from-layer", defaultValue = "1")
        int firstLayer;

        @Option(names = "--to-layer")
        Integer lastLayer;

        @Option(names = "--role", description = "Repeat to filter toolpath roles")
        GcodeJob.Role[] roles;

        @Option(names = "--paths", description = "Print filtered path segments")
        boolean paths;

        @Spec
        CommandLine.Model.CommandSpec spec;

        private GcodeJob loadJob() throws java.io.IOException {
            Path documentPath = spec.root().findOption("--document").getValue();
            GcodeJob job;
            if (documentPath != null) {
                if (file != null) throw new IllegalArgumentException("Choose --document or a G-code file");
                var document = documents.load(documentPath);
                var lines = document.gcode()
                        .getOrDefault(plate == null ? document.printSetup().activePlateId() : plate, List.of());
                if (lines.isEmpty()) throw new IllegalArgumentException("No stored job for this plate");
                job = gcode.readLines(lines);
            } else {
                if (file == null) throw new IllegalArgumentException("Specify --document or a G-code file");
                job = gcode.read(file);
            }
            return job;
        }

        @Override
        public Integer call() throws Exception {
            var job = loadJob();
            describe(job, spec.commandLine().getOut());
            if (paths || roles != null || lastLayer != null || firstLayer != 1) {
                int end = lastLayer == null ? job.modelLayers().size() : lastLayer;
                if (firstLayer < 1
                        || end < firstLayer
                        || end > job.modelLayers().size()) {
                    throw new IllegalArgumentException("Invalid layer range");
                }
                double low = job.modelLayers().get(firstLayer - 1),
                        high = job.modelLayers().get(end - 1);
                var selectedRoles =
                        roles == null ? EnumSet.allOf(GcodeJob.Role.class) : new HashSet<>(Arrays.asList(roles));
                var segments = job.segments().stream()
                        .filter(segment -> segment.z1() >= low - 1e-6
                                && segment.z1() <= high + 1e-6
                                && selectedRoles.contains(segment.role()))
                        .toList();
                spec.commandLine().getOut().println("filtered_segments=" + segments.size());
                if (paths) segments.forEach(spec.commandLine().getOut()::println);
            }
            return 0;
        }
    }

    static void register(CommandLine cli) {
        cli.addSubcommand("split", Split.class);
        cli.addSubcommand("place", Place.class);
        cli.addSubcommand("duplicate", Duplicate.class);
        cli.addSubcommand("lay-on-face", LayOnFace.class);
        cli.addSubcommand("print-settings", Settings.class);
        cli.addSubcommand("support", Support.class);
        cli.addSubcommand("remove-instance", RemoveInstance.class);
        cli.addSubcommand("remove-support", RemoveSupport.class);
        cli.addSubcommand("print-setup", Setup.class);
        cli.addSubcommand("validate", Validate.class);
        cli.addSubcommand("slicers", Slicers.class);
        cli.addSubcommand("printer-profiles", Printers.class);
        cli.addSubcommand("slice", Slice.class);
        cli.addSubcommand("inspect-job", InspectJob.class);
    }

    private static BodyInstance instance(PrintSetup setup, String id) {
        return setup.instances().stream()
                .filter(i -> i.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown build instance " + id));
    }

    private static <T> T or(T supplied, T existing) {
        return supplied == null ? existing : supplied;
    }

    private static void describe(GcodeJob job, java.io.PrintWriter out) {
        out.println("model_layers="
                + job.modelLayers().size()
                + " deposition_moves="
                + job.segments().stream().filter(GcodeJob.Segment::deposits).count());
        out.println("estimated_time="
                + job.estimatedTime().orElse("unknown")
                + " filament_mm="
                + (job.filamentMm().isPresent() ? job.filamentMm().getAsDouble() : "unknown"));
        for (var role : GcodeJob.Role.values()) {
            long count = job.segments().stream().filter(s -> s.role() == role).count();
            if (count > 0) out.println(role + "=" + count);
        }
        job.report().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> out.println(e.getKey() + "=" + e.getValue()));
    }

    private PrintingCommands() {}
}
