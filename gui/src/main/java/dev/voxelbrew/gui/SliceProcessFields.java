package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.printing.SliceProcessOptions;
import dev.voxelbrew.engine.printing.SliceProcessOptions.InfillPattern;
import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

final class SliceProcessFields extends VBox {
    private final ComboBox<InfillPattern> pattern = new ComboBox<>();
    private final FormulaField top;
    private final FormulaField bottom;
    private final TranslationService translations;

    private static FormulaField layerCount(
            String id, Supplier<ParameterSet> parameters, TranslationService translations) {
        var field = FormulaField.number("", parameters, ParameterUnit.NUMBER, translations)
                .bounds(0, true, Double.POSITIVE_INFINITY, false);
        field.setId(id);
        field.setPromptText(translations.translate("print.infillPattern.default"));
        field.dragStep(1);
        field.validateWith(value -> {
            if (value != Math.rint(value) || value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(
                        translations.translate("gui.expected_a_whole_number_in_the_supported_range"));
            }
        });
        return field;
    }

    private static Integer layerOverride(FormulaField field) {
        return field.expression().isBlank() ? null : field.integer();
    }

    SliceProcessFields(
            TranslationService translations, Supplier<ParameterSet> parameters, Runnable save, Runnable invalidate) {
        super(7);
        this.translations = translations;
        setId("print-process-options");
        pattern.setId("print-infill-pattern");
        pattern.setMaxWidth(Double.MAX_VALUE);
        pattern.setValue(InfillPattern.DEFAULT);
        pattern.setOnAction(event -> save.run());
        pattern.valueProperty().addListener((o, before, after) -> invalidate.run());
        var patternLabel = new Label(translations.translate("print.infillPattern"));
        patternLabel.setLabelFor(pattern);
        getChildren().add(new VBox(4, patternLabel, pattern));

        top = layerCount("print-top-layers", parameters, translations);
        bottom = layerCount("print-bottom-layers", parameters, translations);
        var topLabel = new Label(translations.translate("print.topSolidLayers"));
        var bottomLabel = new Label(translations.translate("print.bottomSolidLayers"));
        topLabel.setLabelFor(top);
        bottomLabel.setLabelFor(bottom);
        for (var field : List.of(top, bottom)) {
            field.setOnAction(event -> save.run());
            field.focusedProperty().addListener((o, before, focused) -> {
                if (!focused) save.run();
            });
            field.textProperty().addListener((o, before, after) -> invalidate.run());
        }
        getChildren().addAll(new VBox(4, topLabel, top), new VBox(4, bottomLabel, bottom));
    }

    void bindWorkspace(SlicerWorkspace workspace) {
        for (var field : List.of(top, bottom)) {
            workspace.add(field.getId(), field::expression, field::setExpression);
        }
    }

    void load(String backendId, SliceProcessOptions options) {
        boolean prusa = "prusa-slicer".equals(backendId);
        var collator = Collator.getInstance(translations.currentLocale());
        var order = Comparator.comparingInt((InfillPattern choice) -> choice == InfillPattern.DEFAULT ? 0 : 1)
                .thenComparing(choice -> InfillPatternCell.displayName(translations, prusa, choice), collator);
        var choices =
                InfillPattern.availableFor(backendId).stream().sorted(order).toList();
        if (!pattern.getItems().equals(choices)) {
            pattern.setCellFactory(list -> new InfillPatternCell(translations, prusa));
            pattern.setButtonCell(new InfillPatternCell(translations, prusa));
            pattern.getItems().setAll(choices);
        }
        pattern.setValue(options.forBackend(backendId).pattern());
        top.setExpression(options.topLayers() == null ? "" : options.topLayers().toString());
        bottom.setExpression(
                options.bottomLayers() == null ? "" : options.bottomLayers().toString());
    }

    SliceProcessOptions options() {
        return new SliceProcessOptions(pattern.getValue(), layerOverride(top), layerOverride(bottom));
    }
}
