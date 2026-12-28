package dev.voxelbrew.engine.printing;

import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import dev.voxelbrew.api.model.printing.PrintSetup;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/** Allows editing print temperatures while retaining the selected filament's slicer profile. */
@UtilityClass
public class CustomTemperatures {
    private static final String KEY = "process.custom-temperatures";
    private static final String SURFACE_KEY = "process.build-surface";

    public static boolean selected(PrintSetup setup) {
        return Boolean.parseBoolean(setup.workspaceSettings().get(KEY))
                || NozzleTemperature.read(setup).overrideCelsius() != null
                || !NozzleTemperatureFormula.expression(setup).isEmpty();
    }

    public static PrintSetup select(PrintSetup setup, boolean custom) {
        if (custom) {
            var settings = new TreeMap<>(setup.workspaceSettings());
            settings.put(KEY, Boolean.TRUE.toString());
            return setup.withWorkspaceSettings(settings);
        }
        var bed = BedSettings.read(setup);
        var settings = NozzleTemperatureFormula.clear(setup.workspaceSettings());
        if (bed.custom()) settings = new BedSettings(bed.surface(), null).applyTo(settings);
        settings.remove(KEY);
        return setup.withWorkspaceSettings(settings);
    }

    public static Map<String, String> copySettings(PrintSetup setup, Map<String, String> target) {
        var result = NozzleTemperatureFormula.copySettings(
                setup, BedSettings.read(setup).applyTo(target));
        if (!setup.workspaceSettings().containsKey(SURFACE_KEY)) result.remove(SURFACE_KEY);
        if (Boolean.parseBoolean(setup.workspaceSettings().get(KEY))) result.put(KEY, Boolean.TRUE.toString());
        else result.remove(KEY);
        return result;
    }
}
