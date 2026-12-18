package dev.voxelbrew.gui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.text.Text;

/**
 * Shortcut hints for control captions. Original text remains available to accessibility tools.
 */
final class ShortcutLabels {
    static void install(ButtonBase button) {
        if (button.getGraphic() != null && !(button instanceof MenuButton)) return;
        installBinding(button, button.getId(), "sketch-tool-select".equals(button.getId()));
    }

    static void installBinding(Labeled label, String id, boolean alwaysShow) {
        var letter = KeyboardShortcuts.letter(id);
        if (letter.isPresent()) {
            install(label, letter.get());
        } else if (alwaysShow
                || KeyboardShortcuts.menuAccelerator(id)
                        .filter(key -> key.getShift() == javafx.scene.input.KeyCombination.ModifierValue.DOWN
                                && key.getShortcut() == javafx.scene.input.KeyCombination.ModifierValue.UP)
                        .isPresent()) {
            KeyboardShortcuts.menuAccelerator(id).ifPresent(key -> install(label, key.getDisplayText()));
        }
    }

    static void installMenuCaption(MenuItem item, Node row) {
        if (item.getAccelerator() == null && row.lookup(".label") instanceof Label label) {
            installBinding(label, item.getId(), false);
        }
    }

    static void install(Labeled button, String key) {
        install(button, key, true);
    }

    static void installOperationCaption(Labeled label, String key) {
        install(label, key, false);
    }

    private static void install(Labeled label, String key, boolean underlineSuffix) {
        if (label.getProperties().putIfAbsent(ShortcutLabels.class, true) != null) return;
        var caption = new HBox();
        caption.getStyleClass().add("shortcut-caption");
        caption.setAlignment(Pos.BASELINE_LEFT);
        caption.setMouseTransparent(true);
        caption.setMinWidth(Region.USE_PREF_SIZE);
        label.setMnemonicParsing(false);
        label.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        var icon = label.getGraphic();
        if (icon == null) {
            label.setGraphic(caption);
        } else {
            label.setGraphic(null);
            var content = new HBox(icon, caption);
            content.setAlignment(Pos.CENTER_LEFT);
            content.setMouseTransparent(true);
            content.spacingProperty().bind(label.graphicTextGapProperty());
            label.setGraphic(content);
        }
        label.setMinWidth(Region.USE_PREF_SIZE);
        update(label, caption, key, underlineSuffix);
        label.textProperty().addListener((observable, before, after) -> update(label, caption, key, underlineSuffix));
    }

    private static void update(Labeled label, HBox caption, String key, boolean underlineSuffix) {
        String text = label.getText();
        caption.getChildren().clear();
        if (text == null || text.isEmpty()) return;
        int index = -1;
        for (int i = 0; key.length() == 1 && i < text.length(); i++) {
            if (Character.toUpperCase(text.charAt(i)) == key.charAt(0)) {
                index = i;
                break;
            }
        }
        if (index >= 0) {
            caption.getChildren()
                    .addAll(
                            fragment(label, text.substring(0, index), false),
                            fragment(label, text.substring(index, index + 1), true),
                            fragment(label, text.substring(index + 1), false));
        } else {
            caption.getChildren()
                    .addAll(
                            fragment(label, text + " (", false),
                            fragment(label, key, underlineSuffix),
                            fragment(label, ")", false));
        }
    }

    private static Text fragment(Labeled label, String text, boolean underline) {
        var fragment = new Text(text);
        fragment.fontProperty().bind(label.fontProperty());
        fragment.fillProperty().bind(label.textFillProperty());
        fragment.setUnderline(underline);
        if (underline) fragment.getStyleClass().add("shortcut-key");
        return fragment;
    }

    private ShortcutLabels() {}
}
