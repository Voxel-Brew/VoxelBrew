package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.TimelineGroup;
import java.util.Optional;
import javafx.beans.binding.Bindings;
import javafx.event.ActionEvent;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.stage.Window;

final class TimelineGroupDialog {
    enum Edit {
        CREATE("create"),
        RENAME("rename"),
        COLOR("changeColor");

        private final String key;

        Edit(String key) {
            this.key = key;
        }

        String label(TranslationService translations) {
            return translations.translate("timeline.group." + key);
        }
    }

    record Values(String name, TimelineGroup.Color color, int first, int last) {}

    static Optional<Values> show(
            Window owner,
            TranslationService translations,
            Edit edit,
            Values initial,
            TimelineLayout layout,
            String groupId) {
        var dialog = new Dialog<Values>();
        dialog.setTitle(edit.label(translations));
        var fields = new GridPane();
        fields.setHgap(12);
        fields.setVgap(8);
        var name = new TextField(initial.name());
        name.setId("timeline-group-name");
        var color = new ComboBox<TimelineGroup.Color>();
        color.getItems().setAll(TimelineGroup.Color.values());
        color.setValue(initial.color());
        color.setId("timeline-group-color");
        color.setCellFactory(view -> colorCell(translations));
        color.setButtonCell(colorCell(translations));
        switch (edit) {
            case CREATE -> {
                field(fields, 0, translations, "name", name);
                field(fields, 1, translations, "color", color);
            }
            case RENAME -> field(fields, 0, translations, "name", name);
            case COLOR -> field(fields, 0, translations, "color", color);
        }
        var error = new Label();
        error.getStyleClass().add("error");
        error.setWrapText(true);
        error.managedProperty().bind(error.visibleProperty());
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        fields.add(error, 0, 2, 2, 1);
        dialog.getDialogPane().setContent(fields);
        var apply = new ButtonType(translations.translate("action.save"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(apply, ButtonType.CANCEL);
        var button = dialog.getDialogPane().lookupButton(apply);
        button.setId("timeline-group-apply");
        button.disableProperty()
                .bind(Bindings.createBooleanBinding(() -> name.getText().isBlank(), name.textProperty()));
        button.addEventFilter(ActionEvent.ACTION, event -> {
            if (layout.overlaps(groupId, initial.first(), initial.last() + 1)) {
                error.setText(translations.translate("timeline.group.overlap"));
                event.consume();
            }
        });
        dialog.setResultConverter(command -> command == apply
                ? new Values(name.getText(), color.getValue(), initial.first(), initial.last())
                : null);
        return Dialogs.show(dialog, owner, translations);
    }

    static Color paletteColor(TimelineGroup.Color color) {
        return Color.web(
                switch (color) {
                    case GRAY -> "#87919d";
                    case BLUE -> "#508af5";
                    case TEAL -> "#24a6a6";
                    case GREEN -> "#5ba748";
                    case ORANGE -> "#e08c32";
                    case RED -> "#d95c5c";
                    case PURPLE -> "#a578de";
                });
    }

    static Region swatch(TimelineGroup.Color color) {
        var swatch = new Region();
        swatch.setBackground(new javafx.scene.layout.Background(new javafx.scene.layout.BackgroundFill(
                paletteColor(color), new javafx.scene.layout.CornerRadii(2), javafx.geometry.Insets.EMPTY)));
        swatch.setMinSize(10, 10);
        swatch.setPrefSize(10, 10);
        swatch.setMaxSize(10, 10);
        return swatch;
    }

    private static ListCell<TimelineGroup.Color> colorCell(TranslationService translations) {
        return new ListCell<>() {
            @Override
            protected void updateItem(TimelineGroup.Color color, boolean empty) {
                super.updateItem(color, empty);
                setText(empty || color == null ? null : colorName(translations, color));
                setGraphic(empty || color == null ? null : swatch(color));
            }
        };
    }

    static String colorName(TranslationService translations, TimelineGroup.Color color) {
        return translations.translate("timeline.group.color." + color.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static void field(GridPane fields, int row, TranslationService translations, String key, Control control) {
        var label = new Label(translations.translate("timeline.group." + key));
        label.setLabelFor(control);
        fields.addRow(row, label, control);
    }

    private TimelineGroupDialog() {}
}
