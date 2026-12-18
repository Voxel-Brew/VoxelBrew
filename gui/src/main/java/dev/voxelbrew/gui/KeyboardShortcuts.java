package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import java.util.List;
import java.util.stream.Collectors;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.stage.Window;
import org.fxmisc.richtext.CodeArea;

/** One catalog for keyboard dispatch, menu accelerators and translated shortcut help. */
final class KeyboardShortcuts {
    // Available for future commands. These keys never dispatch or appear in shortcut help.
    static final List<KeyCombination> RESERVED = List.of(
                    "A",
                    "H",
                    "I",
                    "J",
                    "M",
                    "O",
                    "Q",
                    "T",
                    "1",
                    "2",
                    "3",
                    "Shortcut+Shift+S",
                    "Shift+J",
                    "Shift+N",
                    "Shift+S",
                    "Shift+H",
                    "Shift+L",
                    "Shift+O",
                    "Alt+1",
                    "Alt+2",
                    "Alt+3")
            .stream()
            .map(KeyCombination::keyCombination)
            .toList();

    static final List<Binding> BINDINGS = validated(List.of(
            binding(Scope.DOCUMENT, "new", true, "Shortcut+N"),
            binding(Scope.DOCUMENT, "open", true, "Shortcut+O"),
            binding(Scope.DOCUMENT, "import", true, "Shortcut+I"),
            binding(Scope.DOCUMENT, "save", true, "Shortcut+S"),
            binding(Scope.DOCUMENT, "save-as", true, "Shortcut+Alt+S"),
            binding(Scope.DOCUMENT, "export", true, "Shortcut+E"),
            binding(Scope.DOCUMENT, "exit", true, "Shortcut+Q"),
            binding(Scope.DOCUMENT, "undo", false, "Shortcut+Z"),
            binding(Scope.DOCUMENT, "redo", false, "Shortcut+Shift+Z", "Shortcut+Y"),
            binding(Scope.DOCUMENT, "parameters", true, "Shortcut+Shift+P"),
            binding(
                    Scope.DOCUMENT,
                    "workspace-number",
                    false,
                    java.util.stream.IntStream.rangeClosed(1, 9)
                            .mapToObj(number -> "Shortcut+" + number)
                            .toArray(String[]::new)),
            binding(Scope.DOCUMENT, "workspace-previous", false, "Shortcut+Open Bracket", "Shortcut+Left"),
            binding(Scope.DOCUMENT, "workspace-next", false, "Shortcut+Close Bracket", "Shortcut+Right"),
            binding(Scope.DOCUMENT, "workspace-design", false, "F5"),
            binding(Scope.DOCUMENT, "workspace-print", false, "F6"),
            binding(Scope.DOCUMENT, "workspace-printer", false, "F7"),
            binding(Scope.DOCUMENT, "workspace-device", false, "F8"),
            binding(Scope.DOCUMENT, "context-help", true, "F1"),
            binding(Scope.DESIGN, "constrained-sketch", false, "K"),
            binding(Scope.DOCUMENT, "command-search", false, "S"),
            cancelBinding(Scope.DOCUMENT, "cancel-tool"),
            binding(Scope.DESIGN, "operations-menu", false, "Alt+Shift+O"),
            binding(Scope.DESIGN, "construction-menu", false, "Shift+C"),
            binding(Scope.DESIGN, "extrude", false, "E"),
            binding(Scope.DESIGN, "rib", false, "Shift+I"),
            binding(Scope.DESIGN, "sweep", false, "Shift+W"),
            binding(Scope.DESIGN, "revolve", false, "Alt+Shift+R"),
            binding(Scope.DESIGN, "emboss", false, "B"),
            binding(Scope.DESIGN, "loft", false, "Shift+T"),
            binding(Scope.DESIGN, "cut", false, "Alt+Shift+H"),
            binding(Scope.DESIGN, "split-body", false, "Shift+X"),
            binding(Scope.DESIGN, "fillet", false, "F"),
            binding(Scope.DESIGN, "toggle-visibility", false, "V"),
            binding(Scope.DESIGN, "delete-feature", false, "Delete"),
            binding(Scope.DESIGN, "compute-all", false, "Shortcut+B"),
            binding(Scope.DESIGN, "toggle-view-cube", false, "Shortcut+Alt+V"),
            binding(Scope.DESIGN, "toggle-model-pane", false, "Shortcut+Alt+B"),
            binding(Scope.DESIGN, "sketch-tool-line", false, "L"),
            binding(Scope.DESIGN, "sketch-tool-rectangle", false, "R"),
            binding(Scope.DESIGN, "sketch-tool-circle", false, "C"),
            binding(Scope.DESIGN, "fit", false, "Home"),
            binding(Scope.DESIGN, "view-isometric", false, "Alt+Shift+0"),
            binding(Scope.DESIGN, "view-top", false, "Alt+Shift+1"),
            binding(Scope.DESIGN, "view-front", false, "Alt+Shift+2"),
            binding(Scope.DESIGN, "view-right", false, "Alt+Shift+3"),
            binding(Scope.DESIGN, "view-back", false, "Alt+Shift+4"),
            binding(Scope.DESIGN, "view-left", false, "Alt+Shift+5"),
            binding(Scope.DESIGN, "view-bottom", false, "Alt+Shift+6"),
            cancelBinding(Scope.SKETCH, "sketch-tool-select"),
            binding(Scope.SKETCH, "sketch-tool-point", false, "N"),
            binding(Scope.SKETCH, "sketch-project", false, "P"),
            binding(Scope.SKETCH, "sketch-tool-line", false, "L"),
            binding(Scope.SKETCH, "sketch-tool-rectangle", false, "R"),
            binding(Scope.SKETCH, "sketch-tool-circle", false, "C"),
            binding(Scope.SKETCH, "sketch-tool-arc", false, "Shift+A"),
            binding(Scope.SKETCH, "sketch-tool-spline", false, "Alt+Shift+L"),
            binding(Scope.SKETCH, "sketch-tool-polygon", false, "G"),
            binding(Scope.SKETCH, "sketch-create-type", false, "Shift+M"),
            binding(Scope.SKETCH, "sketch-dimension", false, "D"),
            binding(Scope.SKETCH, "sketch-toggle-construction", false, "X"),
            binding(Scope.SKETCH, "sketch-fit", false, "Home"),
            binding(Scope.SKETCH, "sketch-operation-fillet", false, "F"),
            binding(Scope.SKETCH, "command-search", false, "S"),
            binding(Scope.SKETCH, "sketch-undo", false, "Shortcut+Z"),
            binding(Scope.SKETCH, "sketch-redo", false, "Shortcut+Shift+Z", "Shortcut+Y"),
            binding(Scope.SKETCH, "sketch-parameters", true, "Shortcut+Shift+P"),
            binding(Scope.SKETCH, "constraint-finish", true, "Shortcut+Enter", "K"),
            binding(Scope.SKETCH, "sketch-remove-constraint", false, "Delete"),
            binding(Scope.SKETCH, "keyboard-shortcuts", true, "F1")));

    enum Scope {
        DOCUMENT,
        DESIGN,
        SKETCH
    }

    record Binding(Scope scope, String id, boolean inText, List<KeyCombination> keys) {
        boolean matches(KeyEvent event, boolean editingText) {
            boolean typing = !event.isShortcutDown()
                    && (event.getCode().isLetterKey() || event.getCode().isDigitKey());
            return (!editingText || (inText && !typing)) && keys.stream().anyMatch(key -> key.match(event));
        }

        String display() {
            if (id.equals("workspace-number")) return keys.getFirst().getDisplayText() + "–9";
            return keys.stream().map(KeyCombination::getDisplayText).collect(Collectors.joining(" / "));
        }
    }

    static List<Binding> validated(List<Binding> bindings) {
        for (Scope scope : Scope.values()) {
            var keys = new java.util.HashSet<>(RESERVED);
            for (var binding : bindings) {
                if (!activeIn(scope, binding)) {
                    continue;
                }
                for (var key : binding.keys()) {
                    if (!keys.add(key)) {
                        throw new IllegalArgumentException(
                                "Conflicting " + scope + " shortcut " + key + ": " + binding.id());
                    }
                }
            }
        }
        return bindings;
    }

    private static Binding cancelBinding(Scope scope, String id) {
        // Escape also cancels gestures while a modifier is held, such as Shift to snap rotation.
        return new Binding(
                scope,
                id,
                true,
                List.of(new KeyCodeCombination(
                        KeyCode.ESCAPE,
                        KeyCombination.SHIFT_ANY,
                        KeyCombination.CONTROL_ANY,
                        KeyCombination.ALT_ANY,
                        KeyCombination.META_ANY,
                        KeyCombination.SHORTCUT_ANY)));
    }

    private static Binding binding(Scope scope, String id, boolean inText, String... keys) {
        return new Binding(
                scope,
                id,
                inText,
                java.util.Arrays.stream(keys)
                        .map(KeyCombination::keyCombination)
                        .toList());
    }

    static boolean availablePopupLetter(Scope scope, String letter) {
        var key = KeyCombination.keyCombination(letter);
        return !RESERVED.contains(key)
                && BINDINGS.stream()
                        .filter(binding -> activeIn(scope, binding))
                        .noneMatch(binding -> binding.keys().contains(key));
    }

    private static boolean activeIn(Scope scope, Binding binding) {
        return binding.scope() == scope || scope == Scope.DESIGN && binding.scope() == Scope.DOCUMENT;
    }

    static java.util.Optional<String> display(String id) {
        return BINDINGS.stream()
                .filter(binding -> binding.id().equals(id))
                .findFirst()
                .map(Binding::display);
    }

    /** Bare letter keys can be shown in captions without implying a new Alt mnemonic. */
    static java.util.Optional<String> letter(String id) {
        return BINDINGS.stream()
                .filter(binding -> binding.id().equals(id))
                .flatMap(binding -> binding.keys().stream())
                .filter(KeyCodeCombination.class::isInstance)
                .map(KeyCodeCombination.class::cast)
                .filter(key -> key.getCode().isLetterKey()
                        && key.getShift() == KeyCombination.ModifierValue.UP
                        && key.getControl() == KeyCombination.ModifierValue.UP
                        && key.getAlt() == KeyCombination.ModifierValue.UP
                        && key.getMeta() == KeyCombination.ModifierValue.UP
                        && key.getShortcut() == KeyCombination.ModifierValue.UP)
                .map(key -> key.getCode().getName())
                .findFirst();
    }

    static void consume(KeyEvent event, javafx.scene.Scene scene) {
        event.consume();
        if (event.isAltDown() && System.getProperty("os.name").startsWith("Windows")) {
            // With a consumed Alt chord, JavaFX can leave menu mnemonics armed.
            // Send Escape to the scene alone to clear that state without cancelling a tool.
            javafx.event.Event.fireEvent(
                    scene,
                    new KeyEvent(
                            KeyEvent.KEY_PRESSED,
                            "",
                            "",
                            javafx.scene.input.KeyCode.ESCAPE,
                            false,
                            false,
                            false,
                            false));
        }
        if (event.isShortcutDown()
                || event.isAltDown()
                || !(event.getCode().isLetterKey() || event.getCode().isDigitKey())) {
            return;
        }
        // KEY_TYPED is a separate event. Opening an editor on KEY_PRESSED can otherwise
        // insert the shortcut letter into its newly focused field (for example K into plane Z).
        class TypedGuard implements javafx.event.EventHandler<KeyEvent> {
            private void remove() {
                scene.removeEventFilter(KeyEvent.KEY_TYPED, this);
                scene.removeEventFilter(KeyEvent.KEY_PRESSED, this);
            }

            @Override
            public void handle(KeyEvent next) {
                if (next.getEventType() == KeyEvent.KEY_TYPED) {
                    next.consume();
                }
                // A fresh press also clears an unused guard, so it cannot eat later typing.
                remove();
            }
        }
        var guard = new TypedGuard();
        scene.addEventFilter(KeyEvent.KEY_TYPED, guard);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, guard);
    }

    static String match(Scope scope, KeyEvent event, Node focus) {
        if (focus instanceof FormulaField && event.getCode() == javafx.scene.input.KeyCode.F1) return null;
        if (event.getCode() == javafx.scene.input.KeyCode.HOME && usesHomeForNavigation(focus)) return null;
        // Leave popup navigation, type-ahead and editable combo boxes to their own controls.
        boolean editing = focus instanceof TextInputControl
                || focus instanceof CodeArea
                || (!event.isShortcutDown()
                        && (focus instanceof ComboBoxBase<?>
                                || focus instanceof Spinner<?>
                                || ((event.getCode().isLetterKey()
                                                || event.getCode().isDigitKey())
                                        && focus instanceof ListView<?>)));
        return BINDINGS.stream()
                .filter(b -> b.scope() == scope && b.matches(event, editing))
                .map(Binding::id)
                .findFirst()
                .orElse(null);
    }

    private static boolean usesHomeForNavigation(Node focus) {
        return focus instanceof Slider
                || focus instanceof ListView<?>
                || focus instanceof TreeView<?>
                || focus instanceof ScrollBar
                || focus != null && "history-cursor".equals(focus.getId());
    }

    static KeyCombination workspaceNumber(int index) {
        return BINDINGS.stream()
                .filter(binding -> binding.id().equals("workspace-number"))
                .findFirst()
                .orElseThrow()
                .keys()
                .get(index);
    }

    static KeyCombination primary(String id) {
        return BINDINGS.stream()
                .filter(b -> b.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No binding for " + id))
                .keys()
                .getFirst();
    }

    /** Menu actions may exist without a keyboard binding. */
    static java.util.Optional<KeyCombination> menuAccelerator(String id) {
        String key = id.startsWith("menu-") ? id.substring(5) : id;
        return BINDINGS.stream()
                .filter(binding -> binding.id().equals(key))
                .map(binding -> binding.keys().getFirst())
                .findFirst();
    }

    static String describe(TranslationService translations, String id, String description) {
        String key = id.startsWith("menu-") ? id.substring(5) : id;
        return BINDINGS.stream()
                .filter(b -> b.id().equals(key))
                .findFirst()
                .map(b -> description + "\n" + translations.translate("shortcuts.hint", b.display()))
                .orElse(description);
    }

    static boolean textUndo(KeyEvent event, Node focus) {
        if (!(focus instanceof TextInputControl input)) return false;
        if (primary("undo").match(event)) input.undo();
        else if (BINDINGS.stream().filter(b -> b.id().equals("redo")).anyMatch(b -> b.matches(event, false))) {
            input.redo();
        } else {
            return false;
        }
        event.consume();
        return true;
    }

    static void show(Window owner, TranslationService translations) {
        var grid = new GridPane();
        grid.setHgap(20);
        grid.setVgap(10);
        int row = 0;
        for (var scope : Scope.values()) {
            var heading = new Label(translations.translate("shortcuts.section." + scope.name()));
            heading.getStyleClass().add("eyebrow");
            grid.add(heading, 0, row++, 2, 1);
            for (var binding : BINDINGS) {
                if (binding.scope() != scope) continue;
                var key = new Label(binding.display());
                key.setMinWidth(135);
                var description = new Label(
                        binding.id().startsWith("view-")
                                ? UiText.view(
                                        translations,
                                        binding.id().substring(5, 6).toUpperCase(java.util.Locale.ROOT)
                                                + binding.id().substring(6))
                                : UiHelp.baseDescription(translations, binding.id()));
                description.setWrapText(true);
                description.setMaxWidth(390);
                grid.addRow(row++, key, description);
            }
        }
        var note = new Label(translations.translate("shortcuts.note"));
        note.setWrapText(true);
        note.setMaxWidth(540);
        grid.add(note, 0, row, 2, 1);
        var scroll = new ScrollPane(grid);
        scroll.setId("keyboard-shortcuts-list");
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.min(380, owner.getHeight() - 220));
        var dialog = new Dialog<ButtonType>();
        dialog.setTitle(translations.translate("shortcuts.title"));
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().lookupButton(ButtonType.CLOSE).setId("keyboard-shortcuts-close");
        Dialogs.show(dialog, owner, translations);
    }

    private KeyboardShortcuts() {}
}
