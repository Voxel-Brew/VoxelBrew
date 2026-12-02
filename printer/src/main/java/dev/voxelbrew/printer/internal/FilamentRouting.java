package dev.voxelbrew.printer.internal;

import dev.voxelbrew.api.model.printing.PrintArtifact;
import dev.voxelbrew.api.printer.driver.Driver;
import dev.voxelbrew.api.printer.driver.DriverConfiguration;
import java.io.IOException;
import java.util.List;

/** Filament routing shared by the bundled drivers and application frontends. */
public interface FilamentRouting extends Driver {
    enum Kind {
        EXTRUDER,
        EXTERNAL,
        AMS,
        MMU,
        TOOLHEAD
    }

    record Source(Kind kind, int unit, int slot, String material, String color) {}

    static boolean canRoute(PrintArtifact artifact) {
        var metadata = artifact.metadata();
        return "0".equals(metadata.getOrDefault("tool", "0")) && !metadata.containsKey("filament.2.color");
    }

    static String requiredMaterial(PrintArtifact artifact) {
        var metadata = artifact.metadata();
        String designerMaterial = metadata.getOrDefault("filament.1.type", "").strip();
        return designerMaterial.isEmpty()
                ? metadata.getOrDefault("material", "").strip()
                : designerMaterial;
    }

    static boolean matchesMaterial(String required, Source source) {
        if (source == null) return true;
        String loaded = source.material().strip();
        return required.isBlank()
                || loaded.isEmpty()
                || loaded.equalsIgnoreCase("unknown")
                || loaded.equalsIgnoreCase("none")
                || required.equalsIgnoreCase(loaded);
    }

    List<Source> readFilamentSources(DriverConfiguration configuration) throws IOException;

    PrintResult print(DriverConfiguration configuration, PrintArtifact artifact, Source source) throws Exception;
}
