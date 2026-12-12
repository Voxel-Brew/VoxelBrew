package dev.voxelbrew.gui.gcode;

public enum GCodeTokenType {
    COMMAND,
    PARAMETER,
    NUMBER,
    COMMENT,
    LINE_NUMBER,
    CHECKSUM,
    TEXT,
    INVALID
}
