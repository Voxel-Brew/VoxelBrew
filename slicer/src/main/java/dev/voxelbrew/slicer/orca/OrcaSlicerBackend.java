package dev.voxelbrew.slicer.orca;

import com.google.gson.*;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.api.slicer.SlicerException;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.slicer.internal.ProcessRunner;
import dev.voxelbrew.slicer.internal.ProcessSlicer;
import dev.voxelbrew.slicer.internal.SlicerScratch;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;

/** Keeps the Orca package for Bambu targets and publishes plate G-code for other printers. */
public final class OrcaSlicerBackend implements ProcessSlicer {
    public static final String VERSION = "2.5.5";
    private static final Set<Capability> CAPABILITIES =
            Set.of(Capability.AUTOMATIC_SUPPORTS, Capability.BUILD_PLATE_SUPPORTS, Capability.BRIM, Capability.RAFT);
    private final boolean bambuStudio;
    private final Map<String, String> options;

    private record BedPreset(String type, String temperatureKey) {
        static BedPreset forSurface(BedSettings.Surface surface) {
            return switch (surface) {
                case TEXTURED_PEI, CUSTOM -> new BedPreset("Textured PEI Plate", "textured_plate_temp");
                case SMOOTH_PEI, HIGH_TEMP, BAMBU_3D_EFFECT, GRAPHIC_EFFECT ->
                    new BedPreset("High Temp Plate", "hot_plate_temp");
                case SUPERTACK -> new BedPreset("Supertack Plate", "supertack_plate_temp");
            };
        }
    }

    static String machineId(String id) {
        return switch (id) {
            case "prusa-core-one-plus", "prusa-core-one-plus-gen2" -> "prusacoreone";
            case "prusa-core-one-l-plus" -> "prusacoreonel";
            case "snapmaker-artisan-premium" -> "snapmakerartisan";
            case "prusa-xl-1-tool" -> "prusaxl";
            case "prusa-xl-5-tool" -> "prusaxl5t";
            case "snapmaker-2-0-a250" -> "snapmakera250";
            case "snapmaker-2-0-a350" -> "snapmakera350";
            default -> normalize(id);
        };
    }

    static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replace("+", "plus").replaceAll("[^a-z0-9]", "");
    }

    static void addProcessOptions(Map<String, String> overrides, PrintSetup setup, double infillPercent) {
        var options = SliceProcessOptions.read(setup);
        var pattern = options.patternAtDensity(infillPercent);
        if (pattern != SliceProcessOptions.InfillPattern.DEFAULT) {
            overrides.put(
                    "sparse-infill-pattern",
                    switch (pattern) {
                        case LINES -> "rectilinear";
                        default -> pattern.name().toLowerCase(Locale.ROOT);
                    });
        }
        if (options.topLayers() != null) {
            overrides.put("top-shell-layers", options.topLayers().toString());
            overrides.put("top-shell-thickness", "0");
        }
        if (options.bottomLayers() != null) {
            overrides.put("bottom-shell-layers", options.bottomLayers().toString());
            overrides.put("bottom-shell-thickness", "0");
        }
    }

    private static void extractGcode(Path packageFile, Path output)
            throws IOException, SlicerException.InvalidArtifact {
        if (!Files.isRegularFile(packageFile) || Files.size(packageFile) > 48L * 1024 * 1024) {
            throw new SlicerException.InvalidArtifact("Missing or oversized Orca package");
        }
        try (var zip = new ZipFile(packageFile.toFile())) {
            var entry = zip.getEntry("Metadata/plate_1.gcode");
            if (entry == null || entry.getSize() < 1 || entry.getSize() > 64L * 1024 * 1024) {
                throw new SlicerException.InvalidArtifact("Orca package lacks bounded plate 1 G-code");
            }
            try (var input = zip.getInputStream(entry)) {
                byte[] content = input.readNBytes(64 * 1024 * 1024 + 1);
                if (content.length > 64 * 1024 * 1024) {
                    throw new SlicerException.InvalidArtifact("Oversized packaged G-code");
                }
                Files.write(output, content);
            }
        }
    }

    private static void validateMachine(JsonObject machine, JsonArray nozzles) throws SlicerException.Configuration {
        for (String key : List.of("machine_start_gcode", "machine_end_gcode")) {
            var value = machine.get(key);
            if (value != null && value.isJsonArray() && value.getAsJsonArray().size() == 1) {
                machine.add(key, value.getAsJsonArray().get(0));
            }
            if (!machine.has(key)
                    || !machine.get(key).isJsonPrimitive()
                    || machine.get(key).getAsString().isBlank()) {
                throw new SlicerException.Configuration("Export a complete Orca machine preset with " + key);
            }
        }
        try {
            for (var item : nozzles) {
                if (!item.isJsonPrimitive() || !Double.isFinite(item.getAsDouble()) || item.getAsDouble() <= 0) {
                    throw new SlicerException.Configuration("Orca machine preset needs a positive nozzle diameter");
                }
            }
        } catch (NumberFormatException invalid) {
            throw new SlicerException.Configuration("Orca machine preset needs a numeric nozzle diameter");
        }
    }

    static OrcaSlicerBackend bambuStudio() {
        return new OrcaSlicerBackend(Map.of(), true);
    }

    public OrcaSlicerBackend() {
        this(Map.of(), false);
    }

    private OrcaSlicerBackend(Map<String, String> options, boolean bambuStudio) {
        this.bambuStudio = bambuStudio;
        this.options = Map.copyOf(options);
    }

    @Override
    public Descriptor descriptor() {
        if (bambuStudio) return new Descriptor("bambu-studio", "Bambu Studio (H3C)", CAPABILITIES, Set.of("gcode"));
        return new Descriptor("orca", "OrcaSlicer", CAPABILITIES, Set.of("gcode"));
    }

    @Override
    public Map<String, String> configurationOptions() {
        if (bambuStudio) return Map.of("executable", "bambu-studio");
        return Map.of("executable", "orca-slicer", "machine", "", "process", "", "filament", "");
    }

    @Override
    public ProcessSlicer configure(Map<String, String> values) {
        if (!configurationOptions().keySet().containsAll(values.keySet())) {
            throw new IllegalArgumentException("Unknown OrcaSlicer option");
        }
        var merged = new HashMap<>(options);
        merged.putAll(values);
        return new OrcaSlicerBackend(merged, bambuStudio);
    }

    @Override
    public Path executable() {
        return Path.of(options.getOrDefault("executable", configurationOptions().get("executable")));
    }

    @Override
    public InputFormat inputFormat() {
        return new InputFormat("3mf", "3mf");
    }

    private void validateTools(Request request, JsonArray nozzles, JsonObject machine)
            throws SlicerException.UnsupportedInput {
        var hardware = request.model().setup().printerSnapshot();
        int tools = nozzles.size();
        if (bambuStudio
                && tools == 1
                && BundledOrcaPresets.values(machine, "extruder_max_nozzle_count")
                        .equals(List.of("9"))) {
            tools = 9;
        }
        if (hardware != null && tools != hardware.toolCount()) {
            throw new SlicerException.UnsupportedInput("Orca machine tool count differs from selected slicer printer");
        }
        if (nozzles.asList().stream()
                .anyMatch(value -> Math.abs(value.getAsDouble()
                                - request.model().profile().printer().nozzleMm())
                        > 0.0001)) {
            throw new SlicerException.UnsupportedInput("Orca machine nozzle differs from selected slicer printer");
        }
    }

    private Path preset(String key) throws SlicerException.Configuration {
        String value = options.getOrDefault(key, "");
        if (value.isBlank() || !Files.isRegularFile(Path.of(value))) {
            throw new SlicerException.Configuration("Configure OrcaSlicer " + key + " preset JSON");
        }
        return Path.of(value).toAbsolutePath();
    }

    @Override
    public Probe probe(Path executable, Cancellation cancellation) throws IOException, SlicerException {
        if (!bambuStudio) {
            machinePreset();
            readPreset("process");
            readPreset("filament");
        }
        try (var scratch = new SlicerScratch("voxelbrew-orca-probe-")) {
            Path directory = scratch.directory();
            Path settings = directory.resolve("settings.json");
            ProcessRunner.run(
                    List.of(executable.toString(), "--export-settings", settings.toString()),
                    directory,
                    cancellation,
                    line -> {});
            if (!Files.isRegularFile(settings) || Files.size(settings) > 4 * 1024 * 1024) {
                throw new SlicerException.Execution("Orca CLI did not export settings");
            }
            JsonObject exported;
            try (var reader = Files.newBufferedReader(settings)) {
                exported = JsonParser.parseReader(reader).getAsJsonObject();
            }
            if (bambuStudio) {
                if (!"02.09.02.65".equals(BundledOrcaPresets.field(exported, "version"))) {
                    throw new SlicerException.Configuration("Expected Bambu Studio 02.09.02.65");
                }
                return new Probe("Bambu Studio 02.09.02.65", CAPABILITIES);
            }
            String version = BundledOrcaPresets.field(exported, "version");
            if (!VERSION.equals(version) && !"2.5.0".equals(version)) {
                throw new SlicerException.Configuration("Expected OrcaSlicer " + VERSION + " or 2.5.0");
            }
            return new Probe("OrcaSlicer " + version, CAPABILITIES);
        }
    }

    private JsonObject readPreset(String key) throws IOException, SlicerException.Configuration {
        try (var reader = Files.newBufferedReader(preset(key))) {
            var value = JsonParser.parseReader(reader);
            if (value.isJsonObject() && !value.getAsJsonObject().isEmpty()) return value.getAsJsonObject();
        } catch (JsonParseException invalid) {
            throw new SlicerException.Configuration(
                    "Invalid Orca " + key + " preset JSON: " + invalid.getMessage(), invalid);
        }
        throw new SlicerException.Configuration("Expected a nonempty Orca " + key + " preset");
    }

    private String filamentPresets(
            Request request, PlateFilaments palette, JsonObject machine, String bedKey, int bedTemperature)
            throws IOException, SlicerException {
        var base = readPreset("filament");
        var nozzle = NozzleTemperature.read(request.model().setup());
        Map<String, JsonObject> catalog = null;
        var files = new StringJoiner(";");
        for (var slot : palette.slots()) {
            var filament = base.deepCopy();
            if (!base.has("filament_type")
                    || !base.getAsJsonArray("filament_type")
                            .get(0)
                            .getAsString()
                            .equalsIgnoreCase(slot.material())) {
                if (catalog == null) {
                    String vendor = BundledOrcaPresets.vendor(
                            request.model().profile().printer().id());
                    Path path = preset("machine").resolveSibling("voxelbrew-" + vendor);
                    if (!Files.isDirectory(path)) {
                        path = request.executable()
                                .toAbsolutePath()
                                .resolveSibling("resources")
                                .resolve("profiles")
                                .resolve(
                                        switch (vendor) {
                                            case "prusa" -> "Prusa";
                                            case "snapmaker" -> "Snapmaker";
                                            default -> "BBL";
                                        });
                    }
                    catalog = BundledOrcaPresets.readCatalog(path, request.cancellation());
                }
                filament = BundledOrcaPresets.filament(
                                catalog,
                                machine,
                                machine.get("name").getAsString(),
                                slot.material(),
                                request.cancellation())
                        .deepCopy();
            }
            var color = new JsonArray();
            color.add(slot.color());
            filament.add("filament_colour", color);
            var temperatures = new JsonArray();
            temperatures.add(Integer.toString(bedTemperature));
            filament.add(bedKey, temperatures);
            filament.add(bedKey + "_initial_layer", temperatures.deepCopy());
            if (nozzle.overrideCelsius() != null) {
                var nozzleTemperatures = new JsonArray();
                nozzleTemperatures.add(nozzle.overrideCelsius().toString());
                filament.add("nozzle_temperature", nozzleTemperatures);
                filament.add("nozzle_temperature_initial_layer", nozzleTemperatures.deepCopy());
            }
            var file = request.workingDirectory()
                    .resolve("filament-" + (palette.slots().indexOf(slot) + 1) + ".json");
            Files.writeString(file, filament.toString());
            files.add(file.toString());
        }
        return files.toString();
    }

    private JsonObject machinePreset() throws IOException, SlicerException.Configuration {
        var machine = readPreset("machine");
        var model = machine.get("printer_model");
        var nozzle = machine.get("nozzle_diameter");
        if (model == null
                || !model.isJsonPrimitive()
                || nozzle == null
                || !nozzle.isJsonArray()
                || nozzle.getAsJsonArray().isEmpty()
                || !nozzle.getAsJsonArray().get(0).isJsonPrimitive()) {
            throw new SlicerException.Configuration(
                    "Export a complete Orca machine preset including printer_model and nozzle_diameter");
        }
        validateMachine(machine, nozzle.getAsJsonArray());
        return machine;
    }

    private Path machineWithProfileGcode(Request request, JsonObject machine) throws IOException, SlicerException {
        var machinePath = preset("machine");
        var movement = request.profileGcode();
        if (movement.before().isEmpty() && movement.after().isEmpty()) return machinePath;
        if (!movement.before().isEmpty()) {
            machine.addProperty(
                    "machine_start_gcode",
                    movement.startup(machine.get("machine_start_gcode").getAsString()));
        }
        if (!movement.after().isEmpty()) {
            machine.addProperty(
                    "machine_end_gcode",
                    movement.shutdown(machine.get("machine_end_gcode").getAsString()));
        }
        machinePath = request.workingDirectory().resolve("machine.json");
        Files.writeString(machinePath, new Gson().toJson(machine));
        return machinePath;
    }

    @Override
    public RunResult slice(Request request) throws IOException, SlicerException {
        if (bambuStudio) {
            var profile = request.model().profile();
            if (!profile.printer().id().equals("bambu-lab-h3c")) {
                throw new SlicerException.UnsupportedInput("This Bambu Studio provider requires H3C");
            }
            var directory = request.executable().toAbsolutePath().resolveSibling("resources/profiles/BBL");
            var presets =
                    BundledOrcaPresets.prepare(request.workingDirectory(), directory, profile, request.cancellation());
            return new OrcaSlicerBackend(presets, true).sliceConfigured(request);
        }
        return sliceConfigured(request);
    }

    private RunResult sliceConfigured(Request request) throws IOException, SlicerException {
        if (!request.model().setup().supports().isEmpty()) {
            throw new SlicerException.UnsupportedInput(
                    "Orca support volumes are not supported; remove explicit supports before slicing");
        }
        var machine = machinePreset();
        String model = machine.get("printer_model").getAsString();
        var nozzles = machine.getAsJsonArray("nozzle_diameter");
        double nozzle = nozzles.get(0).getAsDouble();
        validateTools(request, nozzles, machine);
        String target = request.model().profile().printer().id();
        if (!normalize(model).equals(machineId(target))) {
            throw new SlicerException.UnsupportedInput(
                    "Orca machine model differs from selected slicer printer: " + model);
        }
        var process = request.model().profile().process();
        var overrides = new LinkedHashMap<String, String>();
        overrides.put("layer-height", Double.toString(process.layerHeight()));
        overrides.put("initial-layer-print-height", Double.toString(process.layerHeight()));
        overrides.put("enable-arc-fitting", "0");
        overrides.put("wall-loops", Integer.toString(process.walls()));
        overrides.put("sparse-infill-density", process.infillPercent() + "%");
        addProcessOptions(overrides, request.model().setup(), process.infillPercent());
        overrides.put("enable-support", process.automaticSupports() ? "1" : "0");
        overrides.put("support-on-build-plate-only", process.supportsOnBedOnly() ? "1" : "0");
        overrides.put("support-threshold-angle", Double.toString(process.supportThreshold()));
        overrides.put("support-top-z-distance", Double.toString(process.supportContactGap()));
        overrides.put("support-interface-top-layers", Integer.toString(process.interfaceLayers()));
        overrides.put("brim-width", Double.toString(process.brimWidth()));
        overrides.put("brim-type", process.brimWidth() > 0 ? "outer_only" : "no_brim");
        overrides.put("raft-layers", Integer.toString(process.raftLayers()));
        var setup = request.model().setup();
        var palette = PlateFilaments.read(setup.workspaceSettings());
        var bed = BedSettings.read(setup);
        int bedTemperature = palette.bedTarget(setup).requireCelsius();
        var bedPreset = BedPreset.forSurface(bed.surface());
        overrides.put("curr-bed-type", bedPreset.type());
        String bedKey = bedPreset.temperatureKey();
        if (!bambuStudio) {
            overrides.put("inner-wall-filament-id", "0");
            overrides.put("outer-wall-filament-id", "0");
            overrides.put("sparse-infill-filament-id", "0");
            overrides.put("internal-solid-filament-id", "0");
        }
        overrides.put("support-filament", "1");
        overrides.put("support-interface-filament", "1");
        String filaments = preset("filament").toString();
        if (!palette.slots().isEmpty()) {
            filaments = filamentPresets(request, palette, machine, bedKey, bedTemperature);
            overrides.put(
                    "filament-colour",
                    String.join(
                            ";",
                            palette.slots().stream()
                                    .map(dev.voxelbrew.api.model.BodyStyle::color)
                                    .toList()));
        } else {
            var nozzleSetting = NozzleTemperature.read(request.model().setup());
            double preset = request.model().profile().material().nozzleTemperature();
            String temperature = Double.toString(nozzleSetting.target(preset));
            overrides.put("nozzle-temperature", temperature);
            overrides.put("nozzle-temperature-initial-layer", temperature);
            String argument = bedKey.replace('_', '-');
            overrides.put(argument, Integer.toString(bedTemperature));
            overrides.put(argument + "-initial-layer", Integer.toString(bedTemperature));
        }
        overrides.put("enable-prime-tower", palette.slots().size() > 1 ? "1" : "0");
        var machinePath = machineWithProfileGcode(request, machine);
        Path packageFile = request.workingDirectory().resolve("plate.gcode.3mf");
        var command = new ArrayList<String>();
        command.add(request.executable().toString());
        if (!bambuStudio) {
            command.add("--logfile");
            command.add(request.workingDirectory().resolve("orca.log").toString());
        }
        command.addAll(List.of(
                "--load-settings",
                machinePath + ";" + preset("process"),
                "--load-filaments",
                filaments,
                "--slice",
                "1",
                "--export-3mf",
                packageFile.toString()));
        overrides.forEach((key, value) -> command.add("--" + key + "=" + value));
        if (palette.slots().size() > 1) {
            var objects = new ArrayList<Map<String, Object>>();
            for (var instance : request.model().instances()) {
                objects.add(Map.of(
                        "path",
                        request.instanceFile(instance, objects.size()).toString(),
                        "count",
                        1,
                        "filaments",
                        List.of(palette.bodies().get(instance.bodyId())),
                        "assemble_index",
                        List.of(1)));
            }
            var plate = Map.of("plate_name", "VoxelBrew", "need_arrange", false, "objects", objects);
            var assembly = request.workingDirectory().resolve("assembly.json");
            Files.writeString(assembly, new Gson().toJson(Map.of("plates", List.of(plate))));
            command.addAll(List.of("--load-assemble-list", assembly.toString()));
        } else {
            command.addAll(
                    List.of("--arrange", "0", "--orient", "0", request.input().toString()));
        }
        try {
            ProcessRunner.run(command, request.workingDirectory(), request.cancellation(), request.diagnostics());
        } catch (SlicerException.Execution failure) {
            var log = request.workingDirectory().resolve("orca.log");
            if (Files.isRegularFile(log)) {
                try (var lines = Files.lines(log)) {
                    lines.forEach(request.diagnostics());
                }
            }
            throw failure;
        }
        request.cancellation().check();
        extractGcode(packageFile, request.output());
        if (!target.startsWith("bambu-lab-")) return new RunResult(overrides);
        var metadata = Map.of(
                "model",
                model,
                "printer",
                target,
                "nozzle_mm",
                Double.toString(nozzle),
                "tool",
                java.util.stream.IntStream.range(0, Math.max(1, palette.slots().size()))
                        .mapToObj(Integer::toString)
                        .collect(java.util.stream.Collectors.joining(",")),
                "backend",
                descriptor().id(),
                "revision",
                request.model().revision());
        return new RunResult(overrides, PrintArtifact.of("gcode.3mf", Files.readAllBytes(packageFile), metadata));
    }
}
