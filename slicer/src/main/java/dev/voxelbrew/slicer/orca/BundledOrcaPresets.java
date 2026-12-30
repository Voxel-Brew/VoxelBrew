package dev.voxelbrew.slicer.orca;

import com.google.gson.*;
import dev.voxelbrew.api.model.printing.Cancellation;
import dev.voxelbrew.api.model.printing.PrintProfile;
import dev.voxelbrew.api.slicer.SlicerException;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import lombok.experimental.UtilityClass;

/** Resolves vendor profiles against the selected printer and material. */
@UtilityClass
public class BundledOrcaPresets {
    public static String vendor(String id) throws SlicerException.UnsupportedInput {
        if (id.startsWith("bambu-lab-")) return "bbl";
        if (id.startsWith("snapmaker-")) return "snapmaker";
        if (id.startsWith("prusa-")) return "prusa";
        throw new SlicerException.UnsupportedInput("No OrcaSlicer vendor presets for " + id);
    }

    public static Map<String, String> prepare(Path root, PrintProfile profile, Cancellation cancellation)
            throws IOException, SlicerException {
        return prepare(
                root, root.resolve("voxelbrew-" + vendor(profile.printer().id())), profile, cancellation);
    }

    static Map<String, String> prepare(Path root, Path directory, PrintProfile profile, Cancellation cancellation)
            throws IOException, SlicerException {
        var catalog = readCatalog(directory, cancellation);
        var printer = profile.printer();
        String material = profile.material().id();
        String machineName = catalog.values().stream()
                .filter(preset -> field(preset, "type").equals("machine"))
                .filter(preset -> OrcaSlicerBackend.normalize(field(preset, "printer_model"))
                        .equals(OrcaSlicerBackend.machineId(printer.id())))
                .filter(preset -> matchesNozzles(preset, printer.nozzleMm()))
                .map(preset -> field(preset, "name"))
                .filter(name -> name.endsWith(" nozzle") || name.endsWith(" nozzle)"))
                .sorted()
                .findFirst()
                .orElseThrow(() -> new SlicerException.UnsupportedInput("Bundled OrcaSlicer has no profile for "
                        + printer.id() + " with a " + printer.nozzleMm() + " mm nozzle"));
        var machine = resolve(catalog, machineName, new HashSet<>());
        var process = resolve(catalog, field(machine, "default_print_profile"), new HashSet<>());
        var filament = filament(catalog, machine, machineName, material, cancellation);
        return Map.of(
                "machine",
                write(root, "machine", machine),
                "process",
                write(root, "process", process),
                "filament",
                write(root, "filament", filament));
    }

    private static boolean matchesNozzles(JsonObject preset, double diameter) {
        var nozzles = values(preset, "nozzle_diameter");
        String expected =
                java.math.BigDecimal.valueOf(diameter).stripTrailingZeros().toPlainString();
        return !nozzles.isEmpty() && nozzles.stream().allMatch(expected::equals);
    }

    static JsonObject filament(
            Map<String, JsonObject> catalog,
            JsonObject machine,
            String machineName,
            String material,
            Cancellation cancellation)
            throws SlicerException {
        JsonObject filament = null;
        for (String name : values(machine, "default_filament_profile")) {
            if (!catalog.containsKey(name)) continue;
            var candidate = resolve(catalog, name, new HashSet<>());
            if (values(candidate, "filament_type").contains(material)) {
                filament = candidate;
                break;
            }
        }
        if (filament == null) {
            filament = compatibleFilament(catalog, machineName, material, "Generic " + material, cancellation);
        }
        if (filament == null) {
            filament = compatibleFilament(
                    catalog,
                    machineName,
                    material,
                    (machineName.startsWith("Bambu") ? "Bambu " : "Prusament ") + material,
                    cancellation);
        }
        if (filament == null) {
            throw new SlicerException.UnsupportedInput(
                    "Bundled OrcaSlicer has no " + material + " preset for " + machineName);
        }
        return filament;
    }

    private static JsonObject compatibleFilament(
            Map<String, JsonObject> catalog,
            String machineName,
            String material,
            String prefix,
            Cancellation cancellation)
            throws SlicerException {
        for (var entry : catalog.entrySet()) {
            cancellation.check();
            var preset = entry.getValue();
            if (!field(preset, "type").equals("filament")
                    || !entry.getKey().startsWith(prefix)
                    || !values(preset, "compatible_printers").contains(machineName)) {
                continue;
            }
            var candidate = resolve(catalog, entry.getKey(), new HashSet<>());
            if (values(candidate, "filament_type").contains(material)) return candidate;
        }
        return null;
    }

    static Map<String, JsonObject> readCatalog(Path directory, Cancellation cancellation)
            throws IOException, SlicerException.Configuration {
        var catalog = new TreeMap<String, JsonObject>();
        try (var paths = Files.walk(directory)) {
            for (var path : paths.filter(file -> file.toString().endsWith(".json"))
                    .sorted()
                    .toList()) {
                cancellation.check();
                try (var reader = Files.newBufferedReader(path)) {
                    var preset = JsonParser.parseReader(reader).getAsJsonObject();
                    Path name = path.getFileName();
                    if (name == null) throw new IOException("Expected a bundled preset file: " + path);
                    catalog.put(name.toString().replaceFirst("\\.json$", ""), preset);
                }
            }
        } catch (JsonParseException | IllegalStateException invalid) {
            throw new SlicerException.Configuration(
                    "Invalid bundled OrcaSlicer preset: " + invalid.getMessage(), invalid);
        }
        return catalog;
    }

    private static JsonObject resolve(Map<String, JsonObject> catalog, String name, Set<String> parents)
            throws SlicerException.Configuration {
        var preset = catalog.get(name);
        if (preset == null || !parents.add(name)) {
            throw new SlicerException.Configuration("Cannot resolve bundled OrcaSlicer preset " + name);
        }
        String parent = field(preset, "inherits");
        var resolved = parent.isEmpty() ? new JsonObject() : resolve(catalog, parent, parents);
        for (String included : values(preset, "include")) merge(resolved, resolve(catalog, included, parents));
        merge(resolved, preset);
        parents.remove(name);
        resolved.remove("inherits");
        resolved.remove("include");
        return resolved;
    }

    private static void merge(JsonObject result, JsonObject source) {
        source.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
    }

    static String field(JsonObject object, String key) {
        var element = object.get(key);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : "";
    }

    static List<String> values(JsonObject object, String key) {
        var element = object.get(key);
        if (element != null && element.isJsonPrimitive()) return List.of(element.getAsString());
        return element != null && element.isJsonArray()
                ? element.getAsJsonArray().asList().stream()
                        .map(JsonElement::getAsString)
                        .toList()
                : List.of();
    }

    private static String write(Path root, String key, JsonObject profile) throws IOException {
        return Files.writeString(root.resolve(key + ".json"), profile.toString())
                .toString();
    }
}
