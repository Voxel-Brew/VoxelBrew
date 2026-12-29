package dev.voxelbrew.slicer.cura;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.api.slicer.SlicerException;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.slicer.internal.ProcessRunner;
import dev.voxelbrew.slicer.internal.ProcessSlicer;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Headless CuraEngine adapter using matching, user-supplied machine definitions. */
public final class CuraSlicerBackend implements ProcessSlicer {
    private final Map<String, String> configuration;

    private static String definitionGcode(Path definition, String setting) throws IOException, SlicerException {
        var visited = new HashSet<Path>();
        var search = new ArrayList<Path>();
        search.add(definition.getParent());
        var configured = System.getenv("CURA_ENGINE_SEARCH_PATH");
        if (configured != null) {
            Arrays.stream(configured.split(File.pathSeparator))
                    .filter(path -> !path.isBlank())
                    .map(Path::of)
                    .forEach(search::add);
        }
        while (visited.add(definition)) {
            try (var reader = Files.newBufferedReader(definition)) {
                var json = JsonParser.parseReader(reader).getAsJsonObject();
                for (String section : List.of("overrides", "settings")) {
                    if (json.get(section) instanceof JsonObject settings) {
                        var value = defaultSetting(settings, setting);
                        if (value.isPresent()) return value.get();
                    }
                }
                if (!json.has("inherits")) return "";
                String parent = json.get("inherits").getAsString();
                definition = search.stream()
                        .map(directory -> directory
                                .resolve(parent + ".def.json")
                                .toAbsolutePath()
                                .normalize())
                        .filter(Files::isRegularFile)
                        .findFirst()
                        .orElseThrow(() ->
                                new SlicerException.Configuration("Cannot resolve Cura machine definition: " + parent));
            } catch (JsonParseException | IllegalStateException invalid) {
                throw new SlicerException.Configuration("Cannot read Cura machine G-code from " + definition);
            }
        }
        throw new SlicerException.Configuration("Cura machine definitions have an inheritance cycle");
    }

    private static Optional<String> defaultSetting(JsonObject settings, String key) {
        if (settings.get(key) instanceof JsonObject setting && setting.has("default_value")) {
            return Optional.of(setting.get("default_value").getAsString());
        }
        for (var entry : settings.entrySet()) {
            if (entry.getValue() instanceof JsonObject category
                    && category.get("children") instanceof JsonObject children) {
                var value = defaultSetting(children, key);
                if (value.isPresent()) return value;
            }
        }
        return Optional.empty();
    }

    public CuraSlicerBackend() {
        this(Map.of());
    }

    private CuraSlicerBackend(Map<String, String> configuration) {
        this.configuration = Map.copyOf(configuration);
    }

    @Override
    public Descriptor descriptor() {
        return new Descriptor("cura", "CuraEngine", Set.of(), Set.of("gcode"));
    }

    @Override
    public Map<String, String> configurationOptions() {
        return Map.of("executable", "CuraEngine", "definition", "", "settings", "");
    }

    @Override
    public ProcessSlicer configure(Map<String, String> options) {
        if (!configurationOptions().keySet().containsAll(options.keySet())) {
            throw new IllegalArgumentException("Unknown Cura option");
        }
        var merged = new TreeMap<>(configuration);
        merged.putAll(options);
        return new CuraSlicerBackend(merged);
    }

    @Override
    public Path executable() {
        String value = configuration.getOrDefault("executable", "CuraEngine");
        return Path.of(value.isBlank() ? "CuraEngine" : value);
    }

    @Override
    public Probe probe(Path executable, Cancellation cancellation) throws IOException, SlicerException {
        String definition = configuration.getOrDefault("definition", "");
        if (definition.isBlank() || !Files.isRegularFile(Path.of(definition))) {
            throw new SlicerException.Configuration(
                    "Configure slicer.cura.definition with a CuraEngine definition JSON file");
        }
        try (var reader = Files.newBufferedReader(Path.of(definition))) {
            var value = JsonParser.parseReader(reader);
            if (!value.isJsonObject() || !value.getAsJsonObject().has("version")) {
                throw new SlicerException.Configuration("Expected a versioned CuraEngine machine definition");
            }
        } catch (JsonParseException invalid) {
            throw new SlicerException.Configuration(
                    "Invalid CuraEngine definition JSON: " + invalid.getMessage(), invalid);
        }
        String settings = configuration.getOrDefault("settings", "");
        if (!settings.isBlank() && !Files.isReadable(Path.of(settings))) {
            throw new SlicerException.Configuration("Cannot read CuraEngine settings: " + settings);
        }
        if (!settings.isBlank()) {
            try (var reader = Files.newBufferedReader(Path.of(settings))) {
                new Properties().load(reader);
            } catch (IllegalArgumentException invalid) {
                throw new SlicerException.Configuration(
                        "Invalid CuraEngine settings: " + invalid.getMessage(), invalid);
            }
        }
        String output = ProcessRunner.run(List.of(executable.toString(), "help"), null, cancellation, line -> {});
        var version = java.util.regex.Pattern.compile("Cura_SteamEngine version (5\\.[^\\s]+)")
                .matcher(output);
        if (!version.find()) {
            throw new SlicerException.Configuration("Expected CuraEngine 5.x; executable reported: " + output);
        }
        return new Probe("CuraEngine " + version.group(1), Set.of());
    }

    private void configureMachine(ManufacturingModel model, Map<String, String> result)
            throws IOException, SlicerException {
        var profile = model.profile();
        var hardware = model.setup().printerSnapshot();
        String configuredPrinter = result.remove("voxelbrew.printer_id");
        if (profile.printer().firmware().equals("vendor") || (hardware != null && !hardware.genericGcode())) {
            if (!profile.printer().id().equals(configuredPrinter)) {
                throw new SlicerException.Configuration("Configure Cura machine settings with voxelbrew.printer_id="
                        + profile.printer().id());
            }
            for (String key : List.of("machine_start_gcode", "machine_end_gcode", "machine_gcode_flavor")) {
                if (result.getOrDefault(key, "").isBlank()) {
                    String definition = configuration.getOrDefault("definition", "");
                    if (!definition.isBlank()) {
                        result.put(key, definitionGcode(Path.of(definition).toAbsolutePath(), key));
                    }
                    if (result.getOrDefault(key, "").isBlank()) {
                        throw new SlicerException.Configuration("Missing Cura machine setting: " + key);
                    }
                }
            }
        } else {
            result.put("machine_gcode_flavor", "RepRap (Marlin/Sprinter)");
        }
        var filaments = PlateFilaments.read(model.setup().workspaceSettings());
        int tools = filaments.slots().size();
        if (hardware != null && !hardware.genericGcode()) {
            if (tools > hardware.toolCount()) {
                throw new SlicerException.UnsupportedInput("Cura machine has too few tools");
            }
            tools = hardware.toolCount();
        }
        result.put("machine_extruder_count", Integer.toString(Math.max(1, tools)));
        result.put("machine_nozzle_size", Double.toString(profile.printer().nozzleMm()));
    }

    Map<String, String> settings(ManufacturingModel model) throws IOException, SlicerException {
        var profile = model.profile();
        var process = profile.process();
        if ((!profile.printer().firmware().equals("marlin2")
                        && !profile.printer().firmware().equals("vendor"))
                || !profile.printer().outputFormat().equals("gcode")) {
            throw new SlicerException.UnsupportedInput("Cura adapter requires Marlin 2 text G-code");
        }
        if (!model.setup().supports().isEmpty()
                || process.automaticSupports()
                || process.brimWidth() > 0
                || process.raftLayers() > 0) {
            throw new SlicerException.UnsupportedInput(
                    "Cura support volumes, automatic supports, brim and raft are not yet supported");
        }
        var result = new TreeMap<String, String>();
        String settings = configuration.getOrDefault("settings", "");
        if (!settings.isBlank()) {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(Path.of(settings))) {
                properties.load(reader);
            }
            properties.forEach((key, value) -> result.put(key.toString(), value.toString()));
        }
        configureMachine(model, result);
        var filaments = PlateFilaments.read(model.setup().workspaceSettings());
        for (var key : List.of(
                "line_width",
                "wall_line_width",
                "wall_line_width_0",
                "wall_line_width_x",
                "infill_line_width",
                "skin_line_width")) {
            result.put(key, Double.toString(profile.printer().nozzleMm()));
        }
        result.put("material_type", profile.material().id());
        result.put("material_diameter", Double.toString(profile.material().filamentDiameter()));
        String nozzleTemperature = Double.toString(
                NozzleTemperature.read(model.setup()).target(profile.material().nozzleTemperature()));
        result.put("material_print_temperature", nozzleTemperature);
        result.put("material_print_temperature_layer_0", nozzleTemperature);
        String bedTemperature =
                Integer.toString(filaments.bedTarget(model.setup()).requireCelsius());
        result.put("material_bed_temperature", bedTemperature);
        result.put("material_bed_temperature_layer_0", bedTemperature);
        result.put("layer_height", Double.toString(process.layerHeight()));
        result.put("layer_height_0", Double.toString(process.layerHeight()));
        result.put("wall_line_count", Integer.toString(process.walls()));
        result.put("infill_sparse_density", Double.toString(process.infillPercent()));
        var options = SliceProcessOptions.read(model.setup());
        var pattern = options.patternAtDensity(process.infillPercent());
        result.put(
                "infill_pattern",
                switch (pattern) {
                    case DEFAULT, LINES -> "lines";
                    case GRID -> "grid";
                    case TRIANGLES -> "triangles";
                    case GYROID -> "gyroid";
                    case CONCENTRIC -> "concentric";
                    default ->
                        throw new SlicerException.UnsupportedInput("Cura does not support infill pattern " + pattern);
                });
        // CuraEngine takes explicit spacing. Multi-direction patterns print several line sets per layer.
        int lineSets = switch (pattern) {
            case GRID -> 2;
            case TRIANGLES -> 3;
            default -> 1;
        };
        result.put(
                "infill_line_distance",
                process.infillPercent() == 0
                        ? "0"
                        : Double.toString(profile.printer().nozzleMm() * 100 * lineSets / process.infillPercent()));
        if (options.topLayers() != null) {
            result.put("top_layers", options.topLayers().toString());
        }
        if (options.bottomLayers() != null) {
            result.put("bottom_layers", options.bottomLayers().toString());
            result.put("initial_bottom_layers", options.bottomLayers().toString());
        }
        result.put("support_enable", "false");
        result.put("adhesion_type", "none");
        result.put("mesh_position_x", "0");
        result.put("mesh_position_y", "0");
        result.put("mesh_position_z", "0");
        result.put("center_object", "false");
        return Collections.unmodifiableMap(result);
    }

    @Override
    public RunResult slice(Request request) throws IOException, SlicerException {
        String definition = configuration.getOrDefault("definition", "");
        if (definition.isBlank() || !Files.isRegularFile(Path.of(definition))) {
            throw new SlicerException.Configuration(
                    "Configure slicer.cura.definition with a CuraEngine definition JSON file");
        }
        Path definitionPath = Path.of(definition).toAbsolutePath().normalize();
        var settings = new TreeMap<>(settings(request.model()));
        var movement = request.profileGcode();
        if (!movement.before().isEmpty()) {
            String key = "machine_start_gcode";
            String defaults = settings.containsKey(key) ? settings.get(key) : definitionGcode(definitionPath, key);
            settings.put(key, movement.startup(defaults));
        }
        if (!movement.after().isEmpty()) {
            String key = "machine_end_gcode";
            String defaults = settings.containsKey(key) ? settings.get(key) : definitionGcode(definitionPath, key);
            settings.put(key, movement.shutdown(defaults));
        }
        var arguments =
                new ArrayList<>(List.of(request.executable().toString(), "slice", "-j", definitionPath.toString()));
        settings.forEach((key, value) -> arguments.addAll(List.of("-s", key + "=" + value)));
        arguments.addAll(List.of("-o", request.output().toString()));
        var palette = PlateFilaments.read(request.model().setup().workspaceSettings());
        var slots = palette.slots();
        if (!slots.isEmpty()) {
            var setup = request.model().setup();
            var nozzle = NozzleTemperature.read(setup);
            for (int i = 0; i < slots.size(); i++) {
                var slot = slots.get(i);
                var material = PrintProfile.resolve(setup.withProfile(
                                setup.backendId(), setup.printerId(), slot.material(), setup.process()))
                        .material();
                double temperature = nozzle.target(material.nozzleTemperature());
                arguments.addAll(List.of(
                        "-e" + i,
                        "-s",
                        "material_type=" + material.id(),
                        "-s",
                        "material_color=" + slot.color(),
                        "-s",
                        "material_print_temperature=" + temperature,
                        "-s",
                        "material_print_temperature_layer_0=" + temperature,
                        "-s",
                        "material_bed_temperature=" + settings.get("material_bed_temperature"),
                        "-s",
                        "material_bed_temperature_layer_0=" + settings.get("material_bed_temperature_layer_0")));
            }
        }
        int index = 0;
        for (var instance : request.model().instances()) {
            int tool = palette.bodies().getOrDefault(instance.bodyId(), 1) - 1;
            Path input =
                    request.model().instances().size() == 1 ? request.input() : request.instanceFile(instance, index++);
            arguments.addAll(List.of("-e" + tool, "-l", input.toString(), "-s", "extruder_nr=" + tool));
        }
        ProcessRunner.run(arguments, request.workingDirectory(), request.cancellation(), request.diagnostics());
        return new RunResult(settings);
    }
}
