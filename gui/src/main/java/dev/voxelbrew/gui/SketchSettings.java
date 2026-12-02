package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.units.Measurements;
import java.util.List;
import java.util.Optional;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** Display and input preferences for an open sketch editor. */
record SketchSettings(ParameterUnit lengthUnit, boolean showDimensions, boolean showConstraints) {
    static final SketchSettings DEFAULT = new SketchSettings(ParameterUnit.MM, true, true);

    Optional<SketchSettings> edit(Window owner, TranslationService translations) {
        var units = new ComboBox<ParameterUnit>();
        units.setId("sketch-settings-length-unit");
        units.getItems()
                .setAll(List.of(
                        ParameterUnit.MM, ParameterUnit.CM, ParameterUnit.M, ParameterUnit.IN, ParameterUnit.FT));
        units.setValue(lengthUnit);
        units.setMaxWidth(Double.MAX_VALUE);
        var caption = new Label(translations.translate("sketch.settings.lengthUnit"));
        caption.setLabelFor(units);
        var dimensions = new CheckBox(translations.translate("sketch.settings.showDimensions"));
        dimensions.setId("sketch-settings-show-dimensions");
        dimensions.setSelected(showDimensions);
        var constraints = new CheckBox(translations.translate("sketch.settings.showConstraints"));
        constraints.setId("sketch-settings-show-constraints");
        constraints.setSelected(showConstraints);

        var dialog = new Dialog<SketchSettings>();
        dialog.setTitle(translations.translate("sketch.settings.title"));
        dialog.getDialogPane().setPrefWidth(360);
        dialog.getDialogPane().setContent(new VBox(10, new VBox(4, caption, units), dimensions, constraints));
        dialog.getDialogPane().getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(ButtonType.OK).setId("sketch-settings-confirm");
        dialog.setResultConverter(button -> button == ButtonType.OK
                ? new SketchSettings(units.getValue(), dimensions.isSelected(), constraints.isSelected())
                : null);
        return Dialogs.show(dialog, owner, translations);
    }

    double displayLength(double millimeters) {
        return Measurements.convert(millimeters, Measurements.MILLIMETRE, lengthUnit.unit());
    }

    double modelLength(double displayed) {
        return Measurements.convert(displayed, lengthUnit.unit(), Measurements.MILLIMETRE);
    }

    String redisplay(String expression, SketchSettings next) {
        if (!Expressions.isNumber(expression)) return expression;
        try {
            double value =
                    Measurements.convert(Double.parseDouble(expression), lengthUnit.unit(), next.lengthUnit.unit());
            return Double.toString(value);
        } catch (IllegalArgumentException invalid) {
            return expression;
        }
    }
}
