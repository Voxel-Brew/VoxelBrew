package dev.voxelbrew.engine.printing;

import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import dev.voxelbrew.api.model.printing.PrintSetup;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;

/** Project formula and its resolved Celsius override for manufacturing. */
@UtilityClass
public class NozzleTemperatureFormula {
    public static final int MIN_CELSIUS = 1;
    private static final String KEY = "process.nozzle-temperature-formula";
    private static final String BUILTIN = "vb.slicer.nozzle_temperature";

    public static String expression(PrintSetup setup) {
        return setup.workspaceSettings().getOrDefault(KEY, "");
    }

    public static Map<String, String> copySettings(PrintSetup setup, Map<String, String> target) {
        var result = NozzleTemperature.read(setup).applyTo(target);
        String expression = expression(setup);
        if (expression.isEmpty()) result.remove(KEY);
        else result.put(KEY, expression);
        return result;
    }

    public static PrintSetup apply(PrintSetup setup, String expression, ParameterSet parameters) {
        String input = expression.strip();
        if (input.isEmpty()) return setup.withWorkspaceSettings(clear(setup.workspaceSettings()));
        var temperature = evaluate(input, parameters.withPrintSetup(setup));
        var settings = temperature.applyTo(setup.workspaceSettings());
        if (input.equals(temperature.overrideCelsius().toString())) settings.remove(KEY);
        else settings.put(KEY, input);
        return setup.withWorkspaceSettings(settings);
    }

    static Map<String, String> clear(Map<String, String> settings) {
        var result = new NozzleTemperature(null).applyTo(settings);
        result.remove(KEY);
        return result;
    }

    public static PrintSetup resolve(PrintSetup setup, ParameterSet parameters) {
        String input = expression(setup);
        if (input.isEmpty()) return setup;
        return evaluate(input, parameters.withPrintSetup(setup)).apply(setup);
    }

    /** Keep an invalid formula editable while manufacturing requires a valid result. */
    public static PrintSetup refresh(PrintSetup setup, ParameterSet parameters) {
        try {
            return resolve(setup, parameters);
        } catch (IllegalArgumentException invalid) {
            return setup;
        }
    }

    public static void requireIndependent(String expression, ParameterSet parameters) {
        if (dependsOnTarget(expression, parameters, new HashSet<>())) {
            throw new IllegalArgumentException("The nozzle temperature formula cannot reference " + BUILTIN + ".");
        }
    }

    private static boolean dependsOnTarget(String expression, ParameterSet parameters, Set<String> visited) {
        if (references(expression, BUILTIN)) return true;
        return parameters.parameters().stream()
                .filter(p -> references(expression, p.name()) && visited.add(p.id()))
                .anyMatch(p -> dependsOnTarget(parameters.expression(p, parameters.active()), parameters, visited));
    }

    private static boolean references(String expression, String parameter) {
        return !Expressions.rename(expression, parameter, "").equals(expression);
    }

    private static NozzleTemperature evaluate(String input, ParameterSet parameters) {
        requireIndependent(input, parameters);
        double result = parameters.value(input, ParameterUnit.NUMBER);
        if (!Double.isFinite(result) || result < MIN_CELSIUS || result > NozzleTemperature.MAX_CELSIUS) {
            throw new IllegalArgumentException(
                    "Nozzle temperature must be between 1 and " + NozzleTemperature.MAX_CELSIUS + " °C.");
        }
        if (result != Math.rint(result)) {
            throw new IllegalArgumentException("Nozzle temperature must evaluate to a whole number in °C.");
        }
        return new NozzleTemperature((int) result);
    }
}
