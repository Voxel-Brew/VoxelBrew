package dev.voxelbrew.gui.gcode;

/** Source range in UTF-16 code units within one paragraph. Gaps are unstyled. */
public record GCodeToken(GCodeTokenType type, int offset, int length, GCodeCommandCategory category) {}
