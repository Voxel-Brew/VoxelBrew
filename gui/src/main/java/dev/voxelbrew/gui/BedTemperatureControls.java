package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.BedSettings.Surface;
import dev.voxelbrew.engine.printing.CustomTemperatures;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

final class BedTemperatureControls extends VBox {
    private final ComboBox<Surface> surface = new ComboBox<>();
    private final FormulaField temperature;
    private final Label status = new Label();
    private final TranslationService translations;
    private final Consumer<BedSettings> commit;
    private BedSettings settings;
    private BedSettings.Target target;
    private String displayed = "";
    private Integer draft;
    private boolean loading;
    private boolean valid = true;

    BedTemperatureControls(
            TranslationService translations,
            Supplier<ParameterSet> parameters,
            Consumer<BedSettings> commit,
            Runnable onDraftChanged) {
        super(7);
        setId("print-bed-settings");
        this.translations = translations;
        this.commit = commit;
        surface.setId("print-build-surface");
        surface.setMaxWidth(Double.MAX_VALUE);
        surface.getItems().setAll(Surface.values());
        surface.setConverter(new StringConverter<>() {
            @Override
            public String toString(Surface value) {
                return value == null ? "" : surfaceName(value);
            }

            @Override
            public Surface fromString(String value) {
                return Surface.parse(value);
            }
        });
        var surfaceLabel = new Label(translations.translate("print.bed.surface"));
        surfaceLabel.setLabelFor(surface);

        temperature = FormulaField.number("", parameters, ParameterUnit.NUMBER, translations)
                .dragStep(1);
        temperature.setId("print-bed-temperature");
        temperature.setPrefColumnCount(5);
        temperature.setMaxWidth(Double.MAX_VALUE);
        temperature.setDisable(true);
        temperature.validateWith(value -> {
            if (value != Math.rint(value)) {
                throw new IllegalArgumentException(translations.translate("print.bed.wholeNumber"));
            }
        });
        var temperatureLabel = new Label(translations.translate("print.bed.temperature"));
        temperatureLabel.setLabelFor(temperature);
        temperatureLabel.setMinWidth(USE_PREF_SIZE);
        var temperatureRow = new HBox(8, temperatureLabel, temperature);
        temperatureRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(temperature, Priority.ALWAYS);
        status.setId("print-bed-temperature-status");
        status.setWrapText(true);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        getChildren().addAll(surfaceLabel, surface, temperatureRow, status);

        // The popup updates the selection while the user moves through its options with the keyboard.
        surface.setOnAction(event -> {
            if (!surface.isShowing()) selectSurface();
        });
        surface.setOnHidden(event -> selectSurface());
        temperature.setOnAction(event -> applyDraft());
        temperature.focusedProperty().addListener((observable, before, focused) -> {
            if (!focused) applyDraft();
        });
        temperature.textProperty().addListener((observable, before, text) -> {
            if (loading) return;
            updateStatus();
            onDraftChanged.run();
        });
    }

    void load(CadDocument document) {
        var setup = document.printSetup();
        settings = BedSettings.read(setup);
        target = settings.target(document);
        displayed = Objects.toString(settings.custom() ? settings.overrideCelsius() : presetTemperature(), "");
        loading = true;
        try {
            surface.setValue(settings.custom() ? Surface.CUSTOM : settings.surface());
            var maximum = target.maximumCelsius();
            temperature.bounds(0, true, maximum == null ? Double.POSITIVE_INFINITY : maximum, maximum != null);
            temperature.setExpression(displayed);
            temperature.setDisable(!settings.custom() && !CustomTemperatures.selected(setup));
        } finally {
            loading = false;
        }
        updateStatus();
    }

    boolean valid() {
        return valid;
    }

    boolean applyDraft() {
        if (!loading && valid && draft != null && changed()) {
            commit.accept(new BedSettings(settings.surface(), draft));
        }
        return valid;
    }

    private void selectSurface() {
        var selected = surface.getValue();
        if (loading || selected == null) return;
        if (selected == Surface.CUSTOM) {
            if (!settings.custom()) {
                commit.accept(new BedSettings(settings.surface(), presetTemperature(), true));
                temperature.requestFocus();
            }
        } else if (settings.custom() || selected != settings.surface()) {
            commit.accept(new BedSettings(selected, null));
        }
    }

    private String surfaceName(Surface value) {
        return switch (value) {
            case SMOOTH_PEI -> translations.translate("print.bed.smoothPei");
            case TEXTURED_PEI -> translations.translate("print.bed.texturedPei");
            case SUPERTACK -> "SuperTack";
            case HIGH_TEMP -> translations.translate("print.bed.highTemp");
            case BAMBU_3D_EFFECT -> "Bambu 3D Effect Plate";
            case GRAPHIC_EFFECT -> "Snapmaker Graphic Effect Plate";
            case CUSTOM -> customSurfaceName();
        };
    }

    private String customSurfaceName() {
        String label = translations.translate("print.bed.custom");
        if (settings == null || settings.surface() == Surface.CUSTOM) {
            return label;
        }
        return label + " (" + surfaceName(settings.surface()) + ")";
    }

    private Integer presetTemperature() {
        return target.issue() == null ? target.celsius() : null;
    }

    private boolean changed() {
        return !temperature.getText().strip().equals(displayed);
    }

    private void updateStatus() {
        draft = null;
        String message = temperature.isDisabled() ? presetError() : draftError();
        valid = message.isEmpty();
        status.setText(message);
    }

    private String draftError() {
        if (temperature.getText().isBlank()) return translations.translate("print.bed.wholeNumber");
        try {
            draft = temperature.integer();
            return "";
        } catch (IllegalArgumentException invalid) {
            return invalid.getMessage();
        }
    }

    private String presetError() {
        return switch (target.issue()) {
            case null -> "";
            case NO_PRESET -> translations.translate("print.bed.noPreset");
            case CONFLICTING_PRESETS -> translations.translate("print.bed.conflict");
            case MISSING_CUSTOM_TEMPERATURE -> translations.translate("print.bed.wholeNumber");
            case OUTSIDE_PRINTER_RANGE -> translations.translate("print.bed.range", target.maximumCelsius());
        };
    }
}
