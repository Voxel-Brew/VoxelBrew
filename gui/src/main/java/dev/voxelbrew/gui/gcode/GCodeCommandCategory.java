package dev.voxelbrew.gui.gcode;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum GCodeCommandCategory {
    MOVEMENT("movement"),
    ARC("arc"),
    POSITIONING("positioning"),
    CALIBRATION("calibration"),
    EXTRUSION("extrusion"),
    TEMPERATURE("temperature"),
    COOLING("cooling"),
    SPEED("speed"),
    TOOL("tool"),
    SYNCHRONIZATION("synchronization"),
    MACHINE("machine"),
    OTHER("other"),
    UNKNOWN("unknown");

    private final String cssName;
}
