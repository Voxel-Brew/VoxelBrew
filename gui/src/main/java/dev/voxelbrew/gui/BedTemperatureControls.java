package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.engine.printing.BedSettings;
import dev.voxelbrew.engine.printing.BedSettings.Surface;
import java.util.Objects;
import java.util.function.Consumer;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

final class BedTemperatureControls extends VBox {
    private final ComboBox<Surface> surface = new ComboBox<>();
    private final TextField temperature = new TextField();
    private final Label status = new Label();
    private final Button reset;
    private final TranslationService translations;
    private final Consumer<BedSettings> commit;
    private BedSettings settings;
    private BedSettings.Target target;
    private String displayed = "";
    private boolean loading;
    private boolean valid = true;

    BedTemperatureControls(TranslationService translations, Consumer<BedSettings> commit, Runnable onDraftChanged) {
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
                if (value == null) return "";
                return switch (value) {
                    case GENERIC -> translations.translate("print.bed.generic");
                    case SMOOTH_PEI -> translations.translate("print.bed.smoothPei");
                    case TEXTURED_PEI -> translations.translate("print.bed.texturedPei");
                    case SUPERTACK -> "SuperTack";
                };
            }

            @Override
            public Surface fromString(String value) {
                return Surface.parse(value);
            }
        });
        var surfaceLabel = new Label(translations.translate("print.bed.surface"));
        surfaceLabel.setLabelFor(surface);

        temperature.setId("print-bed-temperature");
        temperature.setPrefColumnCount(5);
        var temperatureLabel = new Label(translations.translate("print.bed.temperature"));
        temperatureLabel.setLabelFor(temperature);
        reset = new Button(translations.translate("print.bed.reset"));
        reset.setId("print-bed-temperature-reset");
        UiHelp.install(reset, translations);
        status.setId("print-bed-temperature-status");
        status.setWrapText(true);
        getChildren().addAll(surfaceLabel, surface, temperatureLabel, new HBox(8, temperature, reset), status);

        surface.setOnAction(event -> {
            if (!loading && surface.getValue() != null) {
                commit.accept(new BedSettings(surface.getValue(), settings.overrideCelsius()));
            }
        });
        reset.setOnAction(event -> commit.accept(new BedSettings(settings.surface(), null)));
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
        settings = BedSettings.read(document.printSetup());
        target = settings.target(document);
        displayed =
                Objects.toString(settings.overrideCelsius() != null ? settings.overrideCelsius() : presetValue(), "");
        loading = true;
        try {
            surface.setValue(settings.surface());
            temperature.setText(displayed);
        } finally {
            loading = false;
        }
        updateStatus();
    }

    boolean valid() {
        return valid;
    }

    boolean applyDraft() {
        if (!loading && valid && changed()) {
            commit.accept(new BedSettings(settings.surface(), BedSettings.parseCelsius(temperature.getText())));
        }
        return valid;
    }

    private Integer presetValue() {
        return target.issue() == null ? target.celsius() : null;
    }

    private boolean changed() {
        return !temperature.getText().strip().equals(displayed);
    }

    private void updateStatus() {
        boolean edited = changed();
        String message = edited ? draftError() : targetError();
        valid = message.isEmpty();
        boolean manual = edited || settings.overrideCelsius() != null;
        reset.setDisable(!manual);
        String source =
                manual ? translations.translate("print.bed.manual") : translations.translate("print.bed.preset");
        status.setText(valid ? source : message);
    }

    private String draftError() {
        int entered;
        try {
            entered = BedSettings.parseCelsius(temperature.getText());
        } catch (IllegalArgumentException invalid) {
            return translations.translate("print.bed.wholeNumber");
        }
        return entered < 0 || entered > target.maximumCelsius() ? rangeMessage() : "";
    }

    private String targetError() {
        if (target.issue() == null) return "";
        return switch (target.issue()) {
            case NO_PRESET -> translations.translate("print.bed.noPreset");
            case CONFLICTING_PRESETS -> translations.translate("print.bed.conflict");
            case OUTSIDE_PRINTER_RANGE -> rangeMessage();
        };
    }

    private String rangeMessage() {
        return translations.translate("print.bed.range", target.maximumCelsius());
    }
}
