package dev.voxelbrew.gui.gcode;

import static dev.voxelbrew.gui.gcode.GCodeCommandCategory.*;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/** Immutable command definitions. Extend the defaults or start with an empty builder for a dialect. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class GCodeCommandRegistry {
    private static final Command UNKNOWN_COMMAND = new Command(UNKNOWN, Arguments.WORDS);
    private static final Command TOOL_COMMAND = new Command(TOOL, Arguments.WORDS);
    private static final GCodeCommandRegistry DEFAULTS = builder()
            .register(MOVEMENT, "G0", "G1")
            .register(ARC, "G2", "G3")
            .register(POSITIONING, "G90", "G91", "G92")
            .register(CALIBRATION, "G28", "G29")
            .register(EXTRUSION, "M82", "M83", "M221", "SET_PRESSURE_ADVANCE", "SET_RETRACTION")
            .register(
                    TEMPERATURE,
                    "M104",
                    "M109",
                    "M140",
                    "M190",
                    "M141",
                    "M191",
                    "SET_HEATER_TEMPERATURE",
                    "TEMPERATURE_WAIT")
            .register(COOLING, "M106", "M107", "SET_FAN_SPEED")
            .register(SPEED, "M201", "M203", "M204", "M205", "M220", "SET_VELOCITY_LIMIT")
            .register(SYNCHRONIZATION, "G4", "M400")
            .register(
                    MACHINE,
                    "M17",
                    "M18",
                    "M80",
                    "M81",
                    "M84",
                    "M85",
                    "M112",
                    "M410",
                    "M999",
                    "FIRMWARE_RESTART",
                    "RESTART")
            .register(
                    OTHER,
                    "G5",
                    "G10",
                    "G11",
                    "G12",
                    "G20",
                    "G21",
                    "G27",
                    "G30",
                    "G31",
                    "G32",
                    "G33",
                    "G34",
                    "G38.2",
                    "G38.3",
                    "G38.4",
                    "G38.5",
                    "G53",
                    "G54",
                    "G55",
                    "G56",
                    "G57",
                    "G58",
                    "G59",
                    "G60",
                    "G61",
                    "M0",
                    "M1",
                    "M20",
                    "M21",
                    "M22",
                    "M24",
                    "M25",
                    "M26",
                    "M27",
                    "M29",
                    "M105",
                    "M110",
                    "M111",
                    "M114",
                    "M115",
                    "M119",
                    "M120",
                    "M121",
                    "M122",
                    "M155",
                    "M200",
                    "M206",
                    "M207",
                    "M208",
                    "M209",
                    "M211",
                    "M218",
                    "M226",
                    "M280",
                    "M300",
                    "M420",
                    "M425",
                    "M500",
                    "M501",
                    "M502",
                    "M503",
                    "M600",
                    "M603",
                    "M900",
                    "BED_MESH_CALIBRATE",
                    "SAVE_CONFIG",
                    "PAUSE",
                    "RESUME",
                    "CANCEL_PRINT")
            .register(OTHER, Arguments.TEXT, "M23", "M28", "M30", "M32", "M117", "M118")
            .build();

    private final Map<String, Command> commands;

    public enum Arguments {
        WORDS,
        TEXT
    }

    public record Command(
            @NonNull GCodeCommandCategory category, @NonNull Arguments arguments) {}

    public static final class Builder {
        private final Map<String, Command> commands = new HashMap<>();

        private Builder() {}

        public Builder register(GCodeCommandCategory category, String... identifiers) {
            return register(category, Arguments.WORDS, identifiers);
        }

        public Builder register(GCodeCommandCategory category, Arguments arguments, String... identifiers) {
            var command = new Command(category, arguments);
            for (String identifier : identifiers) commands.put(normalize(identifier), command);
            return this;
        }

        public GCodeCommandRegistry build() {
            return new GCodeCommandRegistry(Map.copyOf(commands));
        }
    }

    public static GCodeCommandRegistry defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    private static String normalize(String identifier) {
        String upper = identifier.toUpperCase(Locale.ROOT);
        if (upper.length() < 3 || "GMT".indexOf(upper.charAt(0)) < 0 || upper.charAt(1) != '0') return upper;
        int first = 1;
        while (first + 1 < upper.length() && upper.charAt(first) == '0' && Character.isDigit(upper.charAt(first + 1))) {
            first++;
        }
        return first == 1 ? upper : upper.charAt(0) + upper.substring(first);
    }

    public Builder toBuilder() {
        var builder = builder();
        builder.commands.putAll(commands);
        return builder;
    }

    public Command lookup(String identifier) {
        String key = normalize(identifier);
        Command command = commands.get(key);
        if (command != null) return command;
        if (key.length() > 1 && key.charAt(0) == 'T') {
            int i = 1;
            while (i < key.length() && key.charAt(i) >= '0' && key.charAt(i) <= '9') i++;
            if (i == key.length()) return TOOL_COMMAND;
        }
        return UNKNOWN_COMMAND;
    }
}
