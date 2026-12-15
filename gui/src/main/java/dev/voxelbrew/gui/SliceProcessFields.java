package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.engine.printing.SliceProcessOptions;
import dev.voxelbrew.engine.printing.SliceProcessOptions.InfillPattern;
import java.util.List;
import java.util.Locale;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

final class SliceProcessFields extends VBox {
    private final ComboBox<InfillPattern> pattern = new ComboBox<>();
    private final TextField top = new TextField();
    private final TextField bottom = new TextField();

    SliceProcessFields(TranslationService translations, Runnable save, Runnable invalidate) {
        super(7);
        setId("print-process-options");
        pattern.setId("print-infill-pattern");
        pattern.getItems().setAll(InfillPattern.values());
        pattern.setMaxWidth(Double.MAX_VALUE);
        pattern.setConverter(new StringConverter<>() {
            @Override
            public String toString(InfillPattern value) {
                return value == null
                        ? ""
                        : translations.translate(
                                "print.infillPattern." + value.name().toLowerCase(Locale.ROOT));
            }

            @Override
            public InfillPattern fromString(String value) {
                throw new UnsupportedOperationException();
            }
        });
        pattern.setValue(InfillPattern.DEFAULT);
        pattern.setOnAction(event -> save.run());
        pattern.valueProperty().addListener((o, before, after) -> invalidate.run());
        var patternLabel = new Label(translations.translate("print.infillPattern"));
        patternLabel.setLabelFor(pattern);
        getChildren().add(new VBox(4, patternLabel, pattern));

        top.setId("print-top-layers");
        bottom.setId("print-bottom-layers");
        var topLabel = new Label(translations.translate("print.topSolidLayers"));
        var bottomLabel = new Label(translations.translate("print.bottomSolidLayers"));
        topLabel.setLabelFor(top);
        bottomLabel.setLabelFor(bottom);
        for (var field : List.of(top, bottom)) {
            field.setPromptText(translations.translate("print.infillPattern.default"));
            field.setTextFormatter(new TextFormatter<>(change -> {
                var text = change.getControlNewText();
                if (text.isEmpty()) return change;
                try {
                    return Integer.parseInt(text) >= 0 ? change : null;
                } catch (NumberFormatException invalid) {
                    return null;
                }
            }));
            field.setOnAction(event -> save.run());
            field.focusedProperty().addListener((o, before, focused) -> {
                if (!focused) save.run();
            });
            field.textProperty().addListener((o, before, after) -> invalidate.run());
        }
        getChildren().addAll(new VBox(4, topLabel, top), new VBox(4, bottomLabel, bottom));
    }

    void load(SliceProcessOptions options) {
        pattern.setValue(options.pattern());
        top.setText(options.topLayers() == null ? "" : options.topLayers().toString());
        bottom.setText(
                options.bottomLayers() == null ? "" : options.bottomLayers().toString());
    }

    SliceProcessOptions options() {
        return new SliceProcessOptions(
                pattern.getValue(),
                SliceProcessOptions.layerOverride(top.getText()),
                SliceProcessOptions.layerOverride(bottom.getText()));
    }
}
