package dev.voxelbrew.gui;

import java.util.function.Supplier;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;

/** Leave keyboard navigation inside the popup as a preview until the user accepts a choice. */
final class ConfirmedComboSelection<T> {
    private final ComboBox<T> combo;
    private final Supplier<T> committedValue;
    private final Runnable commit;
    private final EventHandler<KeyEvent> keyConfirmation = this::confirmKey;
    private final EventHandler<MouseEvent> mouseConfirmation = this::confirmMouse;
    private Node popup;
    private boolean previewing;
    private boolean accepted;

    ConfirmedComboSelection(ComboBox<T> combo, Supplier<T> committedValue, Runnable commit) {
        this.combo = combo;
        this.committedValue = committedValue;
        this.commit = commit;
        combo.setOnAction(event -> {
            if (!previewing) commit.run();
        });
        combo.setOnShowing(event -> {
            previewing = true;
            accepted = false;
        });
        combo.setOnShown(event -> attachPopup());
        combo.setOnHidden(event -> finish());
        combo.addEventFilter(KeyEvent.KEY_PRESSED, keyConfirmation);
    }

    private void attachPopup() {
        if (combo.getSkin() instanceof ComboBoxListViewSkin<?> skin) {
            popup = skin.getPopupContent();
            popup.addEventFilter(KeyEvent.KEY_PRESSED, keyConfirmation);
            popup.addEventFilter(MouseEvent.MOUSE_PRESSED, mouseConfirmation);
        }
    }

    private void confirmKey(KeyEvent event) {
        if (!previewing) return;
        if (event.getCode() == KeyCode.ENTER || event.getCode() == KeyCode.SPACE) {
            accepted = true;
        } else if (event.getCode() == KeyCode.ESCAPE) {
            accepted = false;
        }
    }

    private void confirmMouse(MouseEvent event) {
        if (event.getButton() != MouseButton.PRIMARY || !(event.getTarget() instanceof Node target)) return;
        accepted = false;
        for (Node node = target; node != null && node != popup; node = node.getParent()) {
            if (node instanceof ListCell<?> cell) {
                accepted = !cell.isEmpty() && !cell.isDisabled();
                return;
            }
        }
    }

    private void finish() {
        if (popup != null) {
            popup.removeEventFilter(KeyEvent.KEY_PRESSED, keyConfirmation);
            popup.removeEventFilter(MouseEvent.MOUSE_PRESSED, mouseConfirmation);
            popup = null;
        }
        if (!accepted) combo.setValue(committedValue.get());
        previewing = false;
        if (accepted) commit.run();
    }
}
