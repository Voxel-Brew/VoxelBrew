package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.util.i18n.TranslationCatalogs;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KeyboardShortcutsTest {
    @TempDir
    Path directory;

    private static String match(KeyboardShortcuts.Scope scope, String combination) {
        var key = (javafx.scene.input.KeyCodeCombination) javafx.scene.input.KeyCombination.keyCombination(combination);
        var down = javafx.scene.input.KeyCombination.ModifierValue.DOWN;
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        boolean shortcut = key.getShortcut() == down;
        var event = new KeyEvent(
                KeyEvent.KEY_PRESSED,
                "",
                "",
                key.getCode(),
                key.getShift() == down,
                key.getControl() == down || shortcut && !mac,
                key.getAlt() == down,
                key.getMeta() == down || shortcut && mac);
        return KeyboardShortcuts.match(scope, event, null);
    }

    @Test
    void finishSketchLetterPreservesTypingAndModifiedEnter() {
        var binding = KeyboardShortcuts.BINDINGS.stream()
                .filter(candidate -> candidate.id().equals("constraint-finish"))
                .findFirst()
                .orElseThrow();
        var letter = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.K, false, false, false, false);
        assertThat(binding.matches(letter, false)).isTrue();
        assertThat(binding.matches(letter, true)).isFalse();
        assertThat(KeyboardShortcuts.letter("constraint-finish").orElseThrow()).isEqualTo("K");
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        var enter = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, !mac, false, mac);
        assertThat(binding.matches(enter, true)).isTrue();
        assertThat(binding.matches(
                        new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.K, false, true, true, false), true))
                .isFalse();
    }

    @Test
    void operationsMenuAllowsActionsWithoutKeyboardBindings() {
        for (var id : List.of("chamfer", "shell")) {
            assertThat(KeyboardShortcuts.menuAccelerator(id).isEmpty()).as(id).isTrue();
            assertThat(KeyboardShortcuts.menuAccelerator("menu-" + id).isEmpty())
                    .as(id)
                    .isTrue();
        }
        for (var id : List.of("extrude", "sweep", "rib", "revolve", "loft", "cut", "split-body", "fillet")) {
            assertThat(KeyboardShortcuts.menuAccelerator(id).orElseThrow()).isEqualTo(KeyboardShortcuts.primary(id));
        }
    }

    @Test
    void menuAcceleratorsPreserveEveryRegisteredShortcutAndMirrorPrefix() {
        for (var binding : KeyboardShortcuts.BINDINGS) {
            assertThat(KeyboardShortcuts.menuAccelerator(binding.id()).orElseThrow())
                    .isEqualTo(binding.keys().getFirst());
            assertThat(KeyboardShortcuts.menuAccelerator("menu-" + binding.id()).orElseThrow())
                    .isEqualTo(binding.keys().getFirst());
        }
    }

    @Test
    void futureMenuActionsCanOmitShortcutsWhileRequiredLookupsRemainStrict() {
        assertThat(KeyboardShortcuts.menuAccelerator("unbound-action").isEmpty())
                .isTrue();
        assertThatThrownBy(() -> KeyboardShortcuts.primary("unbound-action")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void defaultBindingsDispatchOnlyInTheirRegisteredContexts() {
        for (var binding : KeyboardShortcuts.BINDINGS) {
            for (var key : binding.keys()) {
                assertThat(match(binding.scope(), key.getName()))
                        .as(binding.id())
                        .isEqualTo(binding.id());
            }
        }
        var document = KeyboardShortcuts.Scope.DOCUMENT;
        var design = KeyboardShortcuts.Scope.DESIGN;
        var sketch = KeyboardShortcuts.Scope.SKETCH;
        Map.of(
                        "Shortcut+N",
                        "new",
                        "Shortcut+O",
                        "open",
                        "Shortcut+S",
                        "save",
                        "Shortcut+Alt+S",
                        "save-as",
                        "Shortcut+Z",
                        "undo",
                        "Shortcut+Y",
                        "redo",
                        "S",
                        "command-search",
                        "Shortcut+Open Bracket",
                        "workspace-previous",
                        "Shortcut+Close Bracket",
                        "workspace-next")
                .forEach((key, id) -> assertThat(match(document, key)).as(key).isEqualTo(id));
        Map.of(
                        "C",
                        "sketch-tool-circle",
                        "L",
                        "sketch-tool-line",
                        "R",
                        "sketch-tool-rectangle",
                        "F",
                        "fillet",
                        "V",
                        "toggle-visibility",
                        "E",
                        "extrude",
                        "Delete",
                        "delete-feature",
                        "Shortcut+B",
                        "compute-all",
                        "Shortcut+Alt+V",
                        "toggle-view-cube",
                        "Shortcut+Alt+B",
                        "toggle-model-pane")
                .forEach((key, id) -> assertThat(match(design, key)).as(key).isEqualTo(id));
        Map.of(
                        "F",
                        "sketch-operation-fillet",
                        "S",
                        "command-search",
                        "P",
                        "sketch-project",
                        "D",
                        "sketch-dimension",
                        "X",
                        "sketch-toggle-construction",
                        "Esc",
                        "sketch-tool-select",
                        "Delete",
                        "sketch-remove-constraint",
                        "Shift+A",
                        "sketch-tool-arc",
                        "Alt+Shift+L",
                        "sketch-tool-spline",
                        "Shift+M",
                        "sketch-create-type")
                .forEach((key, id) -> assertThat(match(sketch, key)).as(key).isEqualTo(id));
    }

    @Test
    void displacedDesignShortcutsUseConflictFreeKeys() {
        var design = KeyboardShortcuts.Scope.DESIGN;
        Map.of(
                        "Shift+I",
                        "rib",
                        "Alt+Shift+R",
                        "revolve",
                        "Shift+W",
                        "sweep",
                        "B",
                        "emboss",
                        "Shift+T",
                        "loft",
                        "Alt+Shift+H",
                        "cut",
                        "Shift+X",
                        "split-body",
                        "Alt+Shift+O",
                        "operations-menu",
                        "Shift+C",
                        "construction-menu",
                        "Home",
                        "fit")
                .forEach((key, id) -> assertThat(match(design, key)).as(key).isEqualTo(id));
        var views = List.of("isometric", "top", "front", "right", "back", "left", "bottom");
        for (int i = 0; i < views.size(); i++) {
            assertThat(match(design, Integer.toString(i))).isNull();
            assertThat(match(design, "Shift+Alt+" + i)).isEqualTo("view-" + views.get(i));
        }
        for (var key : List.of("Shortcut+C", "Ctrl+Alt+C", "Alt+T", "S", "P")) {
            assertThat(match(design, key)).as(key).isNull();
        }
    }

    @Test
    void escapeCancelsGesturesWithModifiersHeld() {
        for (var key : List.of("Esc", "Shift+Esc", "Shortcut+Esc", "Alt+Esc", "Shortcut+Shift+Esc")) {
            assertThat(match(KeyboardShortcuts.Scope.DOCUMENT, key)).as(key).isEqualTo("cancel-tool");
            assertThat(match(KeyboardShortcuts.Scope.SKETCH, key)).as(key).isEqualTo("sketch-tool-select");
        }
    }

    @Test
    void reservedShortcutsAreInactiveAndCannotBeAssigned() {
        for (var scope : KeyboardShortcuts.Scope.values()) {
            for (var key : KeyboardShortcuts.RESERVED) {
                assertThat(match(scope, key.getName())).as(scope + " " + key).isNull();
            }
        }
        var duplicate = KeyboardShortcuts.BINDINGS.getFirst();
        assertThatThrownBy(() -> KeyboardShortcuts.validated(List.of(duplicate, duplicate)))
                .isInstanceOf(IllegalArgumentException.class);
        var reserved = new KeyboardShortcuts.Binding(
                KeyboardShortcuts.Scope.DESIGN, "example", false, KeyboardShortcuts.RESERVED);
        assertThatThrownBy(() -> KeyboardShortcuts.validated(List.of(reserved)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void workspaceNumberBindingCoversFutureTabs() {
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        for (var code : List.of(KeyCode.DIGIT1, KeyCode.DIGIT3, KeyCode.DIGIT4, KeyCode.DIGIT9)) {
            var event = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, !mac, false, mac);
            assertThat(KeyboardShortcuts.match(KeyboardShortcuts.Scope.DOCUMENT, event, null))
                    .isEqualTo("workspace-number");
        }
    }

    @Test
    void rectangleAndCircleShortcutsAlsoWorkInsideTheSketchEditor() {
        for (var entry : java.util.Map.of(KeyCode.R, "sketch-tool-rectangle", KeyCode.C, "sketch-tool-circle")
                .entrySet()) {
            assertThat(KeyboardShortcuts.match(
                            KeyboardShortcuts.Scope.SKETCH,
                            new KeyEvent(KeyEvent.KEY_PRESSED, "", "", entry.getKey(), false, false, false, false),
                            null))
                    .isEqualTo(entry.getValue());
        }
    }

    @Test
    void catalogsDescribeEveryBindingAndHaveNoConflictsWithinActiveScopes() {
        for (var scope : KeyboardShortcuts.Scope.values()) {
            var combinations = new HashSet<>();
            for (var binding : KeyboardShortcuts.BINDINGS) {
                if (binding.scope() != scope
                        && !(scope == KeyboardShortcuts.Scope.DESIGN
                                && binding.scope() == KeyboardShortcuts.Scope.DOCUMENT)) {
                    continue;
                }
                for (var key : binding.keys()) {
                    assertThat(combinations.add(key)).as(binding.id()).isTrue();
                }
                for (var language : List.of(Locale.ENGLISH, Locale.forLanguageTag("pl"))) {
                    var translations = TranslationCatalogs.forLocale(language, directory);
                    assertThat(UiHelp.description(translations, binding.id())).contains(binding.display());
                    assertThat(translations.tryTranslate("toolbox.search")).isPresent();
                    assertThat(translations
                                    .tryTranslate("shortcuts.section." + scope.name())
                                    .orElseThrow()
                                    .isBlank())
                            .isFalse();
                }
            }
        }
    }
}
