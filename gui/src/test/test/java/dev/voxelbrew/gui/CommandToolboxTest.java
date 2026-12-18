package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import javafx.beans.property.SimpleBooleanProperty;
import org.junit.jupiter.api.Test;

class CommandToolboxTest {
    private static QuickMenu.Action action(String id, String label) {
        return new QuickMenu.Action(id, label, "", new SimpleBooleanProperty(false), null, () -> {});
    }

    @Test
    void matchesAllWordsAndPromotesPinnedCommandsWithinTheCurrentWorkspace() {
        var line = action("line", "Sketch line");
        var arc = action("arc", "Sketch arc");
        var fit = action("fit", "Fit view");
        var commands = List.of(line, arc, fit);
        var pins = Set.of("arc", "extrude");
        assertThat(CommandToolbox.filter(commands, pins, "")).containsExactly(arc, line, fit);
        assertThat(CommandToolbox.filter(commands, pins, "  LINE  sketch  ")).containsExactly(line);
        assertThat(CommandToolbox.filter(commands, pins, "extrude")).isEmpty();
    }
}
